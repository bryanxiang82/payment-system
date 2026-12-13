export interface CurrentUser {
  username: string;
  paymentAdmin: boolean;
}

export interface AccountView {
  id: string;
  ownerSubject: string;
  currency: string;
  available: string;
  availableMinor: number;
  status: "ACTIVE" | "FROZEN" | string;
}

export interface PaymentView {
  paymentId: string;
  status: "POSTED" | "REJECTED" | string;
  idempotencyKey: string;
  amount: string;
  amountMinor: number;
  currency: string;
  fromAccountId: string;
  toAccountId: string;
  rejectionReason: string | null;
  actorSubject: string;
  correlationId: string;
  createdAt: string;
}

export interface ManagedUserView {
  username: string;
  accountCount: number;
  totalAvailable: string;
  totalAvailableMinor: number;
}

export interface NotificationView {
  eventId: string;
  paymentId: string;
  eventType: string;
  paymentStatus: string;
  amountMinor: number;
  currency: string;
  fromAccountId: string;
  toAccountId: string;
  channel: string;
  deliveredAt: string;
}

export interface ServiceEndpointView {
  serviceId: string;
  instanceId: string;
  host: string;
  port: number;
}

export interface RuntimeConfigView {
  maxTransferMinor: number;
  lockWaitTimeoutMs: number;
  lockLeaseTtlMs: number;
}

export interface ResilienceSnapshot {
  outboxCircuitState: string;
  outboxFailureRate: number;
  outboxBufferedCalls: number;
  bulkheadAvailableConcurrentCalls: number;
  bulkheadMaxConcurrentCalls: number;
  rateLimiterAvailablePermissions: number;
  rateLimiterWaitingThreads: number;
}

export interface ClusterStatusView {
  instanceId: string;
  paymentInstances: ServiceEndpointView[];
  notificationInstances: ServiceEndpointView[];
  gatewayInstances: ServiceEndpointView[];
  runtimeConfig: RuntimeConfigView;
  resilience: ResilienceSnapshot;
}

export interface AuditView {
  id: string;
  occurredAt: string;
  actorSubject: string;
  action: string;
  resourceType: string;
  resourceId: string;
  outcome: string;
  correlationId: string;
  detail: string;
}

export interface ApiResponseMeta<T> {
  data: T;
  status: number;
  paymentInstance: string | null;
  idempotencyReplayed: boolean;
  correlationId: string | null;
}
