INSERT INTO account_grant (account_id, client_subject)
SELECT '11111111-1111-1111-1111-111111111111', 'alice'
WHERE NOT EXISTS (
  SELECT 1 FROM account_grant
  WHERE account_id = '11111111-1111-1111-1111-111111111111' AND client_subject = 'alice'
);

INSERT INTO account_grant (account_id, client_subject)
SELECT '11111111-1111-1111-1111-111111111111', 'service-account-payment-client'
WHERE NOT EXISTS (
  SELECT 1 FROM account_grant
  WHERE account_id = '11111111-1111-1111-1111-111111111111' AND client_subject = 'service-account-payment-client'
);

INSERT INTO account_grant (account_id, client_subject)
SELECT '22222222-2222-2222-2222-222222222222', 'bob'
WHERE NOT EXISTS (
  SELECT 1 FROM account_grant
  WHERE account_id = '22222222-2222-2222-2222-222222222222' AND client_subject = 'bob'
);
