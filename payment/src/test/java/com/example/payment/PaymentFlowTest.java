package com.example.payment;

import static com.example.payment.ledger.SeedAccounts.ALICE;
import static com.example.payment.ledger.SeedAccounts.BOB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.example.payment.api.AccountView;
import com.example.payment.api.ApiError;
import com.example.payment.api.AuditView;
import com.example.payment.api.ClusterStatusView;
import com.example.payment.api.CreatePaymentRequest;
import com.example.payment.api.PaymentView;
import com.example.payment.config.CorrelationFilter;
import com.example.payment.config.PaymentRuntimeProperties;
import com.example.payment.idempotency.InMemoryIdempotencyStore;
import com.example.payment.ledger.LedgerService.PaymentOutcome;
import com.example.payment.lock.DistributedLock.LockHandle;
import com.example.payment.lock.InMemoryDistributedLock;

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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentFlowTest {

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
  private PaymentService paymentService;

  private RequestPostProcessor paymentToken;

  private RequestPostProcessor observerToken;

  private RequestPostProcessor intruderToken;

  @BeforeEach
  void reset() throws Exception {
    jdbc.update("DELETE FROM ledger_entry");
    jdbc.update("DELETE FROM outbox_event");
    jdbc.update("DELETE FROM audit_log");
    jdbc.update("DELETE FROM payment");
    jdbc.update("UPDATE account SET available_minor = 100000, version = 0, status = 'ACTIVE' WHERE id = ?",
        ALICE.toString());
    jdbc.update("UPDATE account SET available_minor = 25000, version = 0, status = 'ACTIVE' WHERE id = ?",
        BOB.toString());
    idempotencyStore.clear();
    distributedLock.clear();
    runtimeProperties.setMaxTransferMinor(5_000_000L);
    runtimeProperties.setLockWaitTimeout(Duration.ofSeconds(2));
    if (paymentToken == null) {
      paymentToken = token("payment-client", "payment.read", "payment.write");
      observerToken = token("observer-client", "payment.read");
      intruderToken = token("intruder-client", "payment.read", "payment.write");
    }
  }

  @Test
  void issuesJwtAndPostsAPaymentOnce() throws Exception {
    MvcResult created = send(paymentToken, "pay-once-0001", "10.50", ALICE, BOB);
    assertThat(created.getResponse().getStatus()).isEqualTo(201);
    assertThat(created.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("false");
    PaymentView posted = read(created, PaymentView.class);
    assertThat(posted.status()).isEqualTo("POSTED");
    assertThat(posted.amountMinor()).isEqualTo(1050);
    assertThat(posted.actorSubject()).isEqualTo("payment-client");

    MvcResult replay = send(paymentToken, "pay-once-0001", "10.50", ALICE, BOB);
    assertThat(replay.getResponse().getStatus()).isEqualTo(201);
    assertThat(replay.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
    assertThat(read(replay, PaymentView.class).paymentId()).isEqualTo(posted.paymentId());

    assertThat(balance(ALICE)).isEqualTo(98950);
    assertThat(balance(BOB)).isEqualTo(26050);
    assertThat(count("ledger_entry")).isEqualTo(2);
    assertThat(count("outbox_event")).isEqualTo(1);
    assertThat(count("audit_log")).isEqualTo(1);

    MvcResult audit = mockMvc.perform(get("/api/audit")
        .with(paymentToken)
        .param("resourceId", posted.paymentId().toString()))
        .andExpect(status().isOk())
        .andReturn();
    AuditView[] events = read(audit, AuditView[].class);
    assertThat(events).hasSize(1);
    assertThat(events[0].action()).isEqualTo("PAYMENT_POSTED");
    assertThat(events[0].actorSubject()).isEqualTo("payment-client");
  }

  @Test
  void sameKeyWithADifferentBodyDoesNotMoveMoneyAgain() throws Exception {
    send(paymentToken, "pay-mismatch-01", "10.00", ALICE, BOB);
    MvcResult mismatch = send(paymentToken, "pay-mismatch-01", "12.00", ALICE, BOB);
    assertThat(mismatch.getResponse().getStatus()).isEqualTo(409);
    assertThat(read(mismatch, ApiError.class).error()).isEqualTo("IDEMPOTENCY_MISMATCH");
    assertThat(balance(ALICE)).isEqualTo(99000);
    assertThat(count("payment")).isEqualTo(1);
  }

  @Test
  void insufficientFundsIsStableAndCannotOverdraw() throws Exception {
    MvcResult rejected = send(paymentToken, "pay-too-much-1", "1000.01", ALICE, BOB);
    assertThat(rejected.getResponse().getStatus()).isEqualTo(422);
    PaymentView body = read(rejected, PaymentView.class);
    assertThat(body.rejectionReason()).isEqualTo("INSUFFICIENT_FUNDS");

    MvcResult replay = send(paymentToken, "pay-too-much-1", "1000.01", ALICE, BOB);
    assertThat(replay.getResponse().getStatus()).isEqualTo(422);
    assertThat(read(replay, PaymentView.class).paymentId()).isEqualTo(body.paymentId());
    assertThat(balance(ALICE)).isEqualTo(100000);
    assertThat(count("ledger_entry")).isZero();
  }

  @Test
  void concurrentDebitsCannotOverdrawTheSameAccount() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CreatePaymentRequest request = new CreatePaymentRequest(ALICE, BOB, "600.00", "USD");
      Future<PaymentOutcome> first = pool.submit(() -> paymentService.pay("debit-600-aaa", request, "payment-client"));
      Future<PaymentOutcome> second = pool.submit(() -> paymentService.pay("debit-600-bbb", request, "payment-client"));
      int statusA = first.get(30, TimeUnit.SECONDS).httpStatus();
      int statusB = second.get(30, TimeUnit.SECONDS).httpStatus();
      assertThat(java.util.List.of(statusA, statusB)).containsExactlyInAnyOrder(201, 422);
      assertThat(balance(ALICE)).isEqualTo(40000);
      assertThat(balance(ALICE) + balance(BOB)).isEqualTo(125000);
      assertThat(count("ledger_entry")).isEqualTo(2);
    }
    finally {
      pool.shutdownNow();
    }
  }

  @Test
  void missingAccountDoesNotConsumeTheIdempotencyKey() throws Exception {
    String key = "missing-acct-01";
    MvcResult missing = send(paymentToken, key, "1.00", UUID.randomUUID(), BOB);
    assertThat(missing.getResponse().getStatus()).isEqualTo(404);

    MvcResult posted = send(paymentToken, key, "1.00", ALICE, BOB);
    assertThat(posted.getResponse().getStatus()).isEqualTo(201);
    assertThat(balance(ALICE)).isEqualTo(99900);
  }

  @Test
  void scopeAndAccountGrantAreBothRequired() throws Exception {
    MvcResult anonymous = send(null, "no-token-00001", "1.00", ALICE, BOB);
    assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);

    MvcResult readOnly = send(observerToken, "observer-00001", "1.00", ALICE, BOB);
    assertThat(readOnly.getResponse().getStatus()).isEqualTo(403);

    MvcResult intruder = send(intruderToken, "intruder-0001", "1.00", ALICE, BOB);
    assertThat(intruder.getResponse().getStatus()).isEqualTo(403);
    assertThat(read(intruder, ApiError.class).error()).isEqualTo("DEBIT_NOT_ALLOWED");
    assertThat(balance(ALICE)).isEqualTo(100000);
  }

  @Test
  void normalUserCanOnlyReadAndDebitTheirOwnAccount() throws Exception {
    RequestPostProcessor alice = tokenWithRoles("alice", java.util.List.of("USER"), "payment.read", "payment.write");
    MvcResult own = mockMvc.perform(get("/api/accounts/" + ALICE).with(alice)).andReturn();
    assertThat(own.getResponse().getStatus()).isEqualTo(200);

    MvcResult other = mockMvc.perform(get("/api/accounts/" + BOB).with(alice)).andReturn();
    assertThat(other.getResponse().getStatus()).isEqualTo(403);

    assertThat(send(alice, "alice-to-bob-01", "1.00", ALICE, BOB).getResponse().getStatus()).isEqualTo(201);
    assertThat(send(alice, "alice-debit-bob", "1.00", BOB, ALICE).getResponse().getStatus()).isEqualTo(403);
  }

  @Test
  void adminCanManageAccountsButCannotMoveMoney() throws Exception {
    RequestPostProcessor admin = tokenWithRoles(
        "payment-admin", java.util.List.of("PAYMENT_ADMIN"), "payment.read", "payment.write");
    MvcResult users = mockMvc.perform(get("/api/admin/users").with(admin)).andReturn();
    assertThat(users.getResponse().getStatus()).isEqualTo(200);
    assertThat(users.getResponse().getContentAsString()).contains("alice", "bob");

    MvcResult frozen = mockMvc.perform(patch("/api/admin/accounts/" + ALICE + "/status")
        .with(admin)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"status\":\"FROZEN\"}"))
        .andReturn();
    assertThat(frozen.getResponse().getStatus()).isEqualTo(200);
    assertThat(read(frozen, AccountView.class).status()).isEqualTo("FROZEN");

    assertThat(send(admin, "admin-money-001", "1.00", ALICE, BOB).getResponse().getStatus()).isEqualTo(403);
  }

  @Test
  void rejectsMalformedMoneyAndMissingIdempotencyKey() throws Exception {
    MvcResult badAmount = send(paymentToken, "bad-amount-01", "10.555", ALICE, BOB);
    assertThat(badAmount.getResponse().getStatus()).isEqualTo(400);
    assertThat(read(badAmount, ApiError.class).error()).isEqualTo("INVALID_MONEY");

    MvcResult missingKey = mockMvc.perform(post("/api/payments")
        .with(paymentToken)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body("1.00", ALICE, BOB)))
        .andReturn();
    assertThat(missingKey.getResponse().getStatus()).isEqualTo(400);
  }

  @Test
  void distributedLockContentionFailsFastAndRecoversAfterRelease() throws Exception {
    runtimeProperties.setLockWaitTimeout(Duration.ofMillis(40));
    try (LockHandle held = distributedLock.acquire("account:" + ALICE)) {
      assertThat(held).isInstanceOf(LockHandle.Acquired.class);
      MvcResult contended = send(paymentToken, "lock-busy-0001", "5.00", ALICE, BOB);
      assertThat(contended.getResponse().getStatus()).isEqualTo(409);
      assertThat(read(contended, ApiError.class).error()).isEqualTo("ACCOUNT_BUSY");
      assertThat(balance(ALICE)).isEqualTo(100000);
    }

    MvcResult succeeded = send(paymentToken, "lock-busy-0001", "5.00", ALICE, BOB);
    assertThat(succeeded.getResponse().getStatus()).isEqualTo(201);
    assertThat(balance(ALICE)).isEqualTo(99500);
  }

  @Test
  void enforcesDynamicTransferLimitAndExposesClusterResilienceToAdmins() throws Exception {
    runtimeProperties.setMaxTransferMinor(500L);
    MvcResult overLimit = send(paymentToken, "limit-check-01", "6.00", ALICE, BOB);
    assertThat(overLimit.getResponse().getStatus()).isEqualTo(422);
    assertThat(overLimit.getResponse().getHeader(CorrelationFilter.INSTANCE_HEADER)).startsWith("payment-system@");
    assertThat(read(overLimit, ApiError.class).error()).isEqualTo("TRANSFER_LIMIT_EXCEEDED");

    runtimeProperties.setMaxTransferMinor(5_000_000L);
    MvcResult nowAllowed = send(paymentToken, "limit-check-01", "6.00", ALICE, BOB);
    assertThat(nowAllowed.getResponse().getStatus()).isEqualTo(201);

    RequestPostProcessor admin = tokenWithRoles(
        "payment-admin", java.util.List.of("PAYMENT_ADMIN"), "payment.read", "payment.write");
    MvcResult cluster = mockMvc.perform(get("/api/admin/cluster").with(admin))
        .andExpect(status().isOk())
        .andReturn();
    ClusterStatusView view = read(cluster, ClusterStatusView.class);
    assertThat(view.instanceId()).startsWith("payment-system@");
    assertThat(view.resilience().outboxCircuitState()).isEqualTo("CLOSED");
    assertThat(view.runtimeConfig().maxTransferMinor()).isEqualTo(5_000_000L);

    MvcResult prometheus = mockMvc.perform(get("/actuator/prometheus"))
        .andExpect(status().isOk())
        .andReturn();
    assertThat(prometheus.getResponse().getContentAsString(StandardCharsets.UTF_8))
        .contains("application=\"payment-system\"")
        .contains("payment_transfers_total")
        .contains("payment_lock_events_total")
        .contains("resilience4j_bulkhead_available_concurrent_calls");
  }

  private MvcResult send(RequestPostProcessor token, String key, String amount, UUID from, UUID to) throws Exception {
    var request = post("/api/payments")
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body(amount, from, to));
    if (token != null) {
      request.with(token);
    }
    return mockMvc.perform(request).andReturn();
  }

  private String body(String amount, UUID from, UUID to) {
    return """
        {"fromAccountId":"%s","toAccountId":"%s","amount":"%s","currency":"USD"}
        """.formatted(from, to, amount);
  }

  private RequestPostProcessor token(String subject, String... scopes) {
    return tokenWithRoles(subject, java.util.List.of(), scopes);
  }

  private RequestPostProcessor tokenWithRoles(String subject, java.util.List<String> roles, String... scopes) {
    return jwt().jwt(token -> token
        .subject(subject)
        .claim("preferred_username", subject)
        .claim("scope", String.join(" ", scopes))
        .claim("realm_access", java.util.Map.of("roles", roles)))
        .authorities(java.util.Arrays.stream(scopes)
            .<GrantedAuthority>map(scope -> new SimpleGrantedAuthority("SCOPE_" + scope))
            .toList());
  }

  private long balance(UUID accountId) throws Exception {
    MvcResult result = mockMvc.perform(get("/api/accounts/" + accountId)
        .with(paymentToken))
        .andExpect(status().isOk())
        .andReturn();
    return read(result, AccountView.class).availableMinor();
  }

  private int count(String table) {
    Number count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Number.class);
    return count == null ? 0 : count.intValue();
  }

  private <T> T read(MvcResult result, Class<T> type) throws Exception {
    return jsonMapper.readValue(result.getResponse().getContentAsString(StandardCharsets.UTF_8), type);
  }
}
