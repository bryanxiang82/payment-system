CREATE TABLE notification_delivery (
  event_id CHAR(36) PRIMARY KEY,
  payment_id CHAR(36) NOT NULL,
  event_type VARCHAR(64) NOT NULL,
  payment_status VARCHAR(16) NOT NULL,
  amount_minor BIGINT NOT NULL,
  currency CHAR(3) NOT NULL,
  from_account_id CHAR(36) NOT NULL,
  to_account_id CHAR(36) NOT NULL,
  idempotency_key VARCHAR(80) NOT NULL,
  rejection_reason VARCHAR(64),
  correlation_id VARCHAR(80) NOT NULL,
  delivered_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_notification_payment_id ON notification_delivery (payment_id, delivered_at);
CREATE INDEX idx_notification_delivered_at ON notification_delivery (delivered_at);
