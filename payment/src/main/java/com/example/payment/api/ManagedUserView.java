package com.example.payment.api;

public record ManagedUserView(
    String username,
    int accountCount,
    String totalAvailable,
    long totalAvailableMinor) {
}
