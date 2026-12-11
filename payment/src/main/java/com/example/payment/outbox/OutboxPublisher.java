package com.example.payment.outbox;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.example.payment.outbox.OutboxStore.OutboxRow;
import com.example.payment.resilience.PaymentResilienceGuard;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "payment.outbox", name = "enabled", havingValue = "true")
public class OutboxPublisher {

  static final String TOPIC = "payment.events";

  private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

  private final OutboxStore store;

  private final KafkaTemplate<String, String> kafkaTemplate;

  private final PaymentResilienceGuard resilienceGuard;

  private final Duration claimStale;

  public OutboxPublisher(
      OutboxStore store,
      KafkaTemplate<String, String> kafkaTemplate,
      PaymentResilienceGuard resilienceGuard,
      @Value("${payment.outbox.claim-stale:30s}") Duration claimStale) {
    this.store = store;
    this.kafkaTemplate = kafkaTemplate;
    this.resilienceGuard = resilienceGuard;
    this.claimStale = claimStale;
  }

  @Scheduled(fixedDelayString = "${payment.outbox.poll-ms:1000}")
  public void publish() {
    if (resilienceGuard.isOutboxCircuitOpen()) {
      log.debug("Skipping outbox poll while kafkaOutbox circuit breaker is OPEN");
      return;
    }
    List<OutboxRow> claimed = store.claim(20, Instant.now().minus(claimStale));
    for (OutboxRow row : claimed) {
      try {
        resilienceGuard.executeOutboxSend(() -> {
          kafkaTemplate.send(TOPIC, row.partitionKey(), row.payload()).get(5, TimeUnit.SECONDS);
          return null;
        });
        store.markPublished(row.id());
        log.info("Published {} to {}", row.id(), TOPIC);
      }
      catch (Exception ex) {
        log.warn("Outbox publish failed for {}: {}", row.id(), ex.toString());
        store.releaseClaim(row.id());
        if (ex instanceof InterruptedException) {
          Thread.currentThread().interrupt();
          return;
        }
        if (resilienceGuard.isOutboxCircuitOpen()) {
          for (int i = claimed.indexOf(row) + 1; i < claimed.size(); i++) {
            store.releaseClaim(claimed.get(i).id());
          }
          return;
        }
      }
    }
  }
}
