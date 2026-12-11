ALTER TABLE payment
ADD COLUMN apple_environment VARCHAR(32) NULL;

CREATE TABLE store_purchase_revocation (
    id UUID PRIMARY KEY,
    store VARCHAR(16) NOT NULL,
    store_transaction_id VARCHAR(1024) NOT NULL,
    environment VARCHAR(32) NOT NULL,
    revoked_at TIMESTAMP NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,

    CONSTRAINT store_purchase_revocation_transaction_unique
        UNIQUE (store, store_transaction_id, environment)
);
ALTER TABLE store_entitlement
DROP CONSTRAINT store_entitlement_store_user_id_unique;

CREATE UNIQUE INDEX store_entitlement_active_user_unique
ON store_entitlement (store, user_id)
WHERE revoked_at IS NULL;

CREATE INDEX payment_apple_environment_idx
ON payment (apple_original_transaction_id, apple_environment)
WHERE provider = 'APPLE';