UPDATE payment AS p
SET apple_environment = se.environment,
    updated_at = CURRENT_TIMESTAMP
FROM store_entitlement AS se
WHERE p.provider = 'APPLE'
  AND se.store = 'APPLE'
  AND p.apple_original_transaction_id = se.store_transaction_id
  AND p.apple_environment IS NULL
  AND se.environment IN ('Production', 'Sandbox');