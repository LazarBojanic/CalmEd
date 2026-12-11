DROP INDEX store_entitlement_active_user_unique;

CREATE INDEX store_entitlement_active_user_idx
    ON store_entitlement (store, user_id)
    WHERE revoked_at IS NULL;