# Payment system

A distributed payment system split into three independently deployed Spring Boot microservices (`payment-system`, `payment-notification`, and `payment-gateway`). The ledger is the CP source of truth; Redis coordinates idempotency and distributed locks; Nacos provides service discovery and dynamic config; Kafka decouples ledger writes from the standalone notification service; Keycloak supplies OAuth2/OIDC identity.

The Spring Boot guide samples in `initial/` and `complete/` are unchanged. This service lives in `payment/`.

## CAP

Money and notifications do not share one consistency choice.

| Path | Choice | What happens when that dependency is partitioned |
| --- | --- | --- |
| Debit and credit | CP | The API rejects the payment if Postgres cannot commit. A debit that cannot be recorded is not accepted. |
| Idempotency cache & distributed lock | Coordinator in front of CP | Redis reserves `Idempotency-Key` and acquires ordered account locks (`SET NX PX` + owner Lua unlock + watchdog renewal) to shed hot-account contention before DB connections are consumed. If Redis is down, the API degrades gracefully to Postgres `SELECT ... FOR UPDATE` and unique `idempotency_key`. |
| Service registry & dynamic config | AP / cached discovery | Nacos registers `payment-system` replicas and `payment-gateway`, and pushes runtime config (`payment-system.yaml`). Gateway Spring Cloud LoadBalancer caches healthy instances locally (`lb://payment-system`). |
| Edge & service resilience | Fail-fast / bounded | Resilience4j protects the gateway (`CircuitBreaker` + `TimeLimiter` + `GET` `Retry` + fallback) and payment writes (`RateLimiter` + `Bulkhead` + `kafkaOutbox` `CircuitBreaker`). |
| Notifications | Eventual | The payment commits even when Kafka is down. The outbox row is in the same database transaction as the ledger. A publisher retries until Kafka accepts it. |

Readiness includes only the database. Kafka and Redis are not readiness gates, because a posted payment must not depend on them.

High availability here means more than one stateless API replica, not two writers of the same balance. Replicas share Postgres, Redis, and Kafka. The outbox claim uses `FOR UPDATE SKIP LOCKED`, so two replicas do not publish the same row at the same time. A crash leaves the row in `PUBLISHING`; it is reclaimed after 30 seconds. Consumers ignore a duplicate `eventId` anyway. Scaling the money table to multi-master would break the balance invariant. Postgres failover is the availability plan for the ledger.

## No double spending

Four checks, in order:

1. `Idempotency-Key` is reserved in Redis (`SET NX`) and stored forever on `payment.idempotency_key`. A retry returns the original payment, including a rejection. The same key with a different body is `409 IDEMPOTENCY_MISMATCH`.
2. The two account rows are locked with `SELECT ... FOR UPDATE` in id order, so concurrent debits of one account serialize and do not deadlock.
3. The debit is `UPDATE ... WHERE available_minor >= amount`. The balance column also has `CHECK (available_minor >= 0)`.
4. A posted payment writes two ledger rows, one debit and one credit, in the same transaction as the balance change, the audit row, and the outbox row. A posted row is never updated. A reversal would be a new payment.

Kafka delivery is at least once. `payment-system` only produces to `payment.events` via its transactional outbox; the standalone `payment-notification` microservice (`payment/notification/`) consumes `payment.events` (with a `payment.events.dlt` dead-letter topic) and inserts `event_id` into its isolated `notification.notification_delivery` schema before dispatching. A redelivery does not dispatch twice.

## Login, OAuth2, and JWT

Keycloak is the identity provider and hosts the login page at `http://localhost:8180`. It issues signed JWT access tokens for the `payment` realm. The gateway on `http://localhost:8080` validates those tokens before it routes `/api/**` to the payment service and relays a browser-login access token upstream. The payment service validates the same token itself: bypassing the gateway must not bypass authorization.

Open `http://localhost:8080/` to begin the authorization-code login flow. After login, the gateway shows a small payment dashboard with Alice and Bob's balances and a transfer form. A transfer is the only money-moving action: it atomically debits the source and credits the destination. The dashboard's **Log out** button clears both the gateway session and the Keycloak SSO session.

The Keycloak demo users are `alice` / `alice-local-password` and `bob` / `bob-local-password`. The Keycloak administration console is `http://localhost:8180/admin/` with `admin` / `admin-local-password`.

## Roles and data visibility

| Role | Permissions |
| --- | --- |
| `USER` (`alice`, `bob`) | See only owned accounts and payments; transfer only from an owned active account to another active account. |
| `PAYMENT_ADMIN` (`payment-admin` / `payment-admin-local-password`) | See all locally managed payment users, accounts, payments, and audits; freeze or unfreeze accounts. Cannot move money or adjust balances. |

Roles are issued by Keycloak and verified again by the payment API. The dashboard changes for usability, but it is not the authorization boundary. The API checks account ownership and roles for every request.

| Client | Default secret | Scopes | Can debit |
| --- | --- | --- | --- |
| `payment-client` | `payment-client-local-secret` | `payment.read`, `payment.write` | Alice's account |
| `observer-client` | `observer-client-local-secret` | `payment.read` | none |
| `intruder-client` | `intruder-client-local-secret` | `payment.read`, `payment.write` | none |

The values above are local-only defaults. Override them with environment variables such as `PAYMENT_CLIENT_SECRET` and `ALICE_PASSWORD` before `docker compose up`. The realm import consumes those variables only when the realm is first created; remove the `keycloak-postgres-data` volume to recreate the local realm.

