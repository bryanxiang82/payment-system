package com.example.payment.api;

import java.util.UUID;

public record PaymentView(
    UUID paymentId,
    String status,
    String idempotencyKey,
    String amount,
    long amountMinor,
    String currency,
    UUID fromAccountId,
    UUID toAccountId,
    String rejectionReason,
    String actorSubject,
    String correlationId,
    String createdAt) {
}
