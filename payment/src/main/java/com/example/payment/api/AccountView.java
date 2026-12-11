package com.example.payment.api;

import java.util.UUID;

public record AccountView(
    UUID id,
    String ownerSubject,
    String currency,
    String available,
    long availableMinor,
    String status) {
}
