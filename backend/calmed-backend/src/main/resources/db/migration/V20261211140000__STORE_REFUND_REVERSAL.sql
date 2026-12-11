ALTER TABLE store_purchase_revocation
    ADD COLUMN reversed_at TIMESTAMP NULL,
    ADD COLUMN last_event_at TIMESTAMP NULL;

UPDATE store_purchase_revocation
SET last_event_at = revoked_at
WHERE last_event_at IS NULL;

ALTER TABLE store_purchase_revocation
    ALTER COLUMN last_event_at SET NOT NULL;