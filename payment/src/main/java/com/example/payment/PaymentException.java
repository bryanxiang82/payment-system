package com.example.payment;

import java.util.UUID;

public final class PaymentException {

  private PaymentException() {
  }

  public static final class AccountNotFound extends RuntimeException {
    public AccountNotFound(UUID accountId) {
      super("Account " + accountId + " does not exist");
    }
  }

  public static final class PaymentNotFound extends RuntimeException {
    public PaymentNotFound(UUID paymentId) {
      super("Payment " + paymentId + " does not exist");
    }
  }

  public static final class DebitNotAllowed extends RuntimeException {
    public DebitNotAllowed() {
      super("This client is not allowed to debit the source account");
    }
  }

  public static final class ResourceAccessDenied extends RuntimeException {
    public ResourceAccessDenied() {
      super("You are not authorized to access this resource");
    }
  }

  public static final class IdempotencyInProgress extends RuntimeException {
    public IdempotencyInProgress() {
      super("A payment with this idempotency key is already in progress");
    }
  }

  public static final class IdempotencyMismatch extends RuntimeException {
    public IdempotencyMismatch() {
      super("This idempotency key was already used for a different payment request");
    }
  }

  public static final class InvalidIdempotencyKey extends RuntimeException {
    public InvalidIdempotencyKey() {
      super("Idempotency-Key must be 8 to 80 characters of letters, digits, '_' or '-'");
    }
  }

  public static final class AccountBusy extends RuntimeException {
    public AccountBusy(String resource) {
      super("Account lock contended for " + resource + "; retry with the same Idempotency-Key");
    }
  }

  public static final class TransferLimitExceeded extends RuntimeException {
    public TransferLimitExceeded(long maxTransferMinor, String currency) {
      super("Transfer exceeds configured maximum of " + maxTransferMinor + " minor units (" + currency + ")");
    }
  }

  public static final class RateLimitExceeded extends RuntimeException {
    public RateLimitExceeded() {
      super("Payment rate limit exceeded; retry shortly with the same Idempotency-Key");
    }
  }

  public static final class BulkheadFull extends RuntimeException {
    public BulkheadFull() {
      super("Too many concurrent payment writes in flight; retry shortly with the same Idempotency-Key");
    }
  }
}
