# High-Concurrency Reference & Code Templates

Detailed code patterns and Prometheus queries used by the `high-concurrency-test` skill in this repository.

---

## 1. Ordered Distributed Lock with Jittered Backoff & Lua Safe Release

Key files:
- `payment/src/main/java/com/example/payment/lock/RedisDistributedLock.java`
- `payment/src/main/java/com/example/payment/lock/InMemoryDistributedLock.java`

### Pattern
```java
List<String> sortedResources = resources.stream()
    .filter(r -> r != null && !r.isBlank())
    .distinct()
    .sorted() // Prevents opposite-direction (A->B vs B->A) lock deadlocks
    .toList();
```

### Why Jitter Matters Under Contention
When 50+ threads across multiple pods contend on a hot merchant account lock, fixed sleep intervals cause synchronized retry waves ("thundering herd"). Adding bounded random jitter spreads wakeups evenly:
```java
long jitterMs = ThreadLocalRandom.current().nextLong(2L, 9L);
Thread.sleep(Math.min(backoffMs + jitterMs, remainingMs));
backoffMs = Math.min(50L, backoffMs * 2);
```

---

## 2. Double-Checked Idempotency + Ordered Row Locks + Atomic SQL Guard

Key files:
- `payment/src/main/java/com/example/payment/ledger/LedgerService.java`
- `payment/src/main/java/com/example/payment/ledger/LedgerStore.java`

### Pattern
```java
@Transactional
public PaymentOutcome transfer(TransferCommand command) {
  // 1. Fast pre-lock check
  Optional<PaymentRow> existing = store.findByIdempotencyKey(command.idempotencyKey());
  if (existing.isPresent()) {
    return replay(existing.get(), command.requestHash());
  }

  // 2. Deterministic row-lock order (ORDER BY id FOR UPDATE) prevents DB deadlocks
  List<AccountRow> locked = store.lockAccounts(command.fromAccountId(), command.toAccountId());

  // 3. Post-lock re-check prevents duplicate-key rollbacks when Redis is degraded
  existing = store.findByIdempotencyKey(command.idempotencyKey());
  if (existing.isPresent()) {
    return replay(existing.get(), command.requestHash());
  }

  // 4. Atomic SQL balance guard (second line of defense against overdraw)
  if (!store.debit(from.id(), command.amountMinor())) {
    return reject(command, "INSUFFICIENT_FUNDS");
  }
  store.credit(to.id(), command.amountMinor());
  // ...
}
```

### Atomic SQL Statements
```sql
-- Ordered pessimistic lock
SELECT id, owner_subject, currency, available_minor, version, status
FROM account
WHERE id IN (?, ?)
ORDER BY id
FOR UPDATE;

-- Atomic conditional debit (never overdraws even under READ COMMITTED)
UPDATE account
SET available_minor = available_minor - ?, version = version + 1
WHERE id = ? AND status = 'ACTIVE' AND available_minor >= ?;
```

---

## 3. Dynamic Bulkhead & RateLimiter Load Shedding

Key file:
- `payment/src/main/java/com/example/payment/resilience/PaymentResilienceGuard.java`

### Sizing Formula for High Concurrency
- **HikariCP `maximum-pool-size`**: `N_connections` (e.g., `20` per replica)
- **Bulkhead `maxConcurrentCalls`**: Set slightly below or equal to `N_connections * 1.5` (e.g., `24–32`) so slow/contended payment writes cannot starve read endpoints (`/api/accounts`, `/actuator/health`).
- **Lock Wait Timeout (`lock-wait-timeout`)**: Keep short (`200ms–2000ms`) so hot-account contention fails fast with `409 ACCOUNT_BUSY` (safe for client retry with the same `Idempotency-Key`) rather than holding threads for 30s.

---

## 4. Prometheus Queries for High-Concurrency Analysis

Use these PromQL queries in Grafana (`http://localhost:3000`) or Prometheus (`http://localhost:9090`) during a load test:

```promql
# 1. Throughput by outcome (posted, rejected, replayed)
sum by (status, replayed) (rate(payment_transfers_total[1m]))

# 2. High-concurrency load-shedding & contention rejections by reason
sum by (reason) (increase(payment_concurrency_rejections_total[5m]))

# 3. Distributed lock contention vs acquisition rate
sum by (outcome) (rate(payment_lock_events_total[1m]))

# 4. P95 & P99 transfer latency under contention
histogram_quantile(0.95, sum by (le) (rate(payment_transfer_duration_seconds_bucket[1m])))
histogram_quantile(0.99, sum by (le) (rate(payment_transfer_duration_seconds_bucket[1m])))

# 5. Bulkhead saturation (available concurrent write slots per replica)
resilience4j_bulkhead_available_concurrent_calls{name="paymentWrite"}
```
