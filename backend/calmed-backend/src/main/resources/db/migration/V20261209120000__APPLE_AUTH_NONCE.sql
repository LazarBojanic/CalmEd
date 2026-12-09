CREATE TABLE apple_auth_nonce (
    id UUID PRIMARY KEY,
    nonce_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ NULL,

    CONSTRAINT apple_auth_nonce_hash_unique
        UNIQUE (nonce_hash),

    CONSTRAINT apple_auth_nonce_expiry_check
        CHECK (expires_at > created_at)
);

CREATE INDEX idx_apple_auth_nonce_expires_at
    ON apple_auth_nonce (expires_at);