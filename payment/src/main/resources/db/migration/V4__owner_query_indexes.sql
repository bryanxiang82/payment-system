CREATE INDEX idx_account_owner ON account (owner_subject);
CREATE INDEX idx_payment_from_created ON payment (from_account_id, created_at);
CREATE INDEX idx_payment_to_created ON payment (to_account_id, created_at);
