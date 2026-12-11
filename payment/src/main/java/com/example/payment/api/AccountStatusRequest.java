package com.example.payment.api;

import jakarta.validation.constraints.Pattern;

public record AccountStatusRequest(
    @Pattern(regexp = "ACTIVE|FROZEN", message = "must be ACTIVE or FROZEN") String status) {
}
