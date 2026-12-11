package com.example.payment.ledger;

import java.time.Instant;
import java.util.UUID;

public record PaymentRow(
    UUID id,
    String idempotencyKey,
    String requestHash,
    UUID fromAccountId,
    UUID toAccountId,
    long amountMinor,
    String currency,
    String status,
    String rejectionReason,
    String actorSubject,
    String correlationId,
    Instant createdAt) {
}
