package com.example.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class GatewaySecurityTest {

  private static HttpServer upstreamOne;

  private static HttpServer upstreamTwo;

  private static final AtomicBoolean failUpstreams = new AtomicBoolean(false);

  @LocalServerPort
  private int port;

  private WebTestClient client;

  @DynamicPropertySource
  static void registerLoadBalancedInstances(DynamicPropertyRegistry registry) {
    ensureUpstreamsStarted();
    registry.add("spring.cloud.discovery.client.simple.instances.payment-system[0].uri",
        () -> "http://127.0.0.1:" + upstreamOne.getAddress().getPort());
    registry.add("spring.cloud.discovery.client.simple.instances.payment-system[0].instance-id",
        () -> "payment-1");
    registry.add("spring.cloud.discovery.client.simple.instances.payment-system[1].uri",
        () -> "http://127.0.0.1:" + upstreamTwo.getAddress().getPort());
    registry.add("spring.cloud.discovery.client.simple.instances.payment-system[1].instance-id",
        () -> "payment-2");
    registry.add("spring.cloud.discovery.client.simple.instances.payment-notification[0].uri",
        () -> "http://127.0.0.1:" + upstreamOne.getAddress().getPort());
    registry.add("spring.cloud.discovery.client.simple.instances.payment-notification[0].instance-id",
        () -> "notification-1");
    registry.add("spring.cloud.loadbalancer.health-check.initial-delay", () -> "60s");
  }

  @AfterAll
  static void stopUpstreams() {
    if (upstreamOne != null) {
      upstreamOne.stop(0);
    }
    if (upstreamTwo != null) {
      upstreamTwo.stop(0);
    }
  }

  @BeforeEach
  void createClient() {
    failUpstreams.set(false);
    client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
  }

  @Test
  void rootStartsTheBrowserLoginFlow() {
    client.get().uri("/")
        .exchange()
        .expectStatus().is3xxRedirection()
        .expectHeader().valueEquals(HttpHeaders.LOCATION, "/oauth2/authorization/payment-browser");
  }

  @Test
  void gatewayRejectsAnAnonymousApiRequest() {
    client.get().uri("/api/accounts/11111111-1111-1111-1111-111111111111")
        .exchange()
        .expectStatus().isUnauthorized();
  }

  @Test
  void gatewayPreservesACallerCorrelationId() {
    client.get().uri("/actuator/health")
        .header("X-Correlation-Id", "gateway-test-01")
        .exchange()
        .expectStatus().isOk()
        .expectHeader().valueEquals("X-Correlation-Id", "gateway-test-01");

    String metrics = client.get().uri("/actuator/prometheus")
        .exchange()
        .expectStatus().isOk()
        .expectBody(String.class)
        .returnResult()
        .getResponseBody();
    assertThat(metrics).contains("application=\"payment-gateway\"");
  }

  @Test
  void loadBalancesAcrossPaymentReplicasAndFallsBackOnUpstreamFailure() {
    Set<String> seenInstances = new HashSet<>();
    for (int i = 0; i < 4; i++) {
      EntityExchangeResult<String> result = client.get().uri("/api/me")
          .header(HttpHeaders.AUTHORIZATION, "Bearer test-jwt-token")
          .exchange()
          .expectStatus().isOk()
          .expectBody(String.class)
          .returnResult();
      seenInstances.add(result.getResponseHeaders().getFirst("X-Payment-Instance"));
    }
    assertThat(seenInstances).containsExactlyInAnyOrder("payment-1", "payment-2");

    failUpstreams.set(true);
    client.post().uri("/api/payments")
        .header(HttpHeaders.AUTHORIZATION, "Bearer test-jwt-token")
        .header("Idempotency-Key", "cb-fallback-01")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"fromAccountId\":\"11111111-1111-1111-1111-111111111111\",\"toAccountId\":\"22222222-2222-2222-2222-222222222222\",\"amount\":\"1.00\",\"currency\":\"USD\"}")
        .exchange()
        .expectStatus().isEqualTo(503)
        .expectBody()
        .jsonPath("$.error").isEqualTo("PAYMENT_UPSTREAM_UNAVAILABLE");

    client.get().uri("/api/notifications?paymentId=11111111-1111-1111-1111-111111111111")
        .header(HttpHeaders.AUTHORIZATION, "Bearer test-jwt-token")
        .exchange()
        .expectStatus().isEqualTo(503)
        .expectBody()
        .jsonPath("$.error").isEqualTo("NOTIFICATION_UPSTREAM_UNAVAILABLE");
  }

  private static synchronized void ensureUpstreamsStarted() {
    if (upstreamOne == null) {
      upstreamOne = startStubUpstream("payment-1");
      upstreamTwo = startStubUpstream("payment-2");
    }
  }

  private static HttpServer startStubUpstream(String instanceName) {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/api/", exchange -> {
        byte[] payload;
        int status;
        if (failUpstreams.get()) {
          status = 503;
          payload = "{\"error\":\"DOWN\",\"message\":\"upstream down\"}".getBytes(StandardCharsets.UTF_8);
        }
        else {
          status = 200;
          payload = ("{\"username\":\"alice\",\"paymentAdmin\":false,\"instance\":\"" + instanceName + "\"}")
              .getBytes(StandardCharsets.UTF_8);
        }
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.getResponseHeaders().add("X-Payment-Instance", instanceName);
        exchange.sendResponseHeaders(status, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
          out.write(payload);
        }
      });
      server.start();
      return server;
    }
    catch (IOException ex) {
      throw new IllegalStateException("Failed to start stub upstream", ex);
    }
  }

  @TestConfiguration
  static class TestJwtDecoderConfig {

    @Bean
    @Primary
    ReactiveJwtDecoder testReactiveJwtDecoder() {
      return token -> Mono.just(new Jwt(
          token,
          Instant.now(),
          Instant.now().plusSeconds(300),
          Map.of("alg", "none"),
          Map.of("sub", "alice", "preferred_username", "alice", "scope", "payment.read payment.write")));
    }
  }
}
