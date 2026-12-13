package com.example.payment;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import com.example.payment.api.CreatePaymentRequest;
import com.example.payment.api.PaymentView;
import com.example.payment.config.PaymentRuntimeProperties;
import com.example.payment.idempotency.IdempotencyStore;
import com.example.payment.idempotency.IdempotencyStore.CachedResponse;
import com.example.payment.idempotency.IdempotencyStore.Reservation;
import com.example.payment.ledger.LedgerService;
import com.example.payment.ledger.LedgerService.PaymentOutcome;
import com.example.payment.ledger.TransferCommand;
import com.example.payment.lock.DistributedLock;
import com.example.payment.lock.DistributedLock.LockHandle;
import com.example.payment.money.Money;
import com.example.payment.money.RequestFingerprint;
import com.example.payment.resilience.PaymentResilienceGuard;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;

@Service
public class PaymentService {

  private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

  private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9_\\-]{8,80}");

  private final LedgerService ledger;

  private final IdempotencyStore idempotencyStore;

  private final DistributedLock distributedLock;

  private final PaymentRuntimeProperties runtimeProperties;

  private final PaymentResilienceGuard resilienceGuard;

  private final MeterRegistry meterRegistry;

  private final JsonMapper jsonMapper;

  public PaymentService(
      LedgerService ledger,
      IdempotencyStore idempotencyStore,
      DistributedLock distributedLock,
      PaymentRuntimeProperties runtimeProperties,
      PaymentResilienceGuard resilienceGuard,
      ObjectProvider<MeterRegistry> meterRegistries,
      JsonMapper jsonMapper) {
    this.ledger = ledger;
    this.idempotencyStore = idempotencyStore;
    this.distributedLock = distributedLock;
    this.runtimeProperties = runtimeProperties;
    this.resilienceGuard = resilienceGuard;
    this.meterRegistry = meterRegistries.getIfAvailable();
    this.jsonMapper = jsonMapper;
  }

  public PaymentOutcome pay(String idempotencyKey, CreatePaymentRequest request, String actorSubject) {
    if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
      throw new PaymentException.InvalidIdempotencyKey();
    }
    Money money = Money.parse(request.amount(), request.currency());
    String requestHash = RequestFingerprint.of(
        request.fromAccountId(), request.toAccountId(), money.amountMinor(), money.currency());
    String correlationId = MDC.get("correlationId");
    if (correlationId == null || correlationId.isBlank()) {
      correlationId = UUID.randomUUID().toString();
    }
    TransferCommand command = new TransferCommand(
        idempotencyKey,
        requestHash,
        request.fromAccountId(),
        request.toAccountId(),
        money.amountMinor(),
        money.currency(),
        actorSubject,
        correlationId);

    Timer.Sample sample = meterRegistry == null ? null : Timer.start(meterRegistry);
    try {
      PaymentOutcome outcome = resilienceGuard.executePaymentWrite(
          () -> executeGuardedPayment(idempotencyKey, request, money, requestHash, command));
      recordTransferMetric(outcome);
      return outcome;
    }
    catch (PaymentException.RateLimitExceeded ex) {
      recordRejectionMetric("rate_limit");
      throw ex;
    }
    catch (PaymentException.BulkheadFull ex) {
      recordRejectionMetric("bulkhead_full");
      throw ex;
    }
    catch (PaymentException.AccountBusy ex) {
      recordRejectionMetric("account_busy");
      throw ex;
    }
    catch (PaymentException.IdempotencyInProgress ex) {
      recordRejectionMetric("idempotency_in_progress");
      throw ex;
    }
    finally {
      if (sample != null) {
        sample.stop(Timer.builder("payment_transfer_duration")
            .publishPercentileHistogram()
            .register(meterRegistry));
      }
    }
  }

  private PaymentOutcome executeGuardedPayment(
      String idempotencyKey,
      CreatePaymentRequest request,
      Money money,
      String requestHash,
      TransferCommand command) {
    boolean acquired = false;
    try {
      Reservation reservation = reserve(idempotencyKey);
      if (reservation instanceof Reservation.Completed completed) {
        return fromCache(completed.response(), requestHash);
      }
      if (reservation instanceof Reservation.InProgress) {
        throw new PaymentException.IdempotencyInProgress();
      }
      acquired = reservation instanceof Reservation.Acquired;

      long maxTransferMinor = runtimeProperties.getMaxTransferMinor();
      if (money.amountMinor() > maxTransferMinor) {
        throw new PaymentException.TransferLimitExceeded(maxTransferMinor, money.currency());
      }

      List<String> lockResources = List.of(
          "account:" + request.fromAccountId(),
          "account:" + request.toAccountId());
      try (LockHandle accountLock = distributedLock.acquire(lockResources)) {
        if (accountLock instanceof LockHandle.Contended contended) {
          recordLockMetric("contended");
          throw new PaymentException.AccountBusy(contended.resource());
        }
        recordLockMetric(accountLock instanceof LockHandle.Degraded ? "degraded" : "acquired");
        PaymentOutcome outcome = ledger.transfer(command);
        remember(idempotencyKey, requestHash, outcome);
        logOutcome(idempotencyKey, outcome);
        return outcome;
      }
    }
    catch (DuplicateKeyException ex) {
      PaymentOutcome recovered = ledger.findReplay(idempotencyKey, requestHash)
          .orElseThrow(PaymentException.IdempotencyInProgress::new);
      remember(idempotencyKey, requestHash, recovered);
      logOutcome(idempotencyKey, recovered);
      return recovered;
    }
    finally {
      if (acquired) {
        release(idempotencyKey);
      }
    }
  }

  private void recordTransferMetric(PaymentOutcome outcome) {
    if (meterRegistry != null) {
      meterRegistry.counter("payment_transfers",
          "status", outcome.body().status(),
          "replayed", Boolean.toString(outcome.replayed()))
          .increment();
    }
  }

  private void recordLockMetric(String outcome) {
    if (meterRegistry != null) {
      meterRegistry.counter("payment_lock_events", "outcome", outcome).increment();
    }
  }

  private void recordRejectionMetric(String reason) {
    if (meterRegistry != null) {
      meterRegistry.counter("payment_concurrency_rejections", "reason", reason).increment();
    }
  }

  private Reservation reserve(String idempotencyKey) {
    try {
      return idempotencyStore.reserve(idempotencyKey);
    }
    catch (DataAccessException ex) {
      log.warn("Redis idempotency check failed; the ledger unique key remains the guard: {}", ex.toString());
      return null;
    }
  }

  private PaymentOutcome fromCache(CachedResponse cached, String requestHash) {
    if (!cached.requestHash().equals(requestHash)) {
      throw new PaymentException.IdempotencyMismatch();
    }
    PaymentView body = jsonMapper.readValue(cached.bodyJson(), PaymentView.class);
    PaymentOutcome outcome = new PaymentOutcome(cached.httpStatus(), true, body);
    logOutcome(body.idempotencyKey(), outcome);
    return outcome;
  }

  private void remember(String idempotencyKey, String requestHash, PaymentOutcome outcome) {
    try {
      idempotencyStore.remember(idempotencyKey, new CachedResponse(
          requestHash, outcome.httpStatus(), jsonMapper.writeValueAsString(outcome.body())));
    }
    catch (DataAccessException ex) {
      log.warn("Could not cache idempotent result for {}: {}", idempotencyKey, ex.toString());
    }
  }

  private void release(String idempotencyKey) {
    try {
      idempotencyStore.release(idempotencyKey);
    }
    catch (DataAccessException ex) {
      log.warn("Could not release idempotency reservation for {}: {}", idempotencyKey, ex.toString());
    }
  }

  private static void logOutcome(String idempotencyKey, PaymentOutcome outcome) {
    log.info("payment {} status={} replayed={} idempotencyKey={}",
        outcome.body().paymentId(), outcome.body().status(), outcome.replayed(), idempotencyKey);
  }
}
