package com.example.payment.ledger;

import java.util.UUID;

public record AccountRow(
    UUID id,
    String ownerSubject,
    String currency,
    long availableMinor,
    long version,
    String status) {
}