`account_grant` remains the final authorization rule: a JWT scope lets a caller invoke an endpoint, and the verified JWT subject must have a grant to debit that account. The payment process uses `preferred_username` for human users and the verified authorized-party (`azp`) client id for machine clients.

## Seed accounts

| Owner | Account id | Balance |
| --- | --- | --- |
| alice | `11111111-1111-1111-1111-111111111111` | 1000.00 USD |
| bob | `22222222-2222-2222-2222-222222222222` | 250.00 USD |

Amounts are integer minor units in the database. `10.50` is `1050`. Floating point is not used.

## Run

From `payment/`:

```bash
docker compose up --build
```

Postgres is published on 5432, Redis on 6379, Nacos API on 8848 (gRPC 9848, console 8880), Kafka on 9092, Prometheus on 9090, Grafana on 3000, the Keycloak login page on 8180, and the gateway on 8080. Two `payment` replicas and the standalone `notification` service run internally behind Nacos service discovery and Spring Cloud LoadBalancer (`lb://payment-system`, `lb://payment-notification`). Every API response includes `X-Payment-Instance` or `X-Notification-Instance` so you can observe round-robin load balancing across replicas.

To run the payment API on the host against the same infrastructure, start the infrastructure services and configure its JWT issuer as `http://localhost:8180/realms/payment`. The container uses the Keycloak service hostname only to retrieve public signing keys.

`mvn test` in `payment/` does not need Docker. Tests run on H2 and an in-memory idempotency store, with Kafka and Redis auto-configuration turned off. JWTs are represented by verified security test fixtures; Keycloak is tested in the Docker integration flow.

Run the notification and gateway module tests separately:

```bash
cd notification && mvn test
cd ../gateway && mvn test
```

## Verify each component

Obtain a machine token from Keycloak:

```bash
TOKEN=$(curl -s -u payment-client:payment-client-local-secret \
  -d grant_type=client_credentials \
  -d "scope=payment.read payment.write" \
  http://localhost:8180/realms/payment/protocol/openid-connect/token \
  | jq -r .access_token)
```

The response `access_token` is a Keycloak JWT. Decode it and check `iss` is `http://localhost:8180/realms/payment`, then use the token only through the gateway.

Payment, then the same request again. The second response repeats `paymentId` and sends `Idempotency-Replayed: true`. Alice's balance moves once.

```bash
curl -s -D - http://localhost:8080/api/payments \
  -H "Authorization: Bearer $TOKEN" \
  -H "Idempotency-Key: pay-demo-0001" \
  -H "Content-Type: application/json" \
  -d "{\"fromAccountId\":\"11111111-1111-1111-1111-111111111111\",\"toAccountId\":\"22222222-2222-2222-2222-222222222222\",\"amount\":\"10.00\",\"currency\":\"USD\"}"
```

Account and audit:

```bash
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/accounts/11111111-1111-1111-1111-111111111111
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:8080/api/audit?resourceId=PAYMENT_ID"
```

Redis holds `payment:idem:result:pay-demo-0001` after the first call:

```bash
docker exec payment-redis redis-cli GET payment:idem:result:pay-demo-0001
```

Kafka: `payment` publishes to `payment.events`, and the standalone `notification` container consumes it, logs `Notification dispatched ...`, and serves queryable delivery records via `/api/notifications?paymentId=PAYMENT_ID` and `/api/admin/notifications`.

```bash
docker logs payment-api
docker exec payment-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic payment.events --from-beginning --timeout-ms 5000
```

Gateway, load balancing, Nacos cluster status, and payment readiness:

```bash
curl -s http://localhost:8080/actuator/health
curl -s -D - -o /dev/null -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/accounts/11111111-1111-1111-1111-111111111111 | grep -i X-Payment-Instance
```

Sign in as `payment-admin` (`payment-admin-local-password`) at `http://localhost:8080/` or call `/api/admin/cluster` to inspect live Nacos-registered instances, Resilience4j circuit breaker / bulkhead / rate-limiter metrics, and dynamic runtime lock/transfer settings.

Prometheus scrapes `/actuator/prometheus` from all replicas every 5 seconds (`http://localhost:9090/targets`), and Grafana (`http://localhost:3000`, admin login `admin` / `grafana-local-password`, anonymous viewer enabled) opens directly to the pre-provisioned **Payment Distributed System Overview** dashboard (`payment_transfers_total`, `payment_lock_events_total`, `payment_notifications_total`, Resilience4j bulkhead/circuit breaker states, P95 latency, and JVM heap per replica).

An observer token can read an account and cannot post a payment. An intruder token can call the write API and receives `403 DEBIT_NOT_ALLOWED`. Requests without a JWT are rejected at the gateway and again by the payment service.

## What to refine next

1. Move the authorization server out of this process and publish a stable JWK set. Add authorization-code login so `sub` is the customer, then derive grants from ownership.
2. Run a Postgres replica and practice promotion. Do not add a second writer for `account.available_minor`.
3. Give Kafka a replication factor of 3, and replace the log line with a webhook consumer plus a dead-letter topic.
4. Add refunds as a new posted payment that points at the original. Do not update a posted ledger row.
5. Put a load balancer in front of more than one API container. Drop `container_name` on `payment` before scaling it.
