package com.example.payment.ledger;

import java.util.UUID;

public record TransferCommand(
    String idempotencyKey,
    String requestHash,
    UUID fromAccountId,
    UUID toAccountId,
    long amountMinor,
    String currency,
    String actorSubject,
    String correlationId) {
}
