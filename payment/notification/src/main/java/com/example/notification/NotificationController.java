package com.example.notification;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class NotificationController {

  private final NotificationService notifications;

  public NotificationController(NotificationService notifications) {
    this.notifications = notifications;
  }

  @GetMapping("/api/notifications")
  public List<NotificationDeliveryView> byPayment(@RequestParam UUID paymentId) {
    return notifications.findByPaymentId(paymentId);
  }

  @GetMapping("/api/admin/notifications")
  public ResponseEntity<?> recent(
      @RequestParam(defaultValue = "20") int limit,
      @AuthenticationPrincipal Jwt jwt) {
    if (!isPaymentAdmin(jwt)) {
      return ResponseEntity.status(HttpStatus.FORBIDDEN)
          .body(Map.of("error", "RESOURCE_ACCESS_DENIED", "message", "PAYMENT_ADMIN role required"));
    }
    return ResponseEntity.ok(notifications.listRecent(limit));
  }

  private static boolean isPaymentAdmin(Jwt jwt) {
    Object realmAccess = jwt.getClaim("realm_access");
    if (!(realmAccess instanceof Map<?, ?> access)) {
      return false;
    }
    Object roles = access.get("roles");
    return roles instanceof Iterable<?> values
        && StreamSupport.stream(values.spliterator(), false).anyMatch("PAYMENT_ADMIN"::equals);
  }
}
