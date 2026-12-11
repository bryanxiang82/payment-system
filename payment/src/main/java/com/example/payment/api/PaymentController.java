package com.example.payment.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.example.payment.PaymentException;
import com.example.payment.PaymentService;
import com.example.payment.api.ClusterStatusView.RuntimeConfigView;
import com.example.payment.api.ClusterStatusView.ServiceEndpointView;
import com.example.payment.config.InstanceIdentity;
import com.example.payment.config.PaymentRuntimeProperties;
import com.example.payment.ledger.LedgerService;
import com.example.payment.ledger.LedgerService.PaymentOutcome;
import com.example.payment.lock.DistributedLock;
import com.example.payment.lock.DistributedLock.LockHandle;
import com.example.payment.resilience.PaymentResilienceGuard;

import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

@RestController
public class PaymentController {

  private final PaymentService payments;

  private final LedgerService ledger;

  private final DistributedLock distributedLock;

  private final InstanceIdentity instanceIdentity;

  private final PaymentRuntimeProperties runtimeProperties;

  private final PaymentResilienceGuard resilienceGuard;

  private final ObjectProvider<DiscoveryClient> discoveryClients;

  public PaymentController(
      PaymentService payments,
      LedgerService ledger,
      DistributedLock distributedLock,
      InstanceIdentity instanceIdentity,
      PaymentRuntimeProperties runtimeProperties,
      PaymentResilienceGuard resilienceGuard,
      ObjectProvider<DiscoveryClient> discoveryClients) {
    this.payments = payments;
    this.ledger = ledger;
    this.distributedLock = distributedLock;
    this.instanceIdentity = instanceIdentity;
    this.runtimeProperties = runtimeProperties;
    this.resilienceGuard = resilienceGuard;
    this.discoveryClients = discoveryClients;
  }

  @PostMapping("/api/payments")
  public ResponseEntity<PaymentView> create(
      @RequestHeader("Idempotency-Key") String idempotencyKey,
      @Valid @RequestBody CreatePaymentRequest request,
      @AuthenticationPrincipal Jwt jwt) {
    if (isPaymentAdmin(jwt)) {
      throw new PaymentException.ResourceAccessDenied();
    }
    String actor = actorSubject(jwt);
    if (hasRealmRole(jwt, "USER") && !ledger.ownsAccount(request.fromAccountId(), actor)) {
      throw new PaymentException.ResourceAccessDenied();
    }
    PaymentOutcome outcome = payments.pay(idempotencyKey, request, actor);
    return ResponseEntity.status(outcome.httpStatus())
        .header("Idempotency-Replayed", Boolean.toString(outcome.replayed()))
        .body(outcome.body());
  }

  @GetMapping("/api/payments/{id}")
  public PaymentView payment(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
    PaymentView payment = ledger.findPayment(id).orElseThrow(() -> new PaymentException.PaymentNotFound(id));
    if (!isPaymentAdmin(jwt) && !ledger.canViewPayment(id, actorSubject(jwt))) {
      throw new PaymentException.ResourceAccessDenied();
    }
    return payment;
  }

  @GetMapping("/api/accounts/{id}")
  public AccountView account(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
    AccountView account = ledger.findAccount(id).orElseThrow(() -> new PaymentException.AccountNotFound(id));
    if (!isPaymentAdmin(jwt)
        && !account.ownerSubject().equals(actorSubject(jwt))
        && !ledger.hasDebitGrant(id, actorSubject(jwt))) {
      throw new PaymentException.ResourceAccessDenied();
    }
    return account;
  }

  @GetMapping("/api/audit")
  public List<AuditView> audit(@RequestParam UUID resourceId, @AuthenticationPrincipal Jwt jwt) {
    String actor = actorSubject(jwt);
    boolean isPaymentActor = ledger.findPayment(resourceId)
        .map(payment -> payment.actorSubject().equals(actor))
        .orElse(false);
    if (!isPaymentAdmin(jwt)
        && !isPaymentActor
        && !ledger.canViewPayment(resourceId, actor)
        && !ledger.ownsAccount(resourceId, actor)) {
      throw new PaymentException.ResourceAccessDenied();
    }
    return ledger.findAudit(resourceId);
  }

  @GetMapping("/api/me")
  public CurrentUserView me(@AuthenticationPrincipal Jwt jwt) {
    return new CurrentUserView(actorSubject(jwt), isPaymentAdmin(jwt));
  }

