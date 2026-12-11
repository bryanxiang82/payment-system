package com.example.payment.api;

import java.util.List;

import com.example.payment.resilience.PaymentResilienceGuard.ResilienceSnapshot;

public record ClusterStatusView(
    String instanceId,
    List<ServiceEndpointView> paymentInstances,
    List<ServiceEndpointView> notificationInstances,
    List<ServiceEndpointView> gatewayInstances,
    RuntimeConfigView runtimeConfig,
    ResilienceSnapshot resilience) {

  public record ServiceEndpointView(
      String serviceId,
      String instanceId,
      String host,
      int port) {
  }

  public record RuntimeConfigView(
      long maxTransferMinor,
      long lockWaitTimeoutMs,
      long lockLeaseTtlMs) {
  }
}
