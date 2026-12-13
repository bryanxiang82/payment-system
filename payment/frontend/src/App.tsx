import React, { useCallback, useEffect, useState } from "react";
import {
  AccountView,
  ClusterStatusView,
  CurrentUser,
  ManagedUserView,
  NotificationView,
  PaymentView,
} from "./types/payment";
import { apiFetch, onPaymentInstanceHeader } from "./api/client";
import { Header } from "./components/Header";
import { UserDashboard } from "./components/UserDashboard";
import { AdminDashboard } from "./components/AdminDashboard";

export const App: React.FC = () => {
  const [user, setUser] = useState<CurrentUser | null>(null);
  const [upstreamInstance, setUpstreamInstance] = useState<string | null>(null);
  const [loading, setLoading] = useState<boolean>(true);
  const [error, setError] = useState<string | null>(null);

  // User data
  const [myAccounts, setMyAccounts] = useState<AccountView[]>([]);
  const [myPayments, setMyPayments] = useState<PaymentView[]>([]);

  // Admin data
  const [managedUsers, setManagedUsers] = useState<ManagedUserView[]>([]);
  const [allAccounts, setAllAccounts] = useState<AccountView[]>([]);
  const [allPayments, setAllPayments] = useState<PaymentView[]>([]);
  const [notifications, setNotifications] = useState<NotificationView[]>([]);
  const [clusterStatus, setClusterStatus] = useState<ClusterStatusView | null>(null);

  useEffect(() => {
    onPaymentInstanceHeader((id) => setUpstreamInstance(id));
  }, []);

  const loadDashboardData = useCallback(async () => {
    try {
      setError(null);
      const meRes = await apiFetch<CurrentUser>("/api/me");
      setUser(meRes.data);

      if (meRes.data.paymentAdmin) {
        const [usersRes, accountsRes, paymentsRes, clusterRes, notifRes] = await Promise.all([
          apiFetch<ManagedUserView[]>("/api/admin/users"),
          apiFetch<AccountView[]>("/api/admin/accounts"),
          apiFetch<PaymentView[]>("/api/admin/payments"),
          apiFetch<ClusterStatusView>("/api/admin/cluster"),
          apiFetch<NotificationView[]>("/api/admin/notifications").catch(() => ({ data: [] as NotificationView[] })),
        ]);
        setManagedUsers(usersRes.data);
        setAllAccounts(accountsRes.data);
        setAllPayments(paymentsRes.data);
        setClusterStatus(clusterRes.data);
        setNotifications(notifRes.data);
      } else {
        const [accountsRes, paymentsRes] = await Promise.all([
          apiFetch<AccountView[]>("/api/me/accounts"),
          apiFetch<PaymentView[]>("/api/me/payments"),
        ]);
        setMyAccounts(accountsRes.data);
        setMyPayments(paymentsRes.data);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadDashboardData();
  }, [loadDashboardData]);

  return (
    <div className="app-shell">
      <Header user={user} upstreamInstance={upstreamInstance} onRefresh={() => void loadDashboardData()} />
      <main className="main-container">
        {loading && <div className="panel muted">Loading payment console…</div>}
        {error && (
          <div className="alert alert-error">
            <strong>Error:</strong> {error}
          </div>
        )}
        {!loading && user && !user.paymentAdmin && (
          <UserDashboard accounts={myAccounts} payments={myPayments} onDataChanged={loadDashboardData} />
        )}
        {!loading && user && user.paymentAdmin && (
          <AdminDashboard
            users={managedUsers}
            accounts={allAccounts}
            payments={allPayments}
            notifications={notifications}
            cluster={clusterStatus}
            onDataChanged={loadDashboardData}
          />
        )}
      </main>
    </div>
  );
};
