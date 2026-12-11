package com.example.notification;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(prefix = "notification.consumer", name = "enabled", havingValue = "true")
public class PaymentNotificationListener {

  private final JsonMapper jsonMapper;

  private final NotificationService notifications;

  public PaymentNotificationListener(JsonMapper jsonMapper, NotificationService notifications) {
    this.jsonMapper = jsonMapper;
    this.notifications = notifications;
  }

  @KafkaListener(topics = "payment.events", groupId = "payment-notification")
  public void onEvent(String payload) {
    PaymentEvent event = jsonMapper.readValue(payload, PaymentEvent.class);
    notifications.handle(event);
  }
}
