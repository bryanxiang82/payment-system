package com.example.payment.lock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.example.payment.config.PaymentRuntimeProperties;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
@Profile("!test")
public class RedisDistributedLock implements DistributedLock {

  private static final Logger log = LoggerFactory.getLogger(RedisDistributedLock.class);

  static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>("""
      if redis.call('get', KEYS[1]) == ARGV[1] then
        return redis.call('del', KEYS[1])
      else
        return 0
      end
      """, Long.class);

  static final DefaultRedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>("""
      if redis.call('get', KEYS[1]) == ARGV[1] then
        return redis.call('pexpire', KEYS[1], ARGV[2])
      else
        return 0
      end
      """, Long.class);

  private final StringRedisTemplate redis;

  private final PaymentRuntimeProperties runtimeProperties;

  private final ScheduledExecutorService watchdog;

  public RedisDistributedLock(StringRedisTemplate redis, PaymentRuntimeProperties runtimeProperties) {
    this.redis = redis;
    this.runtimeProperties = runtimeProperties;
    this.watchdog = Executors.newSingleThreadScheduledExecutor(runnable -> {
      Thread thread = new Thread(runnable, "redis-lock-watchdog");
      thread.setDaemon(true);
      return thread;
    });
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
    long leaseMs = Math.max(1_000L, runtimeProperties.getLockLeaseTtl().toMillis());
    long deadlineNs = System.nanoTime()
        + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, runtimeProperties.getLockWaitTimeout().toMillis()));
    List<String> acquiredKeys = new ArrayList<>(sortedResources.size());

    try {
      for (String resource : sortedResources) {
        String key = lockKey(resource);
        if (!tryAcquireSingle(key, ownerToken, leaseMs, deadlineNs)) {
          unlockQuietly(acquiredKeys, ownerToken);
          return new LockHandle.Contended(resource);
        }
        acquiredKeys.add(key);
      }
    }
    catch (DataAccessException ex) {
      log.warn("Redis distributed lock unavailable; falling back to Postgres row locks: {}", ex.toString());
      unlockQuietly(acquiredKeys, ownerToken);
      return new LockHandle.Degraded();
    }

    long renewIntervalMs = Math.max(250L, leaseMs / 3);
    AtomicBoolean released = new AtomicBoolean(false);
    ScheduledFuture<?> renewal = watchdog.scheduleAtFixedRate(
        () -> renewQuietly(acquiredKeys, ownerToken, leaseMs, released),
        renewIntervalMs,
        renewIntervalMs,
        TimeUnit.MILLISECONDS);

    return new LockHandle.Acquired(() -> {
      if (released.compareAndSet(false, true)) {
        renewal.cancel(false);
        unlockQuietly(acquiredKeys, ownerToken);
      }
    });
  }

  private boolean tryAcquireSingle(String key, String ownerToken, long leaseMs, long deadlineNs) {
    long backoffMs = 15L;
    while (true) {
      Boolean locked = redis.opsForValue().setIfAbsent(key, ownerToken, Duration.ofMillis(leaseMs));
      if (Boolean.TRUE.equals(locked)) {
        return true;
      }
      long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
      if (remainingMs <= 0L) {
        return false;
      }
      try {
        long jitterMs = ThreadLocalRandom.current().nextLong(2L, 9L);
        Thread.sleep(Math.min(backoffMs + jitterMs, remainingMs));
      }
      catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        return false;
      }
      backoffMs = Math.min(50L, backoffMs * 2);
    }
  }

  private void renewQuietly(List<String> keys, String ownerToken, long leaseMs, AtomicBoolean released) {
    if (released.get()) {
      return;
    }
    String leaseArg = Long.toString(leaseMs);
    for (String key : keys) {
      if (released.get()) {
        return;
      }
      try {
        redis.execute(RENEW_SCRIPT, List.of(key), ownerToken, leaseArg);
      }
      catch (DataAccessException ex) {
        log.warn("Could not renew Redis lock {}: {}", key, ex.toString());
      }
    }
  }

  private void unlockQuietly(List<String> keys, String ownerToken) {
    List<String> reverse = new ArrayList<>(keys);
    Collections.reverse(reverse);
    for (String key : reverse) {
      try {
        redis.execute(UNLOCK_SCRIPT, List.of(key), ownerToken);
      }
      catch (DataAccessException ex) {
        log.warn("Could not release Redis lock {}: {}", key, ex.toString());
      }
    }
  }

  static String lockKey(String resource) {
    return "payment:lock:" + resource;
  }

  @PreDestroy
  public void shutdown() {
    watchdog.shutdownNow();
  }
}
