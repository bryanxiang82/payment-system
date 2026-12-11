INSERT INTO account (id, owner_subject, currency, available_minor, version, status, created_at)
VALUES
  ('11111111-1111-1111-1111-111111111111', 'alice', 'USD', 100000, 0, 'ACTIVE', CURRENT_TIMESTAMP),
  ('22222222-2222-2222-2222-222222222222', 'bob', 'USD', 25000, 0, 'ACTIVE', CURRENT_TIMESTAMP);

INSERT INTO account_grant (account_id, client_subject)
VALUES
  ('11111111-1111-1111-1111-111111111111', 'payment-client'),
  ('22222222-2222-2222-2222-222222222222', 'payment-client');
