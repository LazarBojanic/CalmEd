CREATE TABLE used_password_reset_token (
    jti UUID PRIMARY KEY,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_used_password_reset_token_expires_at
    ON used_password_reset_token (expires_at);