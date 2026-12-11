package com.example.payment.lock;

import java.util.List;

public interface DistributedLock {

  LockHandle acquire(List<String> resources);

  default LockHandle acquire(String resource) {
    return acquire(List.of(resource));
  }

  sealed interface LockHandle extends AutoCloseable
      permits LockHandle.Acquired, LockHandle.Contended, LockHandle.Degraded {

    @Override
    default void close() {
    }

    record Acquired(Runnable releaser) implements LockHandle {
      @Override
      public void close() {
        releaser.run();
      }
    }

    record Contended(String resource) implements LockHandle {
    }

    record Degraded() implements LockHandle {
    }
  }
}
