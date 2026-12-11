package com.example.notification;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

  private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

  private final JdbcTemplate jdbc;

  private final MeterRegistry meterRegistry;

  public NotificationService(JdbcTemplate jdbc, ObjectProvider<MeterRegistry> meterRegistries) {
    this.jdbc = jdbc;
    this.meterRegistry = meterRegistries.getIfAvailable();
  }

  @Transactional
  public boolean handle(PaymentEvent event) {
    Instant now = Instant.now();
    try {
      jdbc.update("""
          INSERT INTO notification_delivery (
            event_id, payment_id, event_type, payment_status, amount_minor,
            currency, from_account_id, to_account_id, idempotency_key,
            rejection_reason, correlation_id, delivered_at
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          """,
          event.eventId().toString(),
          event.paymentId().toString(),
          event.type(),
          event.status(),
          event.amountMinor(),
          event.currency(),
          event.fromAccountId().toString(),
          event.toAccountId().toString(),
          event.idempotencyKey(),
          event.rejectionReason(),
          event.correlationId() == null ? "" : event.correlationId(),
          Timestamp.from(now));
    }
    catch (DuplicateKeyException ex) {
      recordMetric("deduplicated", event.type());
      log.debug("Ignoring duplicate notification event {}", event.eventId());
      return false;
    }

    recordMetric("delivered", event.type());
    if (event.correlationId() != null && !event.correlationId().isBlank()) {
      MDC.put("correlationId", event.correlationId());
    }
    try {
      log.info("Notification dispatched type={} paymentId={} status={} amountMinor={} idempotencyKey={}",
          event.type(), event.paymentId(), event.status(), event.amountMinor(), event.idempotencyKey());
    }
    finally {
      MDC.remove("correlationId");
    }
    return true;
  }

  public List<NotificationDeliveryView> findByPaymentId(UUID paymentId) {
    return jdbc.query("""
        SELECT event_id, payment_id, event_type, payment_status, amount_minor,
               currency, from_account_id, to_account_id, idempotency_key,
               rejection_reason, correlation_id, delivered_at
        FROM notification_delivery
        WHERE payment_id = ?
        ORDER BY delivered_at DESC
        """, this::mapRow, paymentId.toString());
  }

  public List<NotificationDeliveryView> listRecent(int limit) {
    int bounded = Math.max(1, Math.min(100, limit));
    return jdbc.query("""
        SELECT event_id, payment_id, event_type, payment_status, amount_minor,
               currency, from_account_id, to_account_id, idempotency_key,
               rejection_reason, correlation_id, delivered_at
        FROM notification_delivery
        ORDER BY delivered_at DESC
        LIMIT ?
        """, this::mapRow, bounded);
  }

  private void recordMetric(String outcome, String eventType) {
    if (meterRegistry != null) {
      meterRegistry.counter("payment_notifications",
          "outcome", outcome,
          "event_type", eventType == null ? "unknown" : eventType)
          .increment();
    }
  }

  private NotificationDeliveryView mapRow(ResultSet rs, int rowNum) throws SQLException {
    Timestamp deliveredAt = rs.getTimestamp("delivered_at");
    return new NotificationDeliveryView(
        UUID.fromString(rs.getString("event_id").trim()),
        UUID.fromString(rs.getString("payment_id").trim()),
        rs.getString("event_type"),
        rs.getString("payment_status"),
        rs.getLong("amount_minor"),
        rs.getString("currency").trim(),
        UUID.fromString(rs.getString("from_account_id").trim()),
        UUID.fromString(rs.getString("to_account_id").trim()),
        rs.getString("idempotency_key"),
        rs.getString("rejection_reason"),
        rs.getString("correlation_id"),
        deliveredAt == null ? "" : deliveredAt.toInstant().toString());
  }
}
