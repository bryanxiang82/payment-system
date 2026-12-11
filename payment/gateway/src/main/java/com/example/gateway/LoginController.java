package com.example.gateway;

import java.net.URI;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.util.HtmlUtils;

@Controller
public class LoginController {

  @GetMapping("/")
  @ResponseBody
  ResponseEntity<String> login(@AuthenticationPrincipal OAuth2User user) {
    if (user == null) {
      return ResponseEntity.status(HttpStatus.FOUND)
          .location(URI.create("/oauth2/authorization/payment-browser"))
          .build();
    }
    String username = user.getAttribute("preferred_username");
    if (username == null || username.isBlank()) {
      username = user.getName();
    }
    return ResponseEntity.ok()
        .contentType(MediaType.TEXT_HTML)
        .body(dashboard(HtmlUtils.htmlEscape(username)));
  }

  private static String dashboard(String username) {
    return """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width, initial-scale=1">
          <title>Payment System</title>
          <style>
            body { background: #f6f8fb; color: #172033; font: 16px system-ui, sans-serif; margin: 0; }
            header { align-items: center; background: #172033; color: #fff; display: flex; justify-content: space-between; padding: 1rem 8vw; }
            main { margin: 2rem auto; max-width: 900px; padding: 0 1rem; }
            .grid { display: grid; gap: 1rem; grid-template-columns: repeat(auto-fit, minmax(250px, 1fr)); }
            section, .card { background: #fff; border-radius: 10px; box-shadow: 0 2px 8px #17203318; padding: 1.25rem; }
            label { display: block; font-weight: 600; margin-top: .8rem; }
            input, select, button { box-sizing: border-box; font: inherit; margin-top: .35rem; padding: .6rem; width: 100%%; }
            button { background: #136f63; border: 0; border-radius: 6px; color: #fff; cursor: pointer; font-weight: 700; }
            button:hover { background: #0c5249; }
            header button { background: transparent; border: 1px solid #fff; margin: 0; width: auto; }
            form { margin: 0; }
            .balance { font-size: 1.7rem; font-weight: 700; margin: .5rem 0; }
            .muted { color: #64748b; }
            #result { min-height: 1.5rem; margin-top: 1rem; }
            .success { color: #0f766e; } .error { color: #b91c1c; }
            table { border-collapse: collapse; width: 100%%; } th, td { border-bottom: 1px solid #e2e8f0; padding: .55rem; text-align: left; }
            .hidden { display: none; } .admin { border-left: 4px solid #7c3aed; }
          </style>
        </head>
        <body>
          <header>
            <strong>Payment System</strong>
            <form method="post" action="/logout"><button type="submit">Log out</button></form>
          </header>
          <main>
            <p>Signed in as <strong>%s</strong>. Data access is enforced by the payment API, not this page. <span id="upstream-instance" class="muted"></span></p>
            <section>
              <h2>My accounts</h2>
              <div id="my-accounts" class="grid"></div>
            </section>
            <section id="transfer-panel">
              <h2>Transfer money</h2>
              <p class="muted">A successful transfer debits the source account and credits the destination account atomically.</p>
              <form id="transfer-form">
                <label>Debit from
                  <select id="fromAccount"></select>
                </label>
                <label>Credit to
                  <input id="toAccount" placeholder="Recipient account UUID" required>
                </label>
                <label>Amount (USD)
                  <input id="amount" inputmode="decimal" min="0.01" step="0.01" value="1.00" required>
                </label>
                <button type="submit">Post transfer</button>
              </form>
              <div id="result" role="status"></div>
            </section>
            <section>
              <h2>My recent payments</h2>
              <div id="my-payments" class="muted">Loading…</div>
            </section>
            <section id="admin-panel" class="admin hidden">
              <h2>Administrator: managed payment users</h2>
              <div id="managed-users" class="muted">Loading…</div>
              <h3>All accounts</h3>
              <div id="managed-accounts"></div>
              <h3>All recent payments</h3>
              <div id="managed-payments"></div>
              <h3>Recent Kafka notifications (standalone notification-service)</h3>
              <div id="managed-notifications" class="muted">Loading…</div>
              <h3>Distributed cluster, Nacos &amp; Resilience4j</h3>
              <pre id="cluster-status" class="muted">Loading…</pre>
              <h3>Audit lookup</h3>
              <form id="audit-form">
                <label>Payment or account UUID
                  <input id="audit-resource-id" required>
                </label>
                <button type="submit">View audit events</button>
              </form>
              <pre id="audit-result" class="muted"></pre>
            </section>
          </main>
          <script>
            const result = document.getElementById("result");
            const upstreamInstance = document.getElementById("upstream-instance");
            async function api(url, options = {}) {
              const response = await fetch(url, options);
              const instance = response.headers.get("X-Payment-Instance");
              if (instance) upstreamInstance.textContent = `(Served by ${instance})`;
              const body = await response.json();
              if (!response.ok) throw new Error(body.message || body.error || "Request failed");
              return body;
            }
            function accountCards(accounts) {
              return accounts.map(account => `<article class="card"><div class="muted">${account.status}</div><div class="balance">${account.available} ${account.currency}</div><div class="muted">${account.id}</div></article>`).join("");
            }
            function paymentTable(payments) {
              if (!payments.length) return "<p class='muted'>No payments found.</p>";
              return `<table><tr><th>When</th><th>Status</th><th>Amount</th><th>From</th><th>To</th></tr>${payments.map(payment => `<tr><td>${payment.createdAt}</td><td>${payment.status}</td><td>${payment.amount} ${payment.currency}</td><td>${payment.fromAccountId}</td><td>${payment.toAccountId}</td></tr>`).join("")}</table>`;
            }
            async function loadNormalUser() {
              const [accounts, payments] = await Promise.all([api("/api/me/accounts"), api("/api/me/payments")]);
              document.getElementById("my-accounts").innerHTML = accountCards(accounts);
              document.getElementById("my-payments").innerHTML = paymentTable(payments);
              document.getElementById("fromAccount").innerHTML = accounts.map(account => `<option value="${account.id}">${account.id} — ${account.available} ${account.currency}</option>`).join("");
            }
            async function loadAdmin() {
              const [users, accounts, payments, cluster, notifications] = await Promise.all([
                api("/api/admin/users"),
                api("/api/admin/accounts"),
                api("/api/admin/payments"),
                api("/api/admin/cluster"),
                api("/api/admin/notifications").catch(() => [])
              ]);
              document.getElementById("admin-panel").classList.remove("hidden");
              document.getElementById("transfer-panel").classList.add("hidden");
              document.getElementById("managed-users").innerHTML = `<table><tr><th>User</th><th>Accounts</th><th>Available</th></tr>${users.map(user => `<tr><td>${user.username}</td><td>${user.accountCount}</td><td>${user.totalAvailable}</td></tr>`).join("")}</table>`;
              document.getElementById("managed-accounts").innerHTML = `<table><tr><th>Owner</th><th>Balance</th><th>Status</th><th>Action</th></tr>${accounts.map(account => `<tr><td>${account.ownerSubject}</td><td>${account.available} ${account.currency}</td><td>${account.status}</td><td><button data-account="${account.id}" data-status="${account.status}">${account.status === "ACTIVE" ? "Freeze" : "Unfreeze"}</button></td></tr>`).join("")}</table>`;
              document.getElementById("managed-payments").innerHTML = paymentTable(payments);
              document.getElementById("managed-notifications").innerHTML = notifications.length
                ? `<table><tr><th>Delivered</th><th>Event</th><th>Payment</th><th>Status</th></tr>${notifications.map(n => `<tr><td>${n.deliveredAt}</td><td>${n.eventType}</td><td>${n.paymentId}</td><td>${n.paymentStatus}</td></tr>`).join("")}</table>`
                : "<p class='muted'>No notifications recorded yet.</p>";
              document.getElementById("cluster-status").textContent = JSON.stringify(cluster, null, 2);
              document.querySelectorAll("[data-account]").forEach(button => button.addEventListener("click", async () => {
                const status = button.dataset.status === "ACTIVE" ? "FROZEN" : "ACTIVE";
                await api(`/api/admin/accounts/${button.dataset.account}/status`, {
                  method: "PATCH", headers: {"Content-Type": "application/json"}, body: JSON.stringify({status})
                });
                await loadAdmin();
              }));
            }
            document.getElementById("transfer-form").addEventListener("submit", async event => {
              event.preventDefault();
              result.className = "muted";
              result.textContent = "Posting transfer…";
              try {
                const payment = await api("/api/payments", {
                method: "POST",
                headers: {
                  "Content-Type": "application/json",
                  "Idempotency-Key": crypto.randomUUID()
                },
                body: JSON.stringify({
                  fromAccountId: document.getElementById("fromAccount").value,
                  toAccountId: document.getElementById("toAccount").value,
                  amount: document.getElementById("amount").value,
                  currency: "USD"
                })
                });
                result.className = "success";
                result.textContent = `Payment ${payment.paymentId} posted.`;
                await loadNormalUser();
              } catch (error) {
                result.className = "error";
                result.textContent = error.message;
              }
            });
            document.getElementById("audit-form").addEventListener("submit", async event => {
              event.preventDefault();
              document.getElementById("audit-result").textContent = JSON.stringify(
                await api(`/api/audit?resourceId=${encodeURIComponent(document.getElementById("audit-resource-id").value)}`),
                null, 2);
            });
            api("/api/me").then(user => user.paymentAdmin ? loadAdmin() : loadNormalUser()).catch(error => {
              result.className = "error"; result.textContent = error.message;
            });
          </script>
        </body>
        </html>
        """.formatted(username);
  }
}
