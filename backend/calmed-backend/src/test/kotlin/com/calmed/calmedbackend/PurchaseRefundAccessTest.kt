package com.calmed.calmedbackend

import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.raw.storeentitlement.StoreEntitlementProvider
import com.calmed.calmedbackend.repository.implementation.PaymentRepository
import com.calmed.calmedbackend.repository.implementation.StoreEntitlementRepository
import com.calmed.calmedbackend.repository.implementation.StorePurchaseRevocationRepository
import com.calmed.calmedbackend.service.implementation.PaymentService
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class PurchaseRefundAccessTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun connectToTestDatabase() {
            AppleAuthNonceServiceTest.setupDatabase()
        }
    }

    private val service = PaymentService(
        userService = mockk(),
        paymentRepository = PaymentRepository(),
        storeEntitlementRepository = StoreEntitlementRepository(),
        stripeConfig = mockk(relaxed = true),
        paypalConfig = mockk(relaxed = true),
        googlePlayConfig = mockk(relaxed = true),
        appleConfig = mockk(relaxed = true),
        storePurchaseRevocationRepository = StorePurchaseRevocationRepository()
    )

    @Test
    fun `refund of the only purchase removes access`() = runBlocking {
        checkAccessAfterRefund(hasApplePurchase = false)
    }

    @Test
    fun `valid Apple purchase keeps access after Google refund`() = runBlocking {
        checkAccessAfterRefund(hasApplePurchase = true)
    }

    private suspend fun checkAccessAfterRefund(hasApplePurchase: Boolean) {
        val userId = UUID.randomUUID()
        val googleToken = "refund-test-$userId"
        val appleId = "apple-test-$userId"

        try {
            withTransaction {
                val tx = TransactionManager.current()
                tx.exec(
                    """
                    INSERT INTO "user" (id, email, username)
                    VALUES ('$userId', '$userId@example.test', '$userId')
                    """.trimIndent()
                )
                tx.exec(
                    """
                    INSERT INTO store_entitlement (id, store, store_transaction_id, user_id)
                    VALUES ('${UUID.randomUUID()}', 'GOOGLE', '$googleToken', '$userId')
                    """.trimIndent()
                )
                tx.exec(
                    """
                    INSERT INTO payment (id, user_id, provider, google_purchase_token, status)
                    VALUES ('${UUID.randomUUID()}', '$userId', 'GOOGLE', '$googleToken', 'SUCCESSFUL')
                    """.trimIndent()
                )

                if (hasApplePurchase) {
                    tx.exec(
                        """
                        INSERT INTO store_entitlement
                            (id, store, store_transaction_id, user_id, environment)
                        VALUES ('${UUID.randomUUID()}', 'APPLE', '$appleId', '$userId', 'Production')
                        """.trimIndent()
                    )
                    tx.exec(
                        """
                        INSERT INTO payment
                            (id, user_id, provider, apple_original_transaction_id, apple_environment, status)
                        VALUES ('${UUID.randomUUID()}', '$userId', 'APPLE', '$appleId', 'Production', 'SUCCESSFUL')
                        """.trimIndent()
                    )
                }
            }

            assertTrue(service.hasActiveAccess(userId), "Access before refund")

            val refundTime = Instant.now()
            service.applyGoogleRefund(googleToken, refundTime)
            service.applyGoogleRefund(googleToken, refundTime)

            assertEquals(hasApplePurchase, service.hasActiveAccess(userId), "Access after refund")

            withTransaction {
                val tx = TransactionManager.current()

                fun count(sql: String): Int = requireNotNull(
                    tx.exec(sql) { rows ->
                        check(rows.next())
                        rows.getInt(1)
                    }
                )

                assertEquals(1, count("""
                    SELECT count(*) FROM store_purchase_revocation
                    WHERE store = 'GOOGLE' AND store_transaction_id = '$googleToken'
                      AND environment = 'GooglePlay'
                """.trimIndent()))

                assertEquals(1, count("""
                    SELECT count(*) FROM store_entitlement
                    WHERE user_id = '$userId' AND store = 'GOOGLE' AND revoked_at IS NOT NULL
                """.trimIndent()))

                assertEquals(1, count("""
                    SELECT count(*) FROM payment
                    WHERE user_id = '$userId' AND provider = 'GOOGLE' AND refunded_at IS NOT NULL
                """.trimIndent()))

                if (hasApplePurchase) {
                    assertEquals(1, count("""
                        SELECT count(*) FROM store_entitlement
                        WHERE user_id = '$userId' AND store = 'APPLE' AND revoked_at IS NULL
                    """.trimIndent()))
                    assertEquals(1, count("""
                        SELECT count(*) FROM payment
                        WHERE user_id = '$userId' AND provider = 'APPLE' AND refunded_at IS NULL
                    """.trimIndent()))
                }
            }
        } finally {
            withTransaction {
                val tx = TransactionManager.current()
                tx.exec("DELETE FROM store_purchase_revocation WHERE store = 'GOOGLE' AND store_transaction_id = '$googleToken'")
                tx.exec("DELETE FROM store_entitlement WHERE user_id = '$userId'")
                tx.exec("DELETE FROM payment WHERE user_id = '$userId'")
                tx.exec("""DELETE FROM "user" WHERE id = '$userId'""")
            }
        }
    }
    @Test
    fun `Apple refund of the only purchase removes access`() = runBlocking {
        checkAccessAfterAppleRefund(false)
    }

    @Test
    fun `valid Google purchase keeps access after Apple refund`() = runBlocking {
        checkAccessAfterAppleRefund(true)
    }

    private suspend fun checkAccessAfterAppleRefund(
        hasGooglePurchase: Boolean
    ) {
        val userId = UUID.randomUUID()
        val appleId = "apple-refund-test-$userId"
        val googleToken = "google-test-$userId"

        try {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec("""
                INSERT INTO "user" (id, email, username)
                VALUES ('$userId', '$userId@example.test', '$userId')
            """)

                tx.exec("""
                INSERT INTO store_entitlement
                (id, store, store_transaction_id, user_id, environment)
                VALUES
                ('${UUID.randomUUID()}', 'APPLE', '$appleId',
                '$userId', 'Production')
            """)

                tx.exec("""
                INSERT INTO payment
                (id, user_id, provider, apple_original_transaction_id,
                apple_environment, status)
                VALUES
                ('${UUID.randomUUID()}', '$userId', 'APPLE',
                '$appleId', 'Production', 'SUCCESSFUL')
            """)

                if (hasGooglePurchase) {
                    tx.exec("""
                    INSERT INTO store_entitlement
                    (id, store, store_transaction_id, user_id)
                    VALUES
                    ('${UUID.randomUUID()}', 'GOOGLE',
                    '$googleToken', '$userId')
                """)

                    tx.exec("""
                    INSERT INTO payment
                    (id, user_id, provider, google_purchase_token, status)
                    VALUES
                    ('${UUID.randomUUID()}', '$userId', 'GOOGLE',
                    '$googleToken', 'SUCCESSFUL')
                """)
                }
            }

            assertTrue(service.hasActiveAccess(userId))

            val refundTime = Instant.now()

            service.applyAppleRefund(
                originalTransactionId = appleId,
                environment = "Production",
                refundedAt = refundTime
            )

            service.applyAppleRefund(
                originalTransactionId = appleId,
                environment = "Production",
                refundedAt = refundTime
            )

            assertEquals(
                hasGooglePurchase,
                service.hasActiveAccess(userId)
            )

            withTransaction {
                val tx = TransactionManager.current()

                fun count(sql: String): Int =
                    requireNotNull(tx.exec(sql) { rows ->
                        check(rows.next())
                        rows.getInt(1)
                    })

                assertEquals(1, count("""
                SELECT count(*)
                FROM store_purchase_revocation
                WHERE store = 'APPLE'
                  AND store_transaction_id = '$appleId'
                  AND environment = 'Production'
            """))

                assertEquals(1, count("""
                SELECT count(*)
                FROM store_entitlement
                WHERE user_id = '$userId'
                  AND store = 'APPLE'
                  AND revoked_at IS NOT NULL
            """))

                assertEquals(1, count("""
                SELECT count(*)
                FROM payment
                WHERE user_id = '$userId'
                  AND provider = 'APPLE'
                  AND refunded_at IS NOT NULL
            """))

                if (hasGooglePurchase) {
                    assertEquals(1, count("""
                    SELECT count(*)
                    FROM store_entitlement
                    WHERE user_id = '$userId'
                      AND store = 'GOOGLE'
                      AND revoked_at IS NULL
                """))

                    assertEquals(1, count("""
                    SELECT count(*)
                    FROM payment
                    WHERE user_id = '$userId'
                      AND provider = 'GOOGLE'
                      AND refunded_at IS NULL
                """))
                }
            }
        } finally {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec("""
                DELETE FROM store_purchase_revocation
                WHERE store = 'APPLE'
                  AND store_transaction_id = '$appleId'
            """)

                tx.exec("""
                DELETE FROM store_entitlement
                WHERE user_id = '$userId'
            """)

                tx.exec("""
                DELETE FROM payment
                WHERE user_id = '$userId'
            """)

                tx.exec("""
                DELETE FROM "user"
                WHERE id = '$userId'
            """)
            }
        }
    }
    @Test
    fun `refunded Google purchase cannot be restored`() = runBlocking {
        checkRefundedPurchaseCannotBeRestored(
            store = StoreEntitlementProvider.GOOGLE,
            refundBeforeGrant = false
        )
    }

    @Test
    fun `refunded Apple purchase cannot be restored`() = runBlocking {
        checkRefundedPurchaseCannotBeRestored(
            store = StoreEntitlementProvider.APPLE,
            refundBeforeGrant = false
        )
    }

    @Test
    fun `Google refund before first grant prevents access`() = runBlocking {
        checkRefundedPurchaseCannotBeRestored(
            store = StoreEntitlementProvider.GOOGLE,
            refundBeforeGrant = true
        )
    }

    @Test
    fun `Apple refund before first grant prevents access`() = runBlocking {
        checkRefundedPurchaseCannotBeRestored(
            store = StoreEntitlementProvider.APPLE,
            refundBeforeGrant = true
        )
    }

    private suspend fun checkRefundedPurchaseCannotBeRestored(
        store: StoreEntitlementProvider,
        refundBeforeGrant: Boolean
    ) {
        val userId = UUID.randomUUID()
        val transactionId = "revocation-test-$userId"

        val environment = when (store) {
            StoreEntitlementProvider.GOOGLE -> "GooglePlay"
            StoreEntitlementProvider.APPLE -> "Production"
        }

        try {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec("""
                INSERT INTO "user" (id, email, username)
                VALUES ('$userId', '$userId@example.test', '$userId')
            """)

                if (!refundBeforeGrant) {
                    tx.exec("""
                    INSERT INTO store_entitlement
                    (id, store, store_transaction_id,
                    user_id, environment)
                    VALUES
                    ('${UUID.randomUUID()}', '${store.name}',
                    '$transactionId', '$userId', '$environment')
                """)
                }
            }

            assertEquals(
                !refundBeforeGrant,
                service.hasActiveAccess(userId)
            )

            val refundTime = Instant.now()

            when (store) {
                StoreEntitlementProvider.GOOGLE -> {
                    service.applyGoogleRefund(
                        purchaseToken = transactionId,
                        refundedAt = refundTime
                    )
                }

                StoreEntitlementProvider.APPLE -> {
                    service.applyAppleRefund(
                        originalTransactionId = transactionId,
                        environment = environment,
                        refundedAt = refundTime
                    )
                }
            }

            assertEquals(false, service.hasActiveAccess(userId))

            val result = withTransaction {
                service.grantOrRestoreEntitlement(
                    store = store,
                    storeTransactionId = transactionId,
                    userId = userId,
                    productId = "app_access",
                    environment = environment
                )
            }

            assertEquals("REVOKED", result.name)
            assertEquals(false, service.hasActiveAccess(userId))

            withTransaction {
                val tx = TransactionManager.current()

                val activeCount = requireNotNull(
                    tx.exec("""
                    SELECT count(*)
                    FROM store_entitlement
                    WHERE store = '${store.name}'
                      AND store_transaction_id = '$transactionId'
                      AND revoked_at IS NULL
                """) { rows ->
                        check(rows.next())
                        rows.getInt(1)
                    }
                )

                assertEquals(0, activeCount)
            }

        } finally {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec("""
                DELETE FROM store_purchase_revocation
                WHERE store = '${store.name}'
                  AND store_transaction_id = '$transactionId'
            """)

                tx.exec("""
                DELETE FROM store_entitlement
                WHERE user_id = '$userId'
            """)

                tx.exec("""
                DELETE FROM payment
                WHERE user_id = '$userId'
            """)

                tx.exec("""
                DELETE FROM "user"
                WHERE id = '$userId'
            """)
            }
        }
    }
    @Test
    fun `Apple refund reversal restores access`() = runBlocking {
        checkAppleRefundReversal("NORMAL")
    }

    @Test
    fun `Duplicate Apple refund reversal is harmless`() = runBlocking {
        checkAppleRefundReversal("DUPLICATE")
    }

    @Test
    fun `Delayed Apple refund cannot revoke restored access`() = runBlocking {
        checkAppleRefundReversal("DELAYED_REFUND")
    }

    @Test
    fun `New Apple refund revokes restored access`() = runBlocking {
        checkAppleRefundReversal("NEW_REFUND")
    }

    @Test
    fun `Apple reversal before refund prevents stale revocation`() = runBlocking {
        checkAppleRefundReversal("REVERSED_FIRST")
    }

    @Test
    fun `Sandbox reversal cannot restore Production purchase`() = runBlocking {
        checkAppleRefundReversal("SANDBOX")
    }

    @Test
    fun `Apple reversal supports multiple valid purchases`() = runBlocking {
        checkAppleRefundReversal("MULTIPLE_PURCHASES")
    }

    @Test
    fun `Apple reversal preserves original purchase ownership`() = runBlocking {
        checkAppleRefundReversal("OWNERSHIP")
    }

    private suspend fun checkAppleRefundReversal(
        scenario: String
    ) {
        val userId = UUID.randomUUID()
        val otherUserId = UUID.randomUUID()

        val appleId = "apple-reversal-test-$userId"
        val secondAppleId = "apple-second-test-$userId"

        val refundTime = Instant.now().minusSeconds(120)
        val reversalTime = refundTime.plusSeconds(30)
        val newRefundTime = reversalTime.plusSeconds(30)

        suspend fun insertPurchase(transactionId: String) {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec("""
                INSERT INTO store_entitlement
                    (id, store, store_transaction_id,
                     user_id, environment, product_id)
                VALUES
                    ('${UUID.randomUUID()}', 'APPLE',
                     '$transactionId', '$userId',
                     'Production', 'app_access')
            """)

                tx.exec("""
                INSERT INTO payment
                    (id, user_id, provider,
                     apple_transaction_id,
                     apple_original_transaction_id,
                     apple_environment, status)
                VALUES
                    ('${UUID.randomUUID()}', '$userId',
                     'APPLE', '$transactionId',
                     '$transactionId',
                     'Production', 'SUCCESSFUL')
            """)
            }
        }

        suspend fun assertState(
            refunded: Boolean,
            hasAccess: Boolean = !refunded
        ) {
            assertEquals(
                hasAccess,
                service.hasActiveAccess(userId),
                "User access"
            )

            withTransaction {
                val tx = TransactionManager.current()

                fun count(sql: String): Int =
                    requireNotNull(tx.exec(sql) { rows ->
                        check(rows.next())
                        rows.getInt(1)
                    })

                val entitlementCondition =
                    if (refunded) "IS NOT NULL" else "IS NULL"
                val reversalCondition =
                    if (refunded) "IS NULL" else "IS NOT NULL"
                assertEquals(1, count("""
                SELECT count(*)
                FROM store_entitlement
                WHERE store = 'APPLE'
                  AND store_transaction_id = '$appleId'
                  AND user_id = '$userId'
                  AND environment = 'Production'
                  AND revoked_at $entitlementCondition
            """))

                assertEquals(1, count("""
                SELECT count(*)
                FROM payment
                WHERE provider = 'APPLE'
                  AND apple_original_transaction_id = '$appleId'
                  AND user_id = '$userId'
                  AND apple_environment = 'Production'
                  AND refunded_at $entitlementCondition
            """))

                assertEquals(1, count("""
                SELECT count(*)
                FROM store_purchase_revocation
                WHERE store = 'APPLE'
                  AND store_transaction_id = '$appleId'
                  AND environment = 'Production'
                  AND reversed_at $reversalCondition
            """))
            }
        }

        try {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec("""
                INSERT INTO "user" (id, email, username)
                VALUES
                    ('$userId',
                     '$userId@example.test',
                     '$userId'),
                    ('$otherUserId',
                     '$otherUserId@example.test',
                     '$otherUserId')
            """)
            }

            insertPurchase(appleId)

            assertTrue(service.hasActiveAccess(userId))

            if (scenario == "REVERSED_FIRST") {
                service.applyAppleRefundReversal(
                    originalTransactionId = appleId,
                    environment = "Production",
                    reversedAt = reversalTime
                )

                service.applyAppleRefund(
                    originalTransactionId = appleId,
                    environment = "Production",
                    refundedAt = refundTime
                )

                assertState(refunded = false)

            } else {
                service.applyAppleRefund(
                    originalTransactionId = appleId,
                    environment = "Production",
                    refundedAt = refundTime
                )

                assertState(refunded = true)

                if (scenario == "SANDBOX") {
                    service.applyAppleRefundReversal(
                        originalTransactionId = appleId,
                        environment = "Sandbox",
                        reversedAt = reversalTime
                    )

                    assertState(refunded = true)

                } else {
                    if (scenario == "MULTIPLE_PURCHASES") {
                        insertPurchase(secondAppleId)
                        assertTrue(service.hasActiveAccess(userId))
                    }

                    service.applyAppleRefundReversal(
                        originalTransactionId = appleId,
                        environment = "Production",
                        reversedAt = reversalTime
                    )

                    assertState(refunded = false)

                    when (scenario) {
                        "DUPLICATE" -> {
                            service.applyAppleRefundReversal(
                                originalTransactionId = appleId,
                                environment = "Production",
                                reversedAt = reversalTime
                            )

                            assertState(refunded = false)
                        }

                        "DELAYED_REFUND" -> {
                            service.applyAppleRefund(
                                originalTransactionId = appleId,
                                environment = "Production",
                                refundedAt = refundTime,
                                eventAt = refundTime.plusSeconds(10)
                            )

                            assertState(refunded = false)
                        }

                        "NEW_REFUND" -> {
                            service.applyAppleRefund(
                                originalTransactionId = appleId,
                                environment = "Production",
                                refundedAt = newRefundTime
                            )

                            assertState(refunded = true)
                        }

                        "MULTIPLE_PURCHASES" -> {
                            withTransaction {
                                val tx = TransactionManager.current()

                                val activeCount = requireNotNull(
                                    tx.exec("""
                                    SELECT count(*)
                                    FROM store_entitlement
                                    WHERE user_id = '$userId'
                                      AND store = 'APPLE'
                                      AND revoked_at IS NULL
                                """) { rows ->
                                        check(rows.next())
                                        rows.getInt(1)
                                    }
                                )

                                assertEquals(2, activeCount)
                            }

                            service.applyAppleRefund(
                                originalTransactionId = appleId,
                                environment = "Production",
                                refundedAt = newRefundTime
                            )

                            assertState(
                                refunded = true,
                                hasAccess = true
                            )
                        }

                        "OWNERSHIP" -> {
                            val result = withTransaction {
                                service.grantOrRestoreEntitlement(
                                    store = StoreEntitlementProvider.APPLE,
                                    storeTransactionId = appleId,
                                    userId = otherUserId,
                                    productId = "app_access",
                                    environment = "Production"
                                )
                            }

                            assertEquals("CONFLICT", result.name)

                            assertEquals(
                                false,
                                service.hasActiveAccess(otherUserId)
                            )

                            assertState(refunded = false)
                        }
                    }
                }
            }

        } finally {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec("""
                DELETE FROM store_purchase_revocation
                WHERE store = 'APPLE'
                  AND store_transaction_id IN
                      ('$appleId', '$secondAppleId')
            """)

                tx.exec("""
                DELETE FROM store_entitlement
                WHERE user_id IN ('$userId', '$otherUserId')
            """)

                tx.exec("""
                DELETE FROM payment
                WHERE user_id IN ('$userId', '$otherUserId')
            """)

                tx.exec("""
                DELETE FROM "user"
                WHERE id IN ('$userId', '$otherUserId')
            """)
            }
        }
    }
}