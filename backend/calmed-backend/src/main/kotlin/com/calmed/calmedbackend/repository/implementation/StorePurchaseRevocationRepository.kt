package com.calmed.calmedbackend.repository.implementation

import com.calmed.calmedbackend.model.raw.storeentitlement.StoreEntitlementProvider
import com.calmed.calmedbackend.model.raw.storeentitlement.StorePurchaseRevocationTable
import com.calmed.calmedbackend.repository.specification.IStorePurchaseRevocationRepository
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.time.Instant
import java.nio.ByteBuffer
import java.security.MessageDigest

class StorePurchaseRevocationRepository :
    IStorePurchaseRevocationRepository {

    override suspend fun lockTransaction(
        store: StoreEntitlementProvider,
        storeTransactionId: String
    ) {
        require(storeTransactionId.isNotBlank())

        val lockKey = "calmed:store:${store.name}:$storeTransactionId"

        val hash = MessageDigest
            .getInstance("SHA-256")
            .digest(lockKey.toByteArray(Charsets.UTF_8))

        val lockId = ByteBuffer.wrap(hash).getLong()

        val transaction = TransactionManager.current()

        transaction.exec(
            "SELECT pg_advisory_xact_lock($lockId)"
        ) { resultSet ->
            resultSet.next()
        }
    }

    override suspend fun recordRevocation(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        environment: String,
        revokedAt: Instant,
        eventAt: Instant
    ): Boolean {
        require(storeTransactionId.isNotBlank())
        require(environment.isNotBlank())

        val inserted = StorePurchaseRevocationTable.insertIgnore {
            it[StorePurchaseRevocationTable.store] = store
            it[StorePurchaseRevocationTable.storeTransactionId] =
                storeTransactionId
            it[StorePurchaseRevocationTable.environment] = environment
            it[StorePurchaseRevocationTable.revokedAt] = revokedAt
            it[StorePurchaseRevocationTable.lastEventAt] = eventAt
        }.insertedCount

        if (inserted > 0) {
            return true
        }

        val updated = StorePurchaseRevocationTable.update({
            (StorePurchaseRevocationTable.store eq store) and
                    (StorePurchaseRevocationTable.storeTransactionId eq
                            storeTransactionId) and
                    (StorePurchaseRevocationTable.environment eq environment) and
                    (StorePurchaseRevocationTable.lastEventAt less eventAt)
        }) {
            it[StorePurchaseRevocationTable.revokedAt] = revokedAt
            it[StorePurchaseRevocationTable.reversedAt] = null
            it[StorePurchaseRevocationTable.lastEventAt] = eventAt
            it[StorePurchaseRevocationTable.updatedAt] = Instant.now()
        }

        return updated > 0
    }

    override suspend fun recordReversal(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        environment: String,
        reversedAt: Instant
    ): Boolean {
        require(store == StoreEntitlementProvider.APPLE)
        require(storeTransactionId.isNotBlank())
        require(environment in setOf("Production", "Sandbox"))

        val inserted = StorePurchaseRevocationTable.insertIgnore {
            it[StorePurchaseRevocationTable.store] = store
            it[StorePurchaseRevocationTable.storeTransactionId] =
                storeTransactionId
            it[StorePurchaseRevocationTable.environment] = environment
            it[StorePurchaseRevocationTable.revokedAt] = reversedAt
            it[StorePurchaseRevocationTable.reversedAt] = reversedAt
            it[StorePurchaseRevocationTable.lastEventAt] = reversedAt
        }.insertedCount

        if (inserted > 0) {
            return true
        }

        val updatedRows = StorePurchaseRevocationTable.update({
            (StorePurchaseRevocationTable.store eq store) and
                    (StorePurchaseRevocationTable.storeTransactionId eq
                            storeTransactionId) and
                    (StorePurchaseRevocationTable.environment eq environment) and
                    (StorePurchaseRevocationTable.lastEventAt less reversedAt)
        }) {
            it[StorePurchaseRevocationTable.reversedAt] = reversedAt
            it[StorePurchaseRevocationTable.lastEventAt] = reversedAt
            it[StorePurchaseRevocationTable.updatedAt] = Instant.now()
        }

        return updatedRows > 0
    }

    override suspend fun isRevoked(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        environment: String
    ): Boolean {
        require(storeTransactionId.isNotBlank())
        require(environment.isNotBlank())

        return StorePurchaseRevocationTable
            .selectAll()
            .where {
                (StorePurchaseRevocationTable.store eq store) and
                        (StorePurchaseRevocationTable.storeTransactionId eq
                                storeTransactionId) and
                        (StorePurchaseRevocationTable.environment eq environment) and
                        StorePurchaseRevocationTable.reversedAt.isNull()
            }
            .limit(1)
            .firstOrNull() != null
    }
    override suspend fun findLastEventAt(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        environment: String
    ): Instant? {
        require(storeTransactionId.isNotBlank())
        require(environment.isNotBlank())

        return StorePurchaseRevocationTable
            .selectAll()
            .where {
                (StorePurchaseRevocationTable.store eq store) and
                        (StorePurchaseRevocationTable.storeTransactionId eq
                                storeTransactionId) and
                        (StorePurchaseRevocationTable.environment eq environment)
            }
            .limit(1)
            .firstOrNull()
            ?.get(StorePurchaseRevocationTable.lastEventAt)
    }
}