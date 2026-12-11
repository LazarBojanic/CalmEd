package com.calmed.calmedbackend.model.raw.storeentitlement

import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.javatime.CurrentTimestamp
import org.jetbrains.exposed.v1.javatime.timestamp

object StorePurchaseRevocationTable :
    UUIDTable(name = "store_purchase_revocation") {

    val store = enumerationByName(
        "store",
        16,
        StoreEntitlementProvider::class
    )

    val storeTransactionId = varchar("store_transaction_id", 1024)
    val environment = varchar("environment", 32)
    val revokedAt = timestamp("revoked_at")
    val reversedAt = timestamp("reversed_at").nullable()
    val lastEventAt = timestamp("last_event_at")
    val createdAt = timestamp("created_at")
        .defaultExpression(CurrentTimestamp)

    val updatedAt = timestamp("updated_at")
        .defaultExpression(CurrentTimestamp)

    init {
        uniqueIndex(store, storeTransactionId, environment)
    }
}