import React from "react";
import { CurrentUser } from "../types/payment";

interface HeaderProps {
  user: CurrentUser | null;
  upstreamInstance: string | null;
  onRefresh: () => void;
}

export const Header: React.FC<HeaderProps> = ({ user, upstreamInstance, onRefresh }) => {
  return (
    <header className="top-header">
      <div className="header-brand">
        <span className="brand-dot" />
        <strong>Payment Distributed System</strong>
        <span className="framework-pill">React 18 + Vite</span>
      </div>

      <div className="header-meta">
        {upstreamInstance && (
          <span className="instance-badge" title="Active backend replica via Nacos + Spring Cloud LoadBalancer">
            Replica: {upstreamInstance}
          </span>
        )}
        <a
          className="header-link"
          href="http://localhost:3000/d/payment-distributed-overview"
          target="_blank"
          rel="noreferrer"
        >
          Grafana
        </a>
        <a className="header-link" href="http://localhost:9090" target="_blank" rel="noreferrer">
          Prometheus
        </a>
        {user && (
          <span className="user-pill">
            {user.username}{" "}
            <small className={user.paymentAdmin ? "role-admin" : "role-user"}>
              {user.paymentAdmin ? "PAYMENT_ADMIN" : "USER"}
            </small>
          </span>
        )}
        <button type="button" className="btn-secondary btn-sm" onClick={onRefresh}>
          Refresh
        </button>
        <form method="post" action="/logout" style={{ margin: 0 }}>
          <button type="submit" className="btn-outline btn-sm">
            Log out
          </button>
        </form>
      </div>
    </header>
  );
};
