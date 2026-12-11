package com.calmed.calmedbackend.model.raw.storeentitlement

internal enum class EntitlementGrantResult {
    GRANTED,
    RESTORED,
    CONFLICT,
    OWNERSHIP_UNVERIFIED,
    REVOKED
}