package com.example.payment.lock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.example.payment.config.PaymentRuntimeProperties;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("test")
public class InMemoryDistributedLock implements DistributedLock {

  private final ConcurrentHashMap<String, String> owners = new ConcurrentHashMap<>();

  private final PaymentRuntimeProperties runtimeProperties;

  public InMemoryDistributedLock(PaymentRuntimeProperties runtimeProperties) {
    this.runtimeProperties = runtimeProperties;
  }

  @Override
  public LockHandle acquire(List<String> resources) {
    List<String> sortedResources = resources.stream()
        .filter(resource -> resource != null && !resource.isBlank())
        .distinct()
        .sorted()
        .toList();
    if (sortedResources.isEmpty()) {
      return new LockHandle.Acquired(() -> {
      });
    }

    String ownerToken = UUID.randomUUID().toString();
    long deadlineNs = System.nanoTime()
        + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, runtimeProperties.getLockWaitTimeout().toMillis()));
    List<String> acquired = new ArrayList<>(sortedResources.size());

    for (String resource : sortedResources) {
      if (!tryAcquireSingle(resource, ownerToken, deadlineNs)) {
        unlockAll(acquired, ownerToken);
        return new LockHandle.Contended(resource);
      }
      acquired.add(resource);
    }

    AtomicBoolean released = new AtomicBoolean(false);
    return new LockHandle.Acquired(() -> {
      if (released.compareAndSet(false, true)) {
        unlockAll(acquired, ownerToken);
      }
    });
  }

  private boolean tryAcquireSingle(String resource, String ownerToken, long deadlineNs) {
    while (true) {
      if (owners.putIfAbsent(resource, ownerToken) == null) {
        return true;
      }
      long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
      if (remainingMs <= 0L) {
        return false;
      }
      try {
        long sleepMs = ThreadLocalRandom.current().nextLong(1L, 6L);
        Thread.sleep(Math.min(sleepMs, remainingMs));
      }
      catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
  }

  private void unlockAll(List<String> resources, String ownerToken) {
    List<String> reverse = new ArrayList<>(resources);
    Collections.reverse(reverse);
    for (String resource : reverse) {
      owners.remove(resource, ownerToken);
    }
  }

  public void clear() {
    owners.clear();
  }
}
