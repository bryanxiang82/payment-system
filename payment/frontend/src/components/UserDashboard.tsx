import React, { useState } from "react";
import { AccountView, AuditView, PaymentView } from "../types/payment";
import { ApiClientError, apiFetch } from "../api/client";

const KNOWN_RECIPIENTS = [
  { label: "Alice (11111111-...)", id: "11111111-1111-1111-1111-111111111111" },
  { label: "Bob (22222222-...)", id: "22222222-2222-2222-2222-222222222222" },
];

interface UserDashboardProps {
  accounts: AccountView[];
  payments: PaymentView[];
  onDataChanged: () => Promise<void>;
}

export const UserDashboard: React.FC<UserDashboardProps> = ({ accounts, payments, onDataChanged }) => {
  const [fromAccountId, setFromAccountId] = useState<string>(accounts[0]?.id || "");
  const [toAccountId, setToAccountId] = useState<string>("22222222-2222-2222-2222-222222222222");
  const [amount, setAmount] = useState<string>("1.00");
  const [customIdempotencyKey, setCustomIdempotencyKey] = useState<string>("");
  const [lastUsedKey, setLastUsedKey] = useState<string>("");
  const [transferStatus, setTransferStatus] = useState<{
    type: "idle" | "loading" | "success" | "error";
    message: string;
  }>({ type: "idle", message: "" });

  // High-Concurrency Burst Simulator State
  const [burstConcurrency, setBurstConcurrency] = useState<number>(10);
  const [burstMode, setBurstMode] = useState<"unique" | "shared">("shared");
  const [burstAmount, setBurstAmount] = useState<string>("0.50");
  const [burstRunning, setBurstRunning] = useState<boolean>(false);
  const [burstSummary, setBurstSummary] = useState<{
    elapsedMs: number;
    outcomes: Record<string, number>;
    instances: Record<string, number>;
  } | null>(null);

  // Audit Drawer State
  const [auditItems, setAuditItems] = useState<AuditView[] | null>(null);
  const [auditResourceId, setAuditResourceId] = useState<string>("");

  const effectiveFrom = fromAccountId || accounts[0]?.id || "";

  const handleTransfer = async (event: React.FormEvent) => {
    event.preventDefault();
    const idemKey = customIdempotencyKey.trim() || crypto.randomUUID();
    setLastUsedKey(idemKey);
    setTransferStatus({ type: "loading", message: `Posting transfer (Idempotency-Key: ${idemKey})…` });

    try {
      const res = await apiFetch<PaymentView>("/api/payments", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Idempotency-Key": idemKey,
        },
        body: JSON.stringify({
          fromAccountId: effectiveFrom,
          toAccountId: toAccountId.trim(),
          amount,
          currency: "USD",
        }),
      });
      const replayLabel = res.idempotencyReplayed ? " [IDEMPOTENT REPLAY — no extra debit]" : "";
      setTransferStatus({
        type: "success",
        message: `Payment ${res.data.paymentId} ${res.data.status} (${res.data.amount} ${res.data.currency})${replayLabel}`,
      });
      await onDataChanged();
    } catch (err) {
      const msg = err instanceof ApiClientError ? `${err.errorCode}: ${err.message}` : String(err);
      setTransferStatus({ type: "error", message: msg });
      await onDataChanged();
    }
  };

  const runConcurrencyBurst = async () => {
    if (!effectiveFrom) return;
    setBurstRunning(true);
    setBurstSummary(null);

    const runId = crypto.randomUUID().slice(0, 8);
    const sharedKey = `ui-storm-${runId}-shared`;
    const keys = Array.from({ length: burstConcurrency }, (_, idx) =>
      burstMode === "shared" ? sharedKey : `ui-hot-${runId}-${String(idx + 1).padStart(3, "0")}`
    );

    const started = performance.now();
    const outcomes: Record<string, number> = {};
    const instances: Record<string, number> = {};

    await Promise.all(
      keys.map(async (key) => {
        try {
          const res = await apiFetch<PaymentView>("/api/payments", {
            method: "POST",
            headers: {
              "Content-Type": "application/json",
              "Idempotency-Key": key,
            },
            body: JSON.stringify({
              fromAccountId: effectiveFrom,
              toAccountId: toAccountId.trim(),
              amount: burstAmount,
              currency: "USD",
            }),
          });
          const label = `201 ${res.data.status} (replayed=${res.idempotencyReplayed})`;
          outcomes[label] = (outcomes[label] || 0) + 1;
          const inst = res.paymentInstance || "gateway";
          instances[inst] = (instances[inst] || 0) + 1;
        } catch (err) {
          if (err instanceof ApiClientError) {
            const label = `${err.status} ${err.errorCode}`;
            outcomes[label] = (outcomes[label] || 0) + 1;
            const inst = err.paymentInstance || "gateway";
            instances[inst] = (instances[inst] || 0) + 1;
          } else {
            outcomes["NETWORK_ERROR"] = (outcomes["NETWORK_ERROR"] || 0) + 1;
          }
        }
      })
    );

    setBurstSummary({
      elapsedMs: Math.round(performance.now() - started),
      outcomes,
      instances,
    });
    setBurstRunning(false);
    await onDataChanged();
  };

  const inspectAudit = async (resourceId: string) => {
    setAuditResourceId(resourceId);
    const res = await apiFetch<AuditView[]>(`/api/audit?resourceId=${encodeURIComponent(resourceId)}`);
    setAuditItems(res.data);
  };

  return (
    <div className="dashboard-stack">
      <section className="panel">
        <div className="panel-header">
          <h2>My Accounts</h2>
          <span className="muted">Pessimistic row locking + Redis distributed lock per account</span>
        </div>
        <div className="card-grid">
          {accounts.map((account) => (
            <article key={account.id} className="account-card">
              <div className="account-card-top">
                <span className={`status-badge status-${account.status.toLowerCase()}`}>{account.status}</span>
                <span className="muted">{account.ownerSubject}</span>
              </div>
              <div className="account-balance">
                {account.available} <small>{account.currency}</small>
              </div>
              <div className="account-uuid">
                <code>{account.id}</code>
                <button
                  type="button"
                  className="btn-link"
                  onClick={() => inspectAudit(account.id)}
                  title="Inspect account audit log"
                >
                  Audit
                </button>
              </div>
            </article>
          ))}
        </div>
      </section>

      <div className="two-col-grid">
        <section className="panel">
          <h2>Transfer Money</h2>
          <p className="muted">
            Protected by Resilience4j Bulkhead/RateLimiter, Redis Idempotency reservation, and ACID ledger entries.
          </p>
          <form onSubmit={handleTransfer}>
            <label>
              Debit From Account
              <select value={effectiveFrom} onChange={(e) => setFromAccountId(e.target.value)}>
                {accounts.map((a) => (
                  <option key={a.id} value={a.id}>
                    {a.id} — {a.available} {a.currency}
                  </option>
                ))}
              </select>
            </label>

            <label>
              Credit To Account UUID
              <input
                value={toAccountId}
                onChange={(e) => setToAccountId(e.target.value)}
                placeholder="Recipient account UUID"
                required
              />
              <div className="quick-chips">
                {KNOWN_RECIPIENTS.map((r) => (
                  <button
                    key={r.id}
                    type="button"
                    className="chip"
                    onClick={() => setToAccountId(r.id)}
                  >
                    Use {r.label}
                  </button>
                ))}
              </div>
            </label>

            <label>
              Amount (USD)
              <input
                type="number"
                min="0.01"
                step="0.01"
                value={amount}
                onChange={(e) => setAmount(e.target.value)}
                required
              />
            </label>

            <label>
              Idempotency-Key <span className="muted">(optional — leave blank to auto-generate)</span>
              <div className="inline-input-group">
                <input
                  value={customIdempotencyKey}
                  onChange={(e) => setCustomIdempotencyKey(e.target.value)}
                  placeholder="Auto-generated UUID if blank"
                />
                {lastUsedKey && (
                  <button
                    type="button"
                    className="btn-secondary btn-sm"
                    onClick={() => setCustomIdempotencyKey(lastUsedKey)}
                    title="Reuse last Idempotency-Key to test safe replay"
                  >
                    Reuse Last Key
                  </button>
                )}
              </div>
            </label>

            <button type="submit" className="btn-primary" disabled={transferStatus.type === "loading"}>
              {transferStatus.type === "loading" ? "Posting…" : "Post Transfer"}
            </button>
          </form>

          {transferStatus.type !== "idle" && (
            <div className={`alert alert-${transferStatus.type}`} role="status">
              {transferStatus.message}
            </div>
          )}
        </section>

        <section className="panel panel-highlight">
          <h2>High-Concurrency Burst Simulator</h2>
          <p className="muted">
            Fire parallel HTTP requests from the browser to simulate duplicate Idempotency-Key storms or hot-account
            contention across K8s replicas.
          </p>

          <label>
            Simulation Mode
            <select value={burstMode} onChange={(e) => setBurstMode(e.target.value as "unique" | "shared")}>
              <option value="shared">Duplicate Idempotency-Key Storm (all requests share 1 key)</option>
              <option value="unique">Hot-Account Concurrent Debits (each request has a unique key)</option>
            </select>
          </label>

          <div className="two-col-grid">
            <label>
              Concurrent Requests
              <select value={burstConcurrency} onChange={(e) => setBurstConcurrency(Number(e.target.value))}>
                <option value={5}>5 parallel requests</option>
                <option value={10}>10 parallel requests</option>
                <option value={20}>20 parallel requests</option>
                <option value={30}>30 parallel requests</option>
              </select>
            </label>
            <label>
              Amount per Request (USD)
              <input
                type="number"
                min="0.01"
                step="0.01"
                value={burstAmount}
                onChange={(e) => setBurstAmount(e.target.value)}
              />
            </label>
          </div>

          <button type="button" className="btn-accent" onClick={runConcurrencyBurst} disabled={burstRunning}>
            {burstRunning ? `Firing ${burstConcurrency} Concurrent Requests…` : `Run ${burstConcurrency}-Request Burst`}
          </button>

          {burstSummary && (
            <div className="burst-results">
              <div className="burst-stat-header">
                <strong>Completed in {burstSummary.elapsedMs} ms</strong>
              </div>
              <div className="burst-columns">
                <div>
                  <h4>HTTP Outcomes</h4>
                  <ul>
                    {Object.entries(burstSummary.outcomes).map(([k, count]) => (
                      <li key={k}>
                        <code>{k}</code>: <strong>{count}</strong>
                      </li>
                    ))}
                  </ul>
                </div>
                <div>
                  <h4>Replica Load Balancing</h4>
                  <ul>
                    {Object.entries(burstSummary.instances).map(([inst, count]) => (
                      <li key={inst}>
                        <code>{inst}</code>: <strong>{count}</strong>
                      </li>
                    ))}
                  </ul>
                </div>
              </div>
            </div>
          )}
        </section>
      </div>

      <section className="panel">
        <div className="panel-header">
          <h2>My Recent Payments</h2>
          <span className="muted">Showing latest {payments.length} ledger transactions</span>
        </div>
        {payments.length === 0 ? (
          <p className="muted">No payments found yet.</p>
        ) : (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Created At</th>
                  <th>Status</th>
                  <th>Amount</th>
                  <th>Idempotency-Key</th>
                  <th>From</th>
                  <th>To</th>
                  <th>Audit</th>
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
                    <td>
                      <code>{p.idempotencyKey}</code>
                    </td>
                    <td>
                      <code>{p.fromAccountId.slice(0, 8)}…</code>
                    </td>
                    <td>
                      <code>{p.toAccountId.slice(0, 8)}…</code>
                    </td>
                    <td>
                      <button type="button" className="btn-link" onClick={() => inspectAudit(p.paymentId)}>
                        Inspect
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {auditItems && (
        <section className="panel">
          <div className="panel-header">
            <h2>Audit Trail for {auditResourceId}</h2>
            <button type="button" className="btn-secondary btn-sm" onClick={() => setAuditItems(null)}>
              Close
            </button>
          </div>
          <pre className="code-block">{JSON.stringify(auditItems, null, 2)}</pre>
        </section>
      )}
    </div>
  );
};
