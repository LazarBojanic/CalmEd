package com.calmed.calmedbackend.repository.specification

import com.calmed.calmedbackend.model.raw.storeentitlement.StoreEntitlementProvider
import java.time.Instant

interface IStorePurchaseRevocationRepository {

    suspend fun recordRevocation(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        environment: String,
        revokedAt: Instant,
        eventAt: Instant = revokedAt
    ): Boolean

    suspend fun isRevoked(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        environment: String
    ): Boolean
    suspend fun lockTransaction(
        store: StoreEntitlementProvider,
        storeTransactionId: String
    )
    suspend fun recordReversal(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        environment: String,
        reversedAt: Instant
    ): Boolean
    suspend fun findLastEventAt(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        environment: String
    ): Instant?
}