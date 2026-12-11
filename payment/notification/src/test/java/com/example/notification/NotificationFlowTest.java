package com.example.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
class NotificationFlowTest {

  @Autowired
  private NotificationService notificationService;

  @Autowired
  private JdbcTemplate jdbc;

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private JsonMapper jsonMapper;

  @BeforeEach
  void reset() {
    jdbc.update("DELETE FROM notification_delivery");
  }

  @Test
  void deduplicatesRedeliveredKafkaEventsAndServesAuthorizedQueries() throws Exception {
    UUID eventId = UUID.randomUUID();
    UUID paymentId = UUID.randomUUID();
    PaymentEvent event = new PaymentEvent(
        eventId,
        "payment.posted",
        paymentId,
        "POSTED",
        1050L,
        "USD",
        UUID.fromString("11111111-1111-1111-1111-111111111111"),
        UUID.fromString("22222222-2222-2222-2222-222222222222"),
        "idem-notify-001",
        null,
        "corr-notify-001");

    assertThat(notificationService.handle(event)).isTrue();
    assertThat(notificationService.handle(event)).isFalse();

    MvcResult byPayment = mockMvc.perform(get("/api/notifications")
        .param("paymentId", paymentId.toString())
        .with(tokenWithRoles("alice", List.of("USER"), "payment.read")))
        .andExpect(status().isOk())
        .andReturn();
    assertThat(byPayment.getResponse().getHeader(CorrelationFilter.INSTANCE_HEADER))
        .startsWith("payment-notification@");
    NotificationDeliveryView[] deliveries = jsonMapper.readValue(
        byPayment.getResponse().getContentAsString(StandardCharsets.UTF_8),
        NotificationDeliveryView[].class);
    assertThat(deliveries).hasSize(1);
    assertThat(deliveries[0].eventId()).isEqualTo(eventId);
    assertThat(deliveries[0].amountMinor()).isEqualTo(1050L);

    mockMvc.perform(get("/api/admin/notifications")
        .with(tokenWithRoles("alice", List.of("USER"), "payment.read")))
        .andExpect(status().isForbidden());

    MvcResult adminList = mockMvc.perform(get("/api/admin/notifications")
        .with(tokenWithRoles("payment-admin", List.of("PAYMENT_ADMIN"), "payment.read")))
        .andExpect(status().isOk())
        .andReturn();
    NotificationDeliveryView[] allRecent = jsonMapper.readValue(
        adminList.getResponse().getContentAsString(StandardCharsets.UTF_8),
        NotificationDeliveryView[].class);
    assertThat(allRecent).hasSize(1);

    MvcResult prometheus = mockMvc.perform(get("/actuator/prometheus"))
        .andExpect(status().isOk())
        .andReturn();
    assertThat(prometheus.getResponse().getContentAsString(StandardCharsets.UTF_8))
        .contains("application=\"payment-notification\"")
        .contains("payment_notifications_total");
  }

  private static RequestPostProcessor tokenWithRoles(String subject, List<String> roles, String... scopes) {
    return jwt().jwt(token -> token
        .subject(subject)
        .claim("preferred_username", subject)
        .claim("scope", String.join(" ", scopes))
        .claim("realm_access", Map.of("roles", roles)))
        .authorities(java.util.Arrays.stream(scopes)
            .<GrantedAuthority>map(scope -> new SimpleGrantedAuthority("SCOPE_" + scope))
            .toList());
  }
}
