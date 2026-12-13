---
name: high-concurrency-test
description: Designs high-concurrency architectural plans, implements thread-safe and distributed concurrency controls, and generates synchronized multi-threaded simulation tests and live load scripts for Spring Boot microservices. Use when the user asks to simulate high concurrency, stress test endpoints, prevent double spending or race conditions, handle hot-account contention, prevent deadlocks, survive duplicate idempotency storms, or configure Bulkhead and RateLimiter load shedding.
---

# High-Concurrency Simulation & Protection Skill

Provides a repeatable workflow to diagnose race conditions and throughput bottlenecks, produce a concrete concurrency architecture plan, write production-safe concurrency code, and prove invariants with synchronized multi-threaded tests.

## Workflow Checklist

Copy and track this checklist when handling a high-concurrency request:

```markdown
High-Concurrency Progress:
- [ ] Step 1: Identify shared mutable state, contention hotspots, and failure modes
- [ ] Step 2: Present the 5-Layer High-Concurrency Architecture Plan
- [ ] Step 3: Implement or harden concurrency control code
- [ ] Step 4: Write synchronized barrier (`CountDownLatch`) JUnit simulation tests
- [ ] Step 5: Verify invariants (zero overdraw, exact-once idempotency, zero deadlocks, clean load shedding)
```

---

## Step 1: Diagnose Failure Modes

Classify the user's scenario into one or more of the four canonical high-concurrency hazards:

| Hazard | Symptom Under Burst Load | Root Cause |
|--------|--------------------------|------------|
| **1. Hot-Resource Race / Overdraw** | Negative balance, lost updates, double spend | Read-check-write without pessimistic lock or atomic SQL guard |
| **2. Opposite-Direction Deadlock (`A <-> B`)** | Threads hang until DB lock timeout (`504`/`500`) | Thread 1 locks `A` then `B`; Thread 2 locks `B` then `A` |
| **3. Duplicate Retry Storm (`Idempotency-Key`)** | Duplicate ledger entries or `DuplicateKeyException` rollbacks | Concurrent retries bypass cache check before first request commits |
| **4. Traffic Spike / Pool Starvation** | HikariCP connection pool exhausted; cascading latency | Unbounded concurrent writes waiting on DB/Redis locks |

---

## Step 2: Present the 5-Layer High-Concurrency Plan

Always structure the recommended plan from outermost traffic guard to innermost database invariant:

1. **Layer 1 — Edge & Service Load Shedding (Resilience4j `RateLimiter` + `Bulkhead`)**
   - Reject excess bursts at the perimeter (`429 RATE_LIMIT_EXCEEDED`, `503 BULKHEAD_FULL`) before threads block on HikariCP connections.
   - Keep `payment.runtime.*` properties dynamically refreshable via `PaymentResilienceGuard.syncWithRuntimeProperties()`.
2. **Layer 2 — Fast In-Flight Idempotency Reservation (`SET NX` + Cache Replay)**
   - Reserve `payment:idem:reserve:{key}` in Redis (`SET NX EX 30s`).
   - Concurrent duplicates while in flight fail fast with `409 IDEMPOTENCY_IN_PROGRESS`; completed keys return cached `201`/`422` with `Idempotency-Replayed: true` without touching the database.
3. **Layer 3 — Deterministic Distributed Lock Ordering + Jittered Backoff**
   - Sort lock keys lexicographically (`account:{id}`) before acquiring (`RedisDistributedLock` / `InMemoryDistributedLock`).
   - Use bounded wait timeout (`409 ACCOUNT_BUSY` fast-fail), watchdog lease renewal, Lua owner-token unlock, and random backoff jitter (`2..9ms`) to prevent thundering herds.
4. **Layer 4 — Database Pessimistic Lock Ordering + Double-Checked Idempotency + Atomic SQL**
   - Lock rows in UUID order (`SELECT ... FROM account WHERE id IN (?, ?) ORDER BY id FOR UPDATE`).
   - Re-check `findByIdempotencyKey` **after** acquiring row locks so concurrent fallback threads return `replay(...)` instead of triggering constraint rollbacks.
   - Enforce balance guard in SQL: `UPDATE account SET available_minor = available_minor - ?, version = version + 1 WHERE id = ? AND status = 'ACTIVE' AND available_minor >= ?`.
5. **Layer 5 — Transactional Outbox (`FOR UPDATE SKIP LOCKED`) + Idempotent Consumer**
   - Decouple Kafka broker latency from the ledger transaction; poll outbox batches with `FOR UPDATE SKIP LOCKED` and deduplicate consumers by `event_id` primary key.

For copy-ready implementation templates of each layer, see [reference.md](reference.md).

---

## Step 3: Simulate High Concurrency in Code

### A. Synchronized JUnit Barrier Test (`CountDownLatch`)
Never use sequential loops or staggered `Thread.sleep` to test concurrency. Always align threads with a `ready` latch and release them at the exact same nanosecond with a `startGate` latch:

```java
int threads = 40;
ExecutorService pool = Executors.newFixedThreadPool(threads);
CountDownLatch ready = new CountDownLatch(threads);
CountDownLatch startGate = new CountDownLatch(1);

for (int i = 0; i < threads; i++) {
  futures.add(pool.submit(() -> {
    ready.countDown();
    startGate.await(10, TimeUnit.SECONDS);
    return paymentService.pay(key, request, "payment-client");
  }));
}
assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
startGate.countDown(); // All threads fire simultaneously
```

Reference implementation in this repository:
- `payment/src/test/java/com/example/payment/HighConcurrencySimulationTest.java`

### B. Live Cluster HTTP Load Simulation
To stress-test the running Gateway + multi-replica `payment-system` + Redis + Postgres + Kafka stack and watch Grafana (`http://localhost:3000`) & Prometheus (`http://localhost:9090`):

```powershell
powershell -ExecutionPolicy Bypass -File .\payment\scripts\simulate-high-concurrency.ps1 -Concurrency 25 -Scenario All
```

---

## Step 4: Mandatory Invariants to Assert

Every high-concurrency test or simulation must assert:
1. **Conservation of Money**: `sum(available_minor)` across all accounts before == after.
2. **Non-Negative Balance**: `available_minor >= 0` at all times; excess debits return `422 INSUFFICIENT_FUNDS`.
3. **Exact-Once Side Effects**: For `N` concurrent requests with the same `Idempotency-Key`, `createdFirstTime == 1`, `count(payment) == 1`, `count(ledger_entry) == 2`, `count(outbox_event) == 1`.
4. **Deadlock Freedom**: `N` concurrent `A -> B` and `B -> A` transfers all finish within a strict timeout (`< 30s`) with zero `DeadlockLoserDataAccessException`.
5. **Observability Telemetry**: Verify `payment_transfers_total`, `payment_lock_events_total`, and `payment_concurrency_rejections_total{reason="rate_limit"|"bulkhead_full"|"account_busy"|"idempotency_in_progress"}` at `/actuator/prometheus`.
