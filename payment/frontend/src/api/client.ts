import { ApiResponseMeta } from "../types/payment";

export class ApiClientError extends Error {
  readonly status: number;
  readonly errorCode: string;
  readonly paymentInstance: string | null;

  constructor(status: number, errorCode: string, message: string, paymentInstance: string | null) {
    super(message);
    this.status = status;
    this.errorCode = errorCode;
    this.paymentInstance = paymentInstance;
  }
}

type InstanceListener = (instanceId: string) => void;
let instanceListener: InstanceListener | null = null;

export function onPaymentInstanceHeader(listener: InstanceListener) {
  instanceListener = listener;
}

export async function apiFetch<T>(url: string, options: RequestInit = {}): Promise<ApiResponseMeta<T>> {
  const response = await fetch(url, {
    credentials: "same-origin",
    ...options,
  });

  const paymentInstance = response.headers.get("X-Payment-Instance");
  if (paymentInstance && instanceListener) {
    instanceListener(paymentInstance);
  }
  const idempotencyReplayed = response.headers.get("Idempotency-Replayed") === "true";
  const correlationId = response.headers.get("X-Correlation-Id");

  if (response.status === 401) {
    window.location.href = "/oauth2/authorization/payment-browser";
    throw new ApiClientError(401, "UNAUTHORIZED", "Redirecting to Keycloak login…", paymentInstance);
  }

  const text = await response.text();
  const body = text ? JSON.parse(text) : {};

  if (!response.ok) {
    const code = body.error || body.rejectionReason || `HTTP_${response.status}`;
    const msg = body.message || body.rejectionReason || body.error || `Request failed (${response.status})`;
    throw new ApiClientError(response.status, code, msg, paymentInstance);
  }

  return {
    data: body as T,
    status: response.status,
    paymentInstance,
    idempotencyReplayed,
    correlationId,
  };
}
