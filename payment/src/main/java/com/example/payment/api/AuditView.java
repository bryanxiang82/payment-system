package com.example.payment.api;

import java.util.UUID;

public record AuditView(
    UUID id,
    String occurredAt,
    String actorSubject,
    String action,
    String resourceType,
    String resourceId,
    String outcome,
    String correlationId,
    String detail) {
}
