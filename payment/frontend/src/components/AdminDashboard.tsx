import React, { useState } from "react";
import {
  AccountView,
  AuditView,
  ClusterStatusView,
  ManagedUserView,
  NotificationView,
  PaymentView,
} from "../types/payment";
import { apiFetch } from "../api/client";

interface AdminDashboardProps {
  users: ManagedUserView[];
  accounts: AccountView[];
  payments: PaymentView[];
  notifications: NotificationView[];
  cluster: ClusterStatusView | null;
  onDataChanged: () => Promise<void>;
}

export const AdminDashboard: React.FC<AdminDashboardProps> = ({
  users,
  accounts,
  payments,
  notifications,
  cluster,
  onDataChanged,
}) => {
  const [auditResourceId, setAuditResourceId] = useState<string>("");
  const [auditResult, setAuditResult] = useState<AuditView[] | null>(null);
  const [busyAccountId, setBusyAccountId] = useState<string | null>(null);

  const toggleAccountStatus = async (account: AccountView) => {
    const nextStatus = account.status === "ACTIVE" ? "FROZEN" : "ACTIVE";
    setBusyAccountId(account.id);
    try {
      await apiFetch<AccountView>(`/api/admin/accounts/${account.id}/status`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ status: nextStatus }),
      });
      await onDataChanged();
    } finally {
      setBusyAccountId(null);
    }
  };

  const handleAuditSearch = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!auditResourceId.trim()) return;
    const res = await apiFetch<AuditView[]>(`/api/audit?resourceId=${encodeURIComponent(auditResourceId.trim())}`);
    setAuditResult(res.data);
  };

  return (
    <div className="dashboard-stack">
      {cluster && (
        <section className="panel admin-panel">
          <div className="panel-header">
            <h2>Distributed Cluster, Nacos Discovery &amp; Resilience4j Telemetry</h2>
            <span className="instance-badge">Responding Pod: {cluster.instanceId}</span>
          </div>

          <div className="metrics-grid">
            <div className="metric-card">
              <span className="muted">Payment Replicas (Nacos)</span>
              <div className="metric-value">{cluster.paymentInstances.length}</div>
              <small>
                {cluster.paymentInstances.map((i) => `${i.host}:${i.port}`).join(", ") || "Local / Standalone"}
              </small>
            </div>
            <div className="metric-card">
              <span className="muted">Bulkhead Available Calls</span>
              <div className="metric-value">
                {cluster.resilience.bulkheadAvailableConcurrentCalls} / {cluster.resilience.bulkheadMaxConcurrentCalls}
              </div>
              <small>Resilience4j paymentWrite Bulkhead</small>
            </div>
            <div className="metric-card">
              <span className="muted">RateLimiter Permissions</span>
              <div className="metric-value">{cluster.resilience.rateLimiterAvailablePermissions}</div>
              <small>Waiting threads: {cluster.resilience.rateLimiterWaitingThreads}</small>
            </div>
            <div className="metric-card">
              <span className="muted">Kafka Outbox CircuitBreaker</span>
              <div className="metric-value">{cluster.resilience.outboxCircuitState}</div>
              <small>Max Transfer: {(cluster.runtimeConfig.maxTransferMinor / 100).toLocaleString()} USD</small>
            </div>
          </div>
        </section>
      )}

      <div className="two-col-grid">
        <section className="panel">
          <h2>Managed Payment Users</h2>
          <table>
            <thead>
              <tr>
                <th>Username</th>
                <th>Accounts</th>
                <th>Total Available</th>
              </tr>
            </thead>
            <tbody>
              {users.map((u) => (
                <tr key={u.username}>
                  <td>
                    <strong>{u.username}</strong>
                  </td>
                  <td>{u.accountCount}</td>
                  <td>{u.totalAvailable}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>

        <section className="panel">
          <h2>All Accounts (Freeze / Unfreeze Control)</h2>
          <table>
            <thead>
              <tr>
                <th>Owner</th>
                <th>UUID</th>
                <th>Balance</th>
                <th>Status</th>
                <th>Action</th>
              </tr>
            </thead>
            <tbody>
              {accounts.map((account) => (
                <tr key={account.id}>
                  <td>
                    <strong>{account.ownerSubject}</strong>
                  </td>
                  <td>
                    <code>{account.id.slice(0, 8)}…</code>
                  </td>
                  <td>
                    {account.available} {account.currency}
                  </td>
                  <td>
                    <span className={`status-badge status-${account.status.toLowerCase()}`}>{account.status}</span>
                  </td>
                  <td>
                    <button
                      type="button"
                      className={account.status === "ACTIVE" ? "btn-danger btn-sm" : "btn-primary btn-sm"}
                      disabled={busyAccountId === account.id}
                      onClick={() => toggleAccountStatus(account)}
                    >
                      {account.status === "ACTIVE" ? "Freeze" : "Unfreeze"}
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      </div>

      <section className="panel">
        <h2>All Recent Ledger Payments</h2>
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Time</th>
                <th>Status</th>
                <th>Amount</th>
                <th>Actor</th>
                <th>Idempotency-Key</th>
                <th>Payment ID</th>
              </tr>
            </thead>
            <tbody>
              {payments.map((p) => (
                <tr key={p.paymentId}>
                  <td>{new Date(p.createdAt).toLocaleTimeString()}</td>
                  <td>
                    <span className={`status-badge status-${p.status.toLowerCase()}`}>
                      {p.status}
                      {p.rejectionReason ? ` (${p.rejectionReason})` : ""}
                    </span>
                  </td>
                  <td>
                    <strong>
                      {p.amount} {p.currency}
                    </strong>
                  </td>
                  <td>{p.actorSubject}</td>
                  <td>
                    <code>{p.idempotencyKey}</code>
                  </td>
                  <td>
                    <button
                      type="button"
                      className="btn-link"
                      onClick={() => setAuditResourceId(p.paymentId)}
                      title="Click to copy into Audit Lookup"
                    >
                      <code>{p.paymentId.slice(0, 12)}…</code>
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      <div className="two-col-grid">
        <section className="panel">
          <h2>Recent Kafka Notifications (notification-service)</h2>
          {notifications.length === 0 ? (
            <p className="muted">No notifications recorded yet.</p>
          ) : (
            <div className="table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>Delivered At</th>
                    <th>Event Type</th>
                    <th>Payment ID</th>
                    <th>Status</th>
                  </tr>
                </thead>
                <tbody>
                  {notifications.map((n) => (
                    <tr key={n.eventId}>
                      <td>{new Date(n.deliveredAt).toLocaleTimeString()}</td>
                      <td>
                        <code>{n.eventType}</code>
                      </td>
                      <td>
                        <code>{n.paymentId.slice(0, 10)}…</code>
                      </td>
                      <td>{n.paymentStatus}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>

        <section className="panel">
          <h2>Audit Trail Lookup</h2>
          <form onSubmit={handleAuditSearch}>
            <label>
              Payment or Account UUID
              <input
                value={auditResourceId}
                onChange={(e) => setAuditResourceId(e.target.value)}
                placeholder="Paste payment or account UUID"
                required
              />
            </label>
            <button type="submit" className="btn-primary">
              Query Audit Log
            </button>
          </form>
          {auditResult && <pre className="code-block">{JSON.stringify(auditResult, null, 2)}</pre>}
        </section>
      </div>
    </div>
  );
};
