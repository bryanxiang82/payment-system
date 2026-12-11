CREATE TABLE account (
  id CHAR(36) PRIMARY KEY,
  owner_subject VARCHAR(128) NOT NULL,
  currency CHAR(3) NOT NULL,
  available_minor BIGINT NOT NULL,
  version BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  CONSTRAINT account_balance_non_negative CHECK (available_minor >= 0),
  CONSTRAINT account_status CHECK (status IN ('ACTIVE', 'FROZEN'))
);

CREATE TABLE account_grant (
  account_id CHAR(36) NOT NULL REFERENCES account (id),
  client_subject VARCHAR(128) NOT NULL,
  PRIMARY KEY (account_id, client_subject)
);

CREATE TABLE payment (
  id CHAR(36) PRIMARY KEY,
  idempotency_key VARCHAR(80) NOT NULL,
  request_hash CHAR(64) NOT NULL,
  from_account_id CHAR(36) NOT NULL REFERENCES account (id),
  to_account_id CHAR(36) NOT NULL REFERENCES account (id),
  amount_minor BIGINT NOT NULL,
  currency CHAR(3) NOT NULL,
  status VARCHAR(16) NOT NULL,
  rejection_reason VARCHAR(64),
  actor_subject VARCHAR(128) NOT NULL,
  correlation_id VARCHAR(80) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  CONSTRAINT payment_idempotency_key UNIQUE (idempotency_key),
  CONSTRAINT payment_amount_positive CHECK (amount_minor > 0),
  CONSTRAINT payment_status CHECK (status IN ('POSTED', 'REJECTED')),
  CONSTRAINT payment_posted_accounts_differ CHECK (status <> 'POSTED' OR from_account_id <> to_account_id),
  CONSTRAINT payment_posted_has_no_reason CHECK (status <> 'POSTED' OR rejection_reason IS NULL),
  CONSTRAINT payment_rejected_has_reason CHECK (status <> 'REJECTED' OR rejection_reason IS NOT NULL)
);

CREATE TABLE ledger_entry (
  id CHAR(36) PRIMARY KEY,
  payment_id CHAR(36) NOT NULL REFERENCES payment (id),
  account_id CHAR(36) NOT NULL REFERENCES account (id),
  direction VARCHAR(8) NOT NULL,
  amount_minor BIGINT NOT NULL,
  balance_after_minor BIGINT NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  CONSTRAINT ledger_direction CHECK (direction IN ('DEBIT', 'CREDIT')),
  CONSTRAINT ledger_amount_positive CHECK (amount_minor > 0),
  CONSTRAINT ledger_balance_non_negative CHECK (balance_after_minor >= 0),
  CONSTRAINT ledger_one_direction_per_payment UNIQUE (payment_id, direction)
);

CREATE TABLE audit_log (
  id CHAR(36) PRIMARY KEY,
  occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
  actor_subject VARCHAR(128) NOT NULL,
  action VARCHAR(64) NOT NULL,
  resource_type VARCHAR(64) NOT NULL,
  resource_id CHAR(36) NOT NULL,
  outcome VARCHAR(16) NOT NULL,
  correlation_id VARCHAR(80) NOT NULL,
  detail VARCHAR(1000) NOT NULL
);

CREATE INDEX idx_audit_resource ON audit_log (resource_id, occurred_at);

CREATE TABLE outbox_event (
  id CHAR(36) PRIMARY KEY,
  aggregate_id CHAR(36) NOT NULL,
  event_type VARCHAR(64) NOT NULL,
  partition_key VARCHAR(64) NOT NULL,
  payload TEXT NOT NULL,
  status VARCHAR(16) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  claimed_at TIMESTAMP WITH TIME ZONE,
  published_at TIMESTAMP WITH TIME ZONE,
  CONSTRAINT outbox_status CHECK (status IN ('PENDING', 'PUBLISHING', 'PUBLISHED'))
);

CREATE INDEX idx_outbox_claim ON outbox_event (status, created_at);

CREATE TABLE processed_event (
  event_id CHAR(36) PRIMARY KEY,
  processed_at TIMESTAMP WITH TIME ZONE NOT NULL
);
