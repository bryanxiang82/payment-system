package com.example.payment.event;

import java.util.UUID;

public record PaymentEvent(
    UUID eventId,
    String type,
    UUID paymentId,
    String status,
    long amountMinor,
    String currency,
    UUID fromAccountId,
    UUID toAccountId,
    String idempotencyKey,
    String rejectionReason,
    String correlationId) {
}
