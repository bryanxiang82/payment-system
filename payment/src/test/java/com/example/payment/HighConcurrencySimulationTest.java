package com.example.payment;

import static com.example.payment.ledger.SeedAccounts.ALICE;
import static com.example.payment.ledger.SeedAccounts.BOB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.example.payment.api.AccountView;
import com.example.payment.api.CreatePaymentRequest;
import com.example.payment.config.PaymentRuntimeProperties;
import com.example.payment.idempotency.InMemoryIdempotencyStore;
import com.example.payment.ledger.LedgerService.PaymentOutcome;
import com.example.payment.lock.InMemoryDistributedLock;
import com.example.payment.resilience.PaymentResilienceGuard;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HighConcurrencySimulationTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private JsonMapper jsonMapper;

  @Autowired
  private JdbcTemplate jdbc;

  @Autowired
  private InMemoryIdempotencyStore idempotencyStore;

  @Autowired
  private InMemoryDistributedLock distributedLock;

  @Autowired
  private PaymentRuntimeProperties runtimeProperties;

  @Autowired
  private PaymentResilienceGuard resilienceGuard;

  @Autowired
  private PaymentService paymentService;

  private RequestPostProcessor paymentToken;

  @BeforeEach
  void reset() {
    jdbc.update("DELETE FROM ledger_entry");
    jdbc.update("DELETE FROM outbox_event");
    jdbc.update("DELETE FROM audit_log");
    jdbc.update("DELETE FROM payment");
    jdbc.update("UPDATE account SET available_minor = 100000, version = 0, status = 'ACTIVE' WHERE id = ?",
        ALICE.toString());
    jdbc.update("UPDATE account SET available_minor = 25000, version = 0, status = 'ACTIVE' WHERE id = ?",
        BOB.toString());
    jdbc.update("INSERT INTO account_grant (account_id, client_subject) VALUES (?, 'payment-client') ON CONFLICT DO NOTHING",
        BOB.toString());
    idempotencyStore.clear();
    distributedLock.clear();
    restoreDefaultRuntimeProperties();
    if (paymentToken == null) {
      paymentToken = token("payment-client", "payment.read", "payment.write");
    }
  }

  @AfterEach
  void restoreDefaults() {
    restoreDefaultRuntimeProperties();
  }

  private void restoreDefaultRuntimeProperties() {
    runtimeProperties.setMaxTransferMinor(5_000_000L);
    runtimeProperties.setLockWaitTimeout(Duration.ofSeconds(5));
    runtimeProperties.setLockLeaseTtl(Duration.ofSeconds(10));
    runtimeProperties.setBulkheadMaxConcurrentCalls(64);
    runtimeProperties.setBulkheadMaxWaitDuration(Duration.ofSeconds(2));
    runtimeProperties.setRateLimitForPeriod(500);
    runtimeProperties.setRateLimitRefreshPeriod(Duration.ofSeconds(1));
    runtimeProperties.setRateLimitTimeoutDuration(Duration.ofSeconds(1));
    resilienceGuard.syncWithRuntimeProperties();
  }

  @Test
  void hotAccountDebitBurstCannotOverdrawAndConservesTotalMoney() throws Exception {
    int totalThreads = 40;
    ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
    CountDownLatch ready = new CountDownLatch(totalThreads);
    CountDownLatch startGate = new CountDownLatch(1);

    try {
      List<Future<PaymentOutcome>> futures = new ArrayList<>(totalThreads);
      CreatePaymentRequest request = new CreatePaymentRequest(ALICE, BOB, "50.00", "USD");

      for (int i = 0; i < totalThreads; i++) {
        String key = "hot-burst-key-%04d".formatted(i);
        futures.add(pool.submit(() -> {
          ready.countDown();
          startGate.await(10, TimeUnit.SECONDS);
          return paymentService.pay(key, request, "payment-client");
        }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      startGate.countDown();

      int postedCount = 0;
      int rejectedInsufficientFundsCount = 0;
      for (Future<PaymentOutcome> future : futures) {
        PaymentOutcome outcome = future.get(30, TimeUnit.SECONDS);
        if (outcome.httpStatus() == 201 && "POSTED".equals(outcome.body().status())) {
          postedCount++;
        }
        else if (outcome.httpStatus() == 422 && "INSUFFICIENT_FUNDS".equals(outcome.body().rejectionReason())) {
          rejectedInsufficientFundsCount++;
        }
      }

      assertThat(postedCount).isEqualTo(20);
      assertThat(rejectedInsufficientFundsCount).isEqualTo(20);
      assertThat(balance(ALICE)).isZero();
      assertThat(balance(BOB)).isEqualTo(125_000L);
      assertThat(balance(ALICE) + balance(BOB)).isEqualTo(125_000L);
      assertThat(count("payment")).isEqualTo(40);
      assertThat(count("ledger_entry")).isEqualTo(40);
    }
    finally {
      pool.shutdownNow();
    }
  }

  @Test
  void bidirectionalTransfersBetweenAliceAndBobNeverDeadlockAndConserveMoney() throws Exception {
    int pairs = 15;
    int totalThreads = pairs * 2;
    ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
    CountDownLatch ready = new CountDownLatch(totalThreads);
    CountDownLatch startGate = new CountDownLatch(1);

    try {
      List<Future<PaymentOutcome>> futures = new ArrayList<>(totalThreads);
      CreatePaymentRequest aliceToBob = new CreatePaymentRequest(ALICE, BOB, "10.00", "USD");
      CreatePaymentRequest bobToAlice = new CreatePaymentRequest(BOB, ALICE, "10.00", "USD");

      for (int i = 0; i < pairs; i++) {
        String keyForward = "bidir-ab-key-%04d".formatted(i);
        String keyReverse = "bidir-ba-key-%04d".formatted(i);
        futures.add(pool.submit(() -> {
          ready.countDown();
          startGate.await(10, TimeUnit.SECONDS);
          return paymentService.pay(keyForward, aliceToBob, "payment-client");
        }));
        futures.add(pool.submit(() -> {
          ready.countDown();
          startGate.await(10, TimeUnit.SECONDS);
          return paymentService.pay(keyReverse, bobToAlice, "payment-client");
        }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      startGate.countDown();

      for (Future<PaymentOutcome> future : futures) {
        PaymentOutcome outcome = future.get(30, TimeUnit.SECONDS);
        assertThat(outcome.httpStatus()).isEqualTo(201);
        assertThat(outcome.body().status()).isEqualTo("POSTED");
      }

      assertThat(balance(ALICE)).isEqualTo(100_000L);
      assertThat(balance(BOB)).isEqualTo(25_000L);
      assertThat(balance(ALICE) + balance(BOB)).isEqualTo(125_000L);
      assertThat(count("payment")).isEqualTo(totalThreads);
      assertThat(count("ledger_entry")).isEqualTo(totalThreads * 2);
      assertThat(count("outbox_event")).isEqualTo(totalThreads);
    }
    finally {
      pool.shutdownNow();
    }
  }

  @Test
  void duplicateIdempotencyKeyStormExecutesTransferExactlyOnce() throws Exception {
    int stormThreads = 50;
    ExecutorService pool = Executors.newFixedThreadPool(stormThreads);
    CountDownLatch ready = new CountDownLatch(stormThreads);
    CountDownLatch startGate = new CountDownLatch(1);

    String sharedKey = "storm-idem-key-0001";
    CreatePaymentRequest request = new CreatePaymentRequest(ALICE, BOB, "25.00", "USD");

    AtomicInteger createdFirstTime = new AtomicInteger();
    AtomicInteger replayedSuccess = new AtomicInteger();
    AtomicInteger inProgressConflict = new AtomicInteger();

    try {
      List<Future<Void>> futures = new ArrayList<>(stormThreads);
      for (int i = 0; i < stormThreads; i++) {
        futures.add(pool.submit(() -> {
          ready.countDown();
          startGate.await(10, TimeUnit.SECONDS);
          try {
            PaymentOutcome outcome = paymentService.pay(sharedKey, request, "payment-client");
            assertThat(outcome.httpStatus()).isEqualTo(201);
            if (outcome.replayed()) {
              replayedSuccess.incrementAndGet();
            }
            else {
              createdFirstTime.incrementAndGet();
            }
          }
          catch (PaymentException.IdempotencyInProgress ex) {
            inProgressConflict.incrementAndGet();
          }
          return null;
        }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      startGate.countDown();

      for (Future<Void> future : futures) {
        future.get(30, TimeUnit.SECONDS);
      }

      assertThat(createdFirstTime.get()).isEqualTo(1);
      assertThat(createdFirstTime.get() + replayedSuccess.get() + inProgressConflict.get()).isEqualTo(stormThreads);
      assertThat(balance(ALICE)).isEqualTo(97_500L);
      assertThat(balance(BOB)).isEqualTo(27_500L);
      assertThat(count("payment")).isEqualTo(1);
      assertThat(count("ledger_entry")).isEqualTo(2);
      assertThat(count("outbox_event")).isEqualTo(1);

      PaymentOutcome settledReplay = paymentService.pay(sharedKey, request, "payment-client");
      assertThat(settledReplay.httpStatus()).isEqualTo(201);
      assertThat(settledReplay.replayed()).isTrue();
      assertThat(balance(ALICE)).isEqualTo(97_500L);
    }
    finally {
      pool.shutdownNow();
    }
  }

  @Test
  void trafficSpikeTriggersRateLimiterAndBulkheadLoadSheddingCleanly() throws Exception {
    // 1. Simulate Bulkhead saturation (maxConcurrentCalls = 2, wait = 0ms)
    runtimeProperties.setBulkheadMaxConcurrentCalls(2);
    runtimeProperties.setBulkheadMaxWaitDuration(Duration.ZERO);
    runtimeProperties.setRateLimitForPeriod(500);
    runtimeProperties.setRateLimitTimeoutDuration(Duration.ofSeconds(1));
    resilienceGuard.syncWithRuntimeProperties();

    ExecutorService pool = Executors.newFixedThreadPool(12);
    CountDownLatch twoSlotsOccupied = new CountDownLatch(2);
    CountDownLatch releaseOccupiedSlots = new CountDownLatch(1);

    try {
      Callable<String> slotHolder = () -> resilienceGuard.executePaymentWrite(() -> {
        twoSlotsOccupied.countDown();
        try {
          releaseOccupiedSlots.await(10, TimeUnit.SECONDS);
        }
        catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
        }
        return "held";
      });

      Future<String> holder1 = pool.submit(slotHolder);
      Future<String> holder2 = pool.submit(slotHolder);
      assertThat(twoSlotsOccupied.await(5, TimeUnit.SECONDS)).isTrue();

      MvcResult bulkheadRejected = mockMvc.perform(post("/api/payments")
          .with(paymentToken)
          .header("Idempotency-Key", "bulkhead-shed-001")
          .contentType(MediaType.APPLICATION_JSON)
          .content("""
              {"fromAccountId":"%s","toAccountId":"%s","amount":"5.00","currency":"USD"}
              """.formatted(ALICE, BOB)))
          .andExpect(status().isServiceUnavailable())
          .andReturn();
      assertThat(bulkheadRejected.getResponse().getContentAsString(StandardCharsets.UTF_8))
          .contains("BULKHEAD_FULL");

      releaseOccupiedSlots.countDown();
      assertThat(holder1.get(5, TimeUnit.SECONDS)).isEqualTo("held");
      assertThat(holder2.get(5, TimeUnit.SECONDS)).isEqualTo("held");

      // 2. Simulate RateLimiter burst shedding (limitForPeriod = 3, timeout = 0ms)
      runtimeProperties.setBulkheadMaxConcurrentCalls(64);
      runtimeProperties.setBulkheadMaxWaitDuration(Duration.ofSeconds(1));
      runtimeProperties.setRateLimitForPeriod(3);
      runtimeProperties.setRateLimitRefreshPeriod(Duration.ofSeconds(10));
      runtimeProperties.setRateLimitTimeoutDuration(Duration.ZERO);
      resilienceGuard.syncWithRuntimeProperties();

      int rateLimitedCount = 0;
      int succeededCount = 0;
      for (int i = 0; i < 15; i++) {
        MvcResult result = mockMvc.perform(post("/api/payments")
            .with(paymentToken)
            .header("Idempotency-Key", "ratelimit-shed-%03d".formatted(i))
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"fromAccountId":"%s","toAccountId":"%s","amount":"1.00","currency":"USD"}
                """.formatted(ALICE, BOB)))
            .andReturn();
        if (result.getResponse().getStatus() == 429) {
          rateLimitedCount++;
        }
        else if (result.getResponse().getStatus() == 201) {
          succeededCount++;
        }
      }

      assertThat(rateLimitedCount).isGreaterThan(0);
      assertThat(succeededCount + rateLimitedCount).isEqualTo(15);
      assertThat(balance(ALICE) + balance(BOB)).isEqualTo(125_000L);

      MvcResult prometheus = mockMvc.perform(get("/actuator/prometheus"))
          .andExpect(status().isOk())
          .andReturn();
      assertThat(prometheus.getResponse().getContentAsString(StandardCharsets.UTF_8))
          .contains("payment_concurrency_rejections_total")
          .contains("reason=\"bulkhead_full\"")
          .contains("reason=\"rate_limit\"");
    }
    finally {
      releaseOccupiedSlots.countDown();
      pool.shutdownNow();
    }
  }

  private RequestPostProcessor token(String subject, String... scopes) {
    return jwt().jwt(token -> token
        .subject(subject)
        .claim("preferred_username", subject)
        .claim("scope", String.join(" ", scopes)))
        .authorities(java.util.Arrays.stream(scopes)
            .<GrantedAuthority>map(scope -> new SimpleGrantedAuthority("SCOPE_" + scope))
            .toList());
  }

  private long balance(UUID accountId) throws Exception {
    MvcResult result = mockMvc.perform(get("/api/accounts/" + accountId)
        .with(paymentToken))
        .andExpect(status().isOk())
        .andReturn();
    return jsonMapper.readValue(result.getResponse().getContentAsString(StandardCharsets.UTF_8), AccountView.class)
        .availableMinor();
  }

  private int count(String table) {
    Number count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Number.class);
    return count == null ? 0 : count.intValue();
  }
}
