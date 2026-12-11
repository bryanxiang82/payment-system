package com.example.payment.idempotency;

public interface IdempotencyStore {

  Reservation reserve(String key);

  void remember(String key, CachedResponse response);

  void release(String key);

  record CachedResponse(String requestHash, int httpStatus, String bodyJson) {
  }

  sealed interface Reservation permits Reservation.Acquired, Reservation.InProgress, Reservation.Completed {
    record Acquired() implements Reservation {
    }

    record InProgress() implements Reservation {
    }

    record Completed(CachedResponse response) implements Reservation {
    }
  }
}
