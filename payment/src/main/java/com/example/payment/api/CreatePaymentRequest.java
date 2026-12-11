package com.example.payment.api;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CreatePaymentRequest(
    @NotNull UUID fromAccountId,
    @NotNull UUID toAccountId,
    @NotBlank String amount,
    @NotBlank String currency) {
}
