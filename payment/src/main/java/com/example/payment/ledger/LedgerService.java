package com.example.payment.ledger;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.example.payment.PaymentException;
import com.example.payment.api.AccountView;
import com.example.payment.api.AuditView;
import com.example.payment.api.ManagedUserView;
import com.example.payment.api.PaymentView;
import com.example.payment.event.PaymentEvent;
import com.example.payment.money.Money;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerService {

  private final LedgerStore store;

  private final JsonMapper jsonMapper;

  public LedgerService(LedgerStore store, JsonMapper jsonMapper) {
    this.store = store;
    this.jsonMapper = jsonMapper;
  }

  @Transactional
  public PaymentOutcome transfer(TransferCommand command) {
    Optional<PaymentRow> existing = store.findByIdempotencyKey(command.idempotencyKey());
    if (existing.isPresent()) {
      return replay(existing.get(), command.requestHash());
    }

    if (command.fromAccountId().equals(command.toAccountId())) {
      AccountRow account = store.lockAccount(command.fromAccountId())
          .orElseThrow(() -> new PaymentException.AccountNotFound(command.fromAccountId()));
      requireDebitGrant(account.id(), command.actorSubject());
      return reject(command, "SAME_ACCOUNT");
    }

    List<AccountRow> locked = store.lockAccounts(command.fromAccountId(), command.toAccountId());
    existing = store.findByIdempotencyKey(command.idempotencyKey());
    if (existing.isPresent()) {
      return replay(existing.get(), command.requestHash());
    }
    AccountRow from = find(locked, command.fromAccountId());
    AccountRow to = find(locked, command.toAccountId());
    if (from == null) {
      throw new PaymentException.AccountNotFound(command.fromAccountId());
    }
    if (to == null) {
      throw new PaymentException.AccountNotFound(command.toAccountId());
    }
    requireDebitGrant(from.id(), command.actorSubject());

    if (!"ACTIVE".equals(from.status()) || !"ACTIVE".equals(to.status())) {
      return reject(command, "ACCOUNT_NOT_ACTIVE");
    }
    if (!from.currency().equals(command.currency()) || !to.currency().equals(command.currency())) {
      return reject(command, "CURRENCY_MISMATCH");
    }
    if (from.availableMinor() < command.amountMinor()) {
      return reject(command, "INSUFFICIENT_FUNDS");
    }

    // Both rows are locked in id order, so a concurrent debit of the same
    // account waits and then observes this balance. The predicate is a second check.
    if (!store.debit(from.id(), command.amountMinor())) {
      return reject(command, "INSUFFICIENT_FUNDS");
    }
    if (!store.credit(to.id(), command.amountMinor())) {
      throw new IllegalStateException("Credit failed while the destination account was locked");
    }

    Instant now = Instant.now();
    UUID paymentId = UUID.randomUUID();
    PaymentRow posted = new PaymentRow(
        paymentId,
        command.idempotencyKey(),
        command.requestHash(),
        command.fromAccountId(),
        command.toAccountId(),
        command.amountMinor(),
        command.currency(),
        "POSTED",
        null,
        command.actorSubject(),
        command.correlationId(),
        now);
    store.insertPayment(posted);
    store.insertEntry(paymentId, from.id(), "DEBIT", command.amountMinor(),
        from.availableMinor() - command.amountMinor(), now);
    store.insertEntry(paymentId, to.id(), "CREDIT", command.amountMinor(),
        to.availableMinor() + command.amountMinor(), now);
    store.insertAudit(command.actorSubject(), "PAYMENT_POSTED", "PAYMENT", paymentId, "SUCCESS", command.correlationId(),
        "Posted " + command.amountMinor() + " minor units from " + from.id() + " to " + to.id(), now);
    writeOutbox(posted, "payment.posted");
    return new PaymentOutcome(201, false, toView(posted));
  }

  @Transactional(readOnly = true)
  public Optional<PaymentOutcome> findReplay(String idempotencyKey, String requestHash) {
    return store.findByIdempotencyKey(idempotencyKey).map(row -> replay(row, requestHash));
  }

  @Transactional(readOnly = true)
  public Optional<PaymentView> findPayment(UUID paymentId) {
    return store.findById(paymentId).map(LedgerService::toView);
  }

  @Transactional(readOnly = true)
  public Optional<AccountView> findAccount(UUID accountId) {
    return store.findAccount(accountId);
  }

  @Transactional(readOnly = true)
  public List<AccountView> findAccountsByOwner(String ownerSubject) {
    return store.findAccountsByOwner(ownerSubject);
  }

  @Transactional(readOnly = true)
  public List<AccountView> listAccounts() {
    return store.listAccounts();
  }

  @Transactional(readOnly = true)
  public List<ManagedUserView> listManagedUsers() {
    return store.listManagedUsers();
  }

  @Transactional(readOnly = true)
  public List<PaymentView> findPaymentsByOwner(String ownerSubject) {
    return store.listPaymentsForOwner(ownerSubject).stream().map(LedgerService::toView).toList();
  }

  @Transactional(readOnly = true)
  public List<PaymentView> listPayments() {
    return store.listPayments().stream().map(LedgerService::toView).toList();
  }

  @Transactional(readOnly = true)
  public boolean ownsAccount(UUID accountId, String ownerSubject) {
    return store.ownsAccount(accountId, ownerSubject);
  }

  @Transactional(readOnly = true)
  public boolean hasDebitGrant(UUID accountId, String subject) {
    return store.canDebit(accountId, subject);
  }

  @Transactional(readOnly = true)
  public boolean canViewPayment(UUID paymentId, String ownerSubject) {
    return store.canViewPayment(paymentId, ownerSubject);
  }

  @Transactional(readOnly = true)
  public List<AuditView> findAudit(UUID resourceId) {
    return store.listAudit(resourceId);
  }

  @Transactional
  public AccountView updateAccountStatus(UUID accountId, String status, String actorSubject, String correlationId) {
    AccountRow account = store.lockAccount(accountId)
        .orElseThrow(() -> new PaymentException.AccountNotFound(accountId));
    if (account.status().equals(status)) {
      return store.findAccount(accountId).orElseThrow(() -> new PaymentException.AccountNotFound(accountId));
    }
    store.updateAccountStatus(accountId, status);
    Instant now = Instant.now();
    store.insertAudit(
        actorSubject,
        "ACCOUNT_STATUS_CHANGED",
        "ACCOUNT",
        accountId,
        "SUCCESS",
        correlationId,
        account.status() + " -> " + status,
        now);
    return store.findAccount(accountId).orElseThrow(() -> new PaymentException.AccountNotFound(accountId));
  }

  private PaymentOutcome reject(TransferCommand command, String reason) {
    Instant now = Instant.now();
    PaymentRow rejected = new PaymentRow(
        UUID.randomUUID(),
        command.idempotencyKey(),
        command.requestHash(),
        command.fromAccountId(),
        command.toAccountId(),
        command.amountMinor(),
        command.currency(),
        "REJECTED",
        reason,
        command.actorSubject(),
        command.correlationId(),
        now);
    store.insertPayment(rejected);
    store.insertAudit(command.actorSubject(), "PAYMENT_REJECTED", "PAYMENT", rejected.id(), "REJECTED",
        command.correlationId(), reason, now);
    writeOutbox(rejected, "payment.rejected");
    return new PaymentOutcome(422, false, toView(rejected));
  }

  private PaymentOutcome replay(PaymentRow row, String requestHash) {
    if (!row.requestHash().equals(requestHash)) {
      throw new PaymentException.IdempotencyMismatch();
    }
    int status = "POSTED".equals(row.status()) ? 201 : 422;
    return new PaymentOutcome(status, true, toView(row));
  }

  private void requireDebitGrant(UUID accountId, String actorSubject) {
    if (!store.canDebit(accountId, actorSubject)) {
      throw new PaymentException.DebitNotAllowed();
    }
  }

  private void writeOutbox(PaymentRow row, String eventType) {
    UUID eventId = UUID.randomUUID();
    PaymentEvent event = new PaymentEvent(
        eventId,
        eventType,
        row.id(),
        row.status(),
        row.amountMinor(),
        row.currency(),
        row.fromAccountId(),
        row.toAccountId(),
        row.idempotencyKey(),
        row.rejectionReason(),
        row.correlationId());
    store.insertOutbox(eventId, row.id(), eventType, row.fromAccountId().toString(),
        jsonMapper.writeValueAsString(event), row.createdAt());
  }

  private static AccountRow find(List<AccountRow> rows, UUID id) {
    for (AccountRow row : rows) {
      if (row.id().equals(id)) {
        return row;
      }
    }
    return null;
  }

  private static PaymentView toView(PaymentRow row) {
    return new PaymentView(
        row.id(),
        row.status(),
        row.idempotencyKey(),
        new Money(row.amountMinor(), row.currency()).format(),
        row.amountMinor(),
        row.currency(),
        row.fromAccountId(),
        row.toAccountId(),
        row.rejectionReason(),
        row.actorSubject(),
        row.correlationId(),
        row.createdAt().toString());
  }

  public record PaymentOutcome(int httpStatus, boolean replayed, PaymentView body) {
  }
}
