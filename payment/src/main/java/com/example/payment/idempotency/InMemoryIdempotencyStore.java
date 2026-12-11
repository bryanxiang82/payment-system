package com.example.payment.idempotency;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("test")
public class InMemoryIdempotencyStore implements IdempotencyStore {

  private final ConcurrentHashMap<String, CachedResponse> results = new ConcurrentHashMap<>();

  private final Set<String> inflight = ConcurrentHashMap.newKeySet();

  @Override
  public Reservation reserve(String key) {
    CachedResponse cached = results.get(key);
    if (cached != null) {
      return new Reservation.Completed(cached);
    }
    if (!inflight.add(key)) {
      cached = results.get(key);
      if (cached != null) {
        return new Reservation.Completed(cached);
      }
      return new Reservation.InProgress();
    }
    cached = results.get(key);
    if (cached != null) {
      inflight.remove(key);
      return new Reservation.Completed(cached);
    }
    return new Reservation.Acquired();
  }

  @Override
  public void remember(String key, CachedResponse response) {
    results.put(key, response);
    inflight.remove(key);
  }

  @Override
  public void release(String key) {
    inflight.remove(key);
  }

  public void clear() {
    results.clear();
    inflight.clear();
  }
}
