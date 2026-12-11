package com.example.gateway;

import java.util.Map;

import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;

@RestController
public class FallbackController {

  @RequestMapping(path = "/fallback/payment-api", produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<Map<String, String>> paymentApiFallback(ServerWebExchange exchange) {
    Throwable cause = exchange.getAttribute(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR);
    String detail = cause == null
        ? "Payment service is temporarily unavailable; retry safely with the same Idempotency-Key"
        : "Payment service circuit breaker triggered (" + cause.getClass().getSimpleName()
            + "); retry safely with the same Idempotency-Key";
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of(
            "error", "PAYMENT_UPSTREAM_UNAVAILABLE",
            "message", detail));
  }

  @RequestMapping(path = "/fallback/notification-api", produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<Map<String, String>> notificationApiFallback() {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of(
            "error", "NOTIFICATION_UPSTREAM_UNAVAILABLE",
            "message", "Notification service is temporarily unavailable; payment ledger writes are unaffected"));
  }
}
