package com.example.payment.api;

import com.example.payment.PaymentException;
import com.example.payment.money.Money.InvalidMoneyException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ApiError> invalidBody(MethodArgumentNotValidException ex) {
    String message = ex.getBindingResult().getFieldErrors().stream()
        .map(error -> error.getField() + " " + error.getDefaultMessage())
        .reduce((left, right) -> left + ", " + right)
        .orElse("Request body is invalid");
    return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", message));
  }

  @ExceptionHandler(MissingRequestHeaderException.class)
  public ResponseEntity<ApiError> missingHeader(MissingRequestHeaderException ex) {
    return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", ex.getHeaderName() + " is required"));
  }

  @ExceptionHandler(InvalidMoneyException.class)
  public ResponseEntity<ApiError> invalidMoney(InvalidMoneyException ex) {
    return ResponseEntity.badRequest().body(new ApiError("INVALID_MONEY", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.InvalidIdempotencyKey.class)
  public ResponseEntity<ApiError> invalidKey(PaymentException.InvalidIdempotencyKey ex) {
    return ResponseEntity.badRequest().body(new ApiError("INVALID_IDEMPOTENCY_KEY", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.AccountNotFound.class)
  public ResponseEntity<ApiError> missingAccount(PaymentException.AccountNotFound ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiError("ACCOUNT_NOT_FOUND", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.PaymentNotFound.class)
  public ResponseEntity<ApiError> missingPayment(PaymentException.PaymentNotFound ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiError("PAYMENT_NOT_FOUND", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.DebitNotAllowed.class)
  public ResponseEntity<ApiError> debitNotAllowed(PaymentException.DebitNotAllowed ex) {
    return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ApiError("DEBIT_NOT_ALLOWED", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.ResourceAccessDenied.class)
  public ResponseEntity<ApiError> resourceAccessDenied(PaymentException.ResourceAccessDenied ex) {
    return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ApiError("RESOURCE_ACCESS_DENIED", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.IdempotencyInProgress.class)
  public ResponseEntity<ApiError> inProgress(PaymentException.IdempotencyInProgress ex) {
    return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError("IDEMPOTENCY_IN_PROGRESS", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.IdempotencyMismatch.class)
  public ResponseEntity<ApiError> mismatch(PaymentException.IdempotencyMismatch ex) {
    return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError("IDEMPOTENCY_MISMATCH", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.AccountBusy.class)
  public ResponseEntity<ApiError> accountBusy(PaymentException.AccountBusy ex) {
    return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError("ACCOUNT_BUSY", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.TransferLimitExceeded.class)
  public ResponseEntity<ApiError> transferLimitExceeded(PaymentException.TransferLimitExceeded ex) {
    return ResponseEntity.status(422)
        .body(new ApiError("TRANSFER_LIMIT_EXCEEDED", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.RateLimitExceeded.class)
  public ResponseEntity<ApiError> rateLimitExceeded(PaymentException.RateLimitExceeded ex) {
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .body(new ApiError("RATE_LIMIT_EXCEEDED", ex.getMessage()));
  }

  @ExceptionHandler(PaymentException.BulkheadFull.class)
  public ResponseEntity<ApiError> bulkheadFull(PaymentException.BulkheadFull ex) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(new ApiError("BULKHEAD_FULL", ex.getMessage()));
  }

  @ExceptionHandler({ DataAccessResourceFailureException.class, QueryTimeoutException.class })
  public ResponseEntity<ApiError> ledgerDown(RuntimeException ex) {
    log.error("Ledger unavailable", ex);
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(new ApiError("LEDGER_UNAVAILABLE", "The ledger is unavailable"));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  public ResponseEntity<ApiError> notFound(NoResourceFoundException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiError("NOT_FOUND", "Resource not found"));
  }
}