  @GetMapping("/api/me/accounts")
  public List<AccountView> myAccounts(@AuthenticationPrincipal Jwt jwt) {
    return ledger.findAccountsByOwner(actorSubject(jwt));
  }

  @GetMapping("/api/me/payments")
  public List<PaymentView> myPayments(@AuthenticationPrincipal Jwt jwt) {
    return ledger.findPaymentsByOwner(actorSubject(jwt));
  }

  @GetMapping("/api/admin/users")
  public List<ManagedUserView> users(@AuthenticationPrincipal Jwt jwt) {
    requirePaymentAdmin(jwt);
    return ledger.listManagedUsers();
  }

  @GetMapping("/api/admin/accounts")
  public List<AccountView> accounts(@AuthenticationPrincipal Jwt jwt) {
    requirePaymentAdmin(jwt);
    return ledger.listAccounts();
  }

  @GetMapping("/api/admin/payments")
  public List<PaymentView> payments(@AuthenticationPrincipal Jwt jwt) {
    requirePaymentAdmin(jwt);
    return ledger.listPayments();
  }

  @GetMapping("/api/admin/cluster")
  public ClusterStatusView cluster(@AuthenticationPrincipal Jwt jwt) {
    requirePaymentAdmin(jwt);
    DiscoveryClient client = discoveryClients.getIfAvailable();
    return new ClusterStatusView(
        instanceIdentity.instanceId(),
        discover(client, "payment-system"),
        discover(client, "payment-notification"),
        discover(client, "payment-gateway"),
        new RuntimeConfigView(
            runtimeProperties.getMaxTransferMinor(),
            runtimeProperties.getLockWaitTimeout().toMillis(),
            runtimeProperties.getLockLeaseTtl().toMillis()),
        resilienceGuard.snapshot());
  }

  @PatchMapping("/api/admin/accounts/{id}/status")
  public AccountView updateStatus(
      @PathVariable UUID id,
      @Valid @RequestBody AccountStatusRequest request,
      @AuthenticationPrincipal Jwt jwt) {
    requirePaymentAdmin(jwt);
    try (LockHandle accountLock = distributedLock.acquire("account:" + id)) {
      if (accountLock instanceof LockHandle.Contended contended) {
        throw new PaymentException.AccountBusy(contended.resource());
      }
      return ledger.updateAccountStatus(id, request.status(), actorSubject(jwt), correlationId());
    }
  }

  private static List<ServiceEndpointView> discover(DiscoveryClient client, String serviceId) {
    if (client == null) {
      return List.of();
    }
    try {
      return client.getInstances(serviceId).stream()
          .map(PaymentController::toEndpointView)
          .toList();
    }
    catch (RuntimeException ex) {
      return List.of();
    }
  }

  private static ServiceEndpointView toEndpointView(ServiceInstance instance) {
    return new ServiceEndpointView(
        instance.getServiceId(),
        instance.getInstanceId(),
        instance.getHost(),
        instance.getPort());
  }

  private static String actorSubject(Jwt jwt) {
    String username = jwt.getClaimAsString("preferred_username");
    if (username != null && !username.isBlank()) {
      return username;
    }
    String clientId = jwt.getClaimAsString("azp");
    return clientId == null || clientId.isBlank() ? jwt.getSubject() : clientId;
  }

  private static boolean isPaymentAdmin(Jwt jwt) {
    return hasRealmRole(jwt, "PAYMENT_ADMIN");
  }

  private static boolean hasRealmRole(Jwt jwt, String expectedRole) {
    Object realmAccess = jwt.getClaim("realm_access");
    if (!(realmAccess instanceof Map<?, ?> access)) {
      return false;
    }
    Object roles = access.get("roles");
    return roles instanceof Iterable<?> values
        && java.util.stream.StreamSupport.stream(values.spliterator(), false)
            .anyMatch(expectedRole::equals);
  }

  private static void requirePaymentAdmin(Jwt jwt) {
    if (!isPaymentAdmin(jwt)) {
      throw new PaymentException.ResourceAccessDenied();
    }
  }

  private static String correlationId() {
    String correlationId = MDC.get("correlationId");
    return correlationId == null ? UUID.randomUUID().toString() : correlationId;
  }
}
