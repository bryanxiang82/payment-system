package com.example.notification;

import java.util.UUID;

public record NotificationDeliveryView(
    UUID eventId,
    UUID paymentId,
    String eventType,
    String paymentStatus,
    long amountMinor,
    String currency,
    UUID fromAccountId,
    UUID toAccountId,
    String idempotencyKey,
    String rejectionReason,
    String correlationId,
    String deliveredAt) {
}
