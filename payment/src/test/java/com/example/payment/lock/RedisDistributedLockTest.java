package com.example.payment.lock;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import com.example.payment.config.PaymentRuntimeProperties;
import com.example.payment.lock.DistributedLock.LockHandle;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

class RedisDistributedLockTest {

  private FakeRedisLockBackend backend;

  private PaymentRuntimeProperties properties;

  private RedisDistributedLock distributedLock;

  @BeforeEach
  void setUp() {
    backend = new FakeRedisLockBackend();
    properties = new PaymentRuntimeProperties();
    properties.setLockWaitTimeout(Duration.ofMillis(60));
    properties.setLockLeaseTtl(Duration.ofMillis(1_000));
    distributedLock = new RedisDistributedLock(backend.template(), properties);
  }

  @AfterEach
  void tearDown() {
    distributedLock.shutdown();
  }

  @Test
  void locksResourcesInSortedOrderAndUnlocksWithOwnerVerification() {
    try (LockHandle handle = distributedLock.acquire(List.of("account:zzz", "account:aaa", "account:zzz"))) {
      assertThat(handle).isInstanceOf(LockHandle.Acquired.class);
      assertThat(backend.acquiredOrder()).containsExactly(
          "payment:lock:account:aaa",
          "payment:lock:account:zzz");
      assertThat(backend.activeKeys()).containsOnly(
          "payment:lock:account:aaa",
          "payment:lock:account:zzz");
    }

    assertThat(backend.activeKeys()).isEmpty();
    assertThat(backend.unlockedOrder()).containsExactly(
        "payment:lock:account:zzz",
        "payment:lock:account:aaa");
  }

  @Test
  void rollsBackFirstKeyWhenSecondKeyIsContended() {
    backend.preLock("payment:lock:account:zzz", "other-pod-token");

    LockHandle handle = distributedLock.acquire(List.of("account:aaa", "account:zzz"));

    assertThat(handle).isEqualTo(new LockHandle.Contended("account:zzz"));
    assertThat(backend.activeKeys()).containsOnly("payment:lock:account:zzz");
    assertThat(backend.ownerOf("payment:lock:account:zzz")).isEqualTo("other-pod-token");
  }

  @Test
  void degradesGracefullyWhenRedisIsDown() {
    backend.setUnavailable(true);

    try (LockHandle handle = distributedLock.acquire("account:aaa")) {
      assertThat(handle).isInstanceOf(LockHandle.Degraded.class);
    }
  }

  @Test
  void watchdogRenewsHeldLockWhileActive() throws InterruptedException {
    try (LockHandle handle = distributedLock.acquire("account:renew")) {
      assertThat(handle).isInstanceOf(LockHandle.Acquired.class);
      Thread.sleep(450);
      assertThat(backend.renewalCount()).isGreaterThanOrEqualTo(1);
    }
  }

  private static final class FakeRedisLockBackend {

    private final Map<String, String> store = new ConcurrentHashMap<>();

    private final List<String> acquiredOrder = new CopyOnWriteArrayList<>();

    private final List<String> unlockedOrder = new CopyOnWriteArrayList<>();

    private final AtomicBoolean unavailable = new AtomicBoolean(false);

    private volatile int renewals;

    private final ValueOperations<String, String> valueOps;

    @SuppressWarnings("unchecked")
    FakeRedisLockBackend() {
      this.valueOps = (ValueOperations<String, String>) Proxy.newProxyInstance(
          ValueOperations.class.getClassLoader(),
          new Class<?>[] { ValueOperations.class },
          (proxy, method, args) -> {
            if ("setIfAbsent".equals(method.getName()) && args != null && args.length == 3) {
              if (unavailable.get()) {
                throw new DataAccessResourceFailureException("Simulated Redis outage");
              }
              String key = (String) args[0];
              String token = (String) args[1];
              boolean ok = store.putIfAbsent(key, token) == null;
              if (ok) {
                acquiredOrder.add(key);
              }
              return ok;
            }
            throw new UnsupportedOperationException(method.getName());
          });
    }

    StringRedisTemplate template() {
      return new StringRedisTemplate() {
        @Override
        public void afterPropertiesSet() {
        }

        @Override
        public ValueOperations<String, String> opsForValue() {
          return valueOps;
        }

        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
          if (unavailable.get()) {
            throw new DataAccessResourceFailureException("Simulated Redis outage");
          }
          String key = keys.get(0);
          String expectedOwner = (String) args[0];
          if (script == RedisDistributedLock.UNLOCK_SCRIPT) {
            boolean removed = store.remove(key, expectedOwner);
            if (removed) {
              unlockedOrder.add(key);
            }
            return script.getResultType().cast(removed ? 1L : 0L);
          }
          if (script == RedisDistributedLock.RENEW_SCRIPT) {
            boolean matches = expectedOwner.equals(store.get(key));
            if (matches) {
              renewals++;
            }
            return script.getResultType().cast(matches ? 1L : 0L);
          }
          throw new UnsupportedOperationException("Unexpected script");
        }
      };
    }

    void preLock(String key, String owner) {
      store.put(key, owner);
    }

    void setUnavailable(boolean flag) {
      unavailable.set(flag);
    }

    List<String> acquiredOrder() {
      return new ArrayList<>(acquiredOrder);
    }

    List<String> unlockedOrder() {
      return new ArrayList<>(unlockedOrder);
    }

    List<String> activeKeys() {
      return new ArrayList<>(store.keySet());
    }

    String ownerOf(String key) {
      return store.get(key);
    }

    int renewalCount() {
      return renewals;
    }
  }
}
