package com.example.payment.ledger;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.example.payment.api.AccountView;
import com.example.payment.api.AuditView;
import com.example.payment.api.ManagedUserView;
import com.example.payment.money.Money;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class LedgerStore {

  private final JdbcTemplate jdbc;

  public LedgerStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<PaymentRow> findByIdempotencyKey(String idempotencyKey) {
    List<PaymentRow> rows = jdbc.query("""
        SELECT id, idempotency_key, request_hash, from_account_id, to_account_id,
               amount_minor, currency, status, rejection_reason, actor_subject,
               correlation_id, created_at
        FROM payment
        WHERE idempotency_key = ?
        """, this::mapPayment, idempotencyKey);
    return rows.stream().findFirst();
  }

  public Optional<PaymentRow> findById(UUID paymentId) {
    List<PaymentRow> rows = jdbc.query("""
        SELECT id, idempotency_key, request_hash, from_account_id, to_account_id,
               amount_minor, currency, status, rejection_reason, actor_subject,
               correlation_id, created_at
        FROM payment
        WHERE id = ?
        """, this::mapPayment, paymentId.toString());
    return rows.stream().findFirst();
  }

  public Optional<AccountRow> lockAccount(UUID accountId) {
    List<AccountRow> rows = jdbc.query("""
        SELECT id, owner_subject, currency, available_minor, version, status
        FROM account
        WHERE id = ?
        FOR UPDATE
        """, this::mapAccount, accountId.toString());
    return rows.stream().findFirst();
  }

  public List<AccountRow> lockAccounts(UUID left, UUID right) {
    return jdbc.query("""
        SELECT id, owner_subject, currency, available_minor, version, status
        FROM account
        WHERE id IN (?, ?)
        ORDER BY id
        FOR UPDATE
        """, this::mapAccount, left.toString(), right.toString());
  }

  public Optional<AccountView> findAccount(UUID accountId) {
    List<AccountView> rows = jdbc.query("""
        SELECT id, owner_subject, currency, available_minor, status
        FROM account
        WHERE id = ?
        """, (rs, rowNum) -> {
      long minor = rs.getLong("available_minor");
      return new AccountView(
          UUID.fromString(rs.getString("id")),
          rs.getString("owner_subject"),
          rs.getString("currency").trim(),
          new Money(minor, rs.getString("currency").trim()).format(),
          minor,
          rs.getString("status"));
    }, accountId.toString());
    return rows.stream().findFirst();
  }

  public List<AccountView> findAccountsByOwner(String ownerSubject) {
    return jdbc.query("""
        SELECT id, owner_subject, currency, available_minor, status
        FROM account
        WHERE owner_subject = ?
        ORDER BY id
        """, this::mapAccountView, ownerSubject);
  }

  public List<AccountView> listAccounts() {
    return jdbc.query("""
        SELECT id, owner_subject, currency, available_minor, status
        FROM account
        ORDER BY owner_subject, id
        """, this::mapAccountView);
  }

  public List<ManagedUserView> listManagedUsers() {
    return jdbc.query("""
        SELECT owner_subject, COUNT(*) AS account_count, SUM(available_minor) AS total_available_minor,
               MIN(currency) AS currency
        FROM account
        GROUP BY owner_subject
        ORDER BY owner_subject
        """, (rs, rowNum) -> {
      long total = rs.getLong("total_available_minor");
      String currency = rs.getString("currency").trim();
      return new ManagedUserView(
          rs.getString("owner_subject"),
          rs.getInt("account_count"),
          new Money(total, currency).format() + " " + currency,
          total);
    });
  }

  public List<PaymentRow> listPaymentsForOwner(String ownerSubject) {
    return jdbc.query("""
        SELECT p.id, p.idempotency_key, p.request_hash, p.from_account_id, p.to_account_id,
               p.amount_minor, p.currency, p.status, p.rejection_reason, p.actor_subject,
               p.correlation_id, p.created_at
        FROM payment p
        JOIN account from_account ON from_account.id = p.from_account_id
        JOIN account to_account ON to_account.id = p.to_account_id
        WHERE from_account.owner_subject = ? OR to_account.owner_subject = ?
        ORDER BY p.created_at DESC
        LIMIT 100
        """, this::mapPayment, ownerSubject, ownerSubject);
  }

  public List<PaymentRow> listPayments() {
    return jdbc.query("""
        SELECT id, idempotency_key, request_hash, from_account_id, to_account_id,
               amount_minor, currency, status, rejection_reason, actor_subject,
               correlation_id, created_at
        FROM payment
        ORDER BY created_at DESC
        LIMIT 100
        """, this::mapPayment);
  }

  public boolean ownsAccount(UUID accountId, String ownerSubject) {
    Number count = jdbc.queryForObject("""
        SELECT COUNT(*)
        FROM account
        WHERE id = ? AND owner_subject = ?
        """, Number.class, accountId.toString(), ownerSubject);
    return count != null && count.intValue() == 1;
  }

  public boolean canViewPayment(UUID paymentId, String ownerSubject) {
    Number count = jdbc.queryForObject("""
        SELECT COUNT(*)
        FROM payment p
        JOIN account from_account ON from_account.id = p.from_account_id
        JOIN account to_account ON to_account.id = p.to_account_id
        WHERE p.id = ? AND (from_account.owner_subject = ? OR to_account.owner_subject = ?)
        """, Number.class, paymentId.toString(), ownerSubject, ownerSubject);
    return count != null && count.intValue() == 1;
  }

  public boolean canDebit(UUID accountId, String clientSubject) {
    Number count = jdbc.queryForObject("""
        SELECT COUNT(*)
        FROM account_grant
        WHERE account_id = ? AND client_subject = ?
        """, Number.class, accountId.toString(), clientSubject);
    return count != null && count.intValue() > 0;
  }

  public boolean debit(UUID accountId, long amountMinor) {
    int updated = jdbc.update("""
        UPDATE account
        SET available_minor = available_minor - ?, version = version + 1
        WHERE id = ? AND status = 'ACTIVE' AND available_minor >= ?
        """, amountMinor, accountId.toString(), amountMinor);
    return updated == 1;
  }

  public boolean credit(UUID accountId, long amountMinor) {
    int updated = jdbc.update("""
        UPDATE account
        SET available_minor = available_minor + ?, version = version + 1
        WHERE id = ? AND status = 'ACTIVE'
        """, amountMinor, accountId.toString());
    return updated == 1;
  }

  public boolean updateAccountStatus(UUID accountId, String status) {
    return jdbc.update("""
        UPDATE account
        SET status = ?, version = version + 1
        WHERE id = ?
        """, status, accountId.toString()) == 1;
  }

  public void insertPayment(PaymentRow row) {
    jdbc.update("""
        INSERT INTO payment (
          id, idempotency_key, request_hash, from_account_id, to_account_id,
          amount_minor, currency, status, rejection_reason, actor_subject,
          correlation_id, created_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        row.id().toString(),
        row.idempotencyKey(),
        row.requestHash(),
        row.fromAccountId().toString(),
        row.toAccountId().toString(),
        row.amountMinor(),
        row.currency(),
        row.status(),
        row.rejectionReason(),
        row.actorSubject(),
        row.correlationId(),
        Timestamp.from(row.createdAt()));
  }

  public void insertEntry(UUID paymentId, UUID accountId, String direction, long amountMinor, long balanceAfter,
      Instant createdAt) {
    jdbc.update("""
        INSERT INTO ledger_entry (
          id, payment_id, account_id, direction, amount_minor, balance_after_minor, created_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?)
        """,
        UUID.randomUUID().toString(),
        paymentId.toString(),
        accountId.toString(),
        direction,
        amountMinor,
        balanceAfter,
        Timestamp.from(createdAt));
  }

  public void insertAudit(String actor, String action, String resourceType, UUID resourceId, String outcome,
      String correlationId, String detail, Instant occurredAt) {
    jdbc.update("""
        INSERT INTO audit_log (
          id, occurred_at, actor_subject, action, resource_type, resource_id,
          outcome, correlation_id, detail
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        UUID.randomUUID().toString(),
        Timestamp.from(occurredAt),
        actor,
        action,
        resourceType,
        resourceId.toString(),
        outcome,
        correlationId,
        detail);
  }

  public void insertOutbox(UUID eventId, UUID paymentId, String eventType, String partitionKey, String payload,
      Instant createdAt) {
    jdbc.update("""
        INSERT INTO outbox_event (
          id, aggregate_id, event_type, partition_key, payload, status, created_at
        ) VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
        """,
        eventId.toString(),
        paymentId.toString(),
        eventType,
        partitionKey,
        payload,
        Timestamp.from(createdAt));
  }

  public List<AuditView> listAudit(UUID resourceId) {
    return jdbc.query("""
        SELECT id, occurred_at, actor_subject, action, resource_type, resource_id,
               outcome, correlation_id, detail
        FROM audit_log
        WHERE resource_id = ?
        ORDER BY occurred_at
        """, (rs, rowNum) -> new AuditView(
        UUID.fromString(rs.getString("id")),
        rs.getTimestamp("occurred_at").toInstant().toString(),
        rs.getString("actor_subject"),
        rs.getString("action"),
        rs.getString("resource_type"),
        rs.getString("resource_id"),
        rs.getString("outcome"),
        rs.getString("correlation_id"),
        rs.getString("detail")), resourceId.toString());
  }

  private PaymentRow mapPayment(ResultSet rs, int rowNum) throws SQLException {
    return new PaymentRow(
        UUID.fromString(rs.getString("id")),
        rs.getString("idempotency_key"),
        rs.getString("request_hash"),
        UUID.fromString(rs.getString("from_account_id")),
        UUID.fromString(rs.getString("to_account_id")),
        rs.getLong("amount_minor"),
        rs.getString("currency").trim(),
        rs.getString("status"),
        rs.getString("rejection_reason"),
        rs.getString("actor_subject"),
        rs.getString("correlation_id"),
        rs.getTimestamp("created_at").toInstant());
  }

  private AccountView mapAccountView(ResultSet rs, int rowNum) throws SQLException {
    long minor = rs.getLong("available_minor");
    String currency = rs.getString("currency").trim();
    return new AccountView(
        UUID.fromString(rs.getString("id")),
        rs.getString("owner_subject"),
        currency,
        new Money(minor, currency).format(),
        minor,
        rs.getString("status"));
  }

  private AccountRow mapAccount(ResultSet rs, int rowNum) throws SQLException {
    return new AccountRow(
        UUID.fromString(rs.getString("id")),
        rs.getString("owner_subject"),
        rs.getString("currency").trim(),
        rs.getLong("available_minor"),
        rs.getLong("version"),
        rs.getString("status"));
  }
}
