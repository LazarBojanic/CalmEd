package com.calmed.calmedbackend

import com.calmed.calmedbackend.config.AppleConfig
import com.calmed.calmedbackend.config.GooglePlayConfig
import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.raw.payment.Payment
import com.calmed.calmedbackend.model.raw.payment.PaymentProvider
import com.calmed.calmedbackend.model.raw.payment.PaymentStatus
import com.calmed.calmedbackend.model.raw.storeentitlement.StoreEntitlementProvider
import com.calmed.calmedbackend.payment.apple.AppStoreServerApi
import com.calmed.calmedbackend.payment.apple.VerifiedAppleTransaction
import com.calmed.calmedbackend.payment.google.GooglePlayDeveloperApi
import com.calmed.calmedbackend.repository.implementation.PaymentRepository
import com.calmed.calmedbackend.repository.implementation.StoreEntitlementRepository
import com.calmed.calmedbackend.repository.implementation.StorePurchaseRevocationRepository
import com.calmed.calmedbackend.service.implementation.PaymentService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class StoreRefundSyncTest {

    companion object {
        private const val PRODUCT_ID = "app_access"
        private const val PACKAGE_NAME = "com.calmed.calmedtics"
        private const val BUNDLE_ID = "com.calmed.calmedtics"

        @JvmStatic
        @BeforeAll
        fun connectToTestDatabase() {
            AppleAuthNonceServiceTest.setupDatabase()
        }
    }

    private val googleApi = mockk<GooglePlayDeveloperApi>()
    private val appleApi = mockk<AppStoreServerApi>()

    private val googleConfig = mockk<GooglePlayConfig>(relaxed = true) {
        every { packageName } returns PACKAGE_NAME
        every { productId } returns PRODUCT_ID
    }

    private val appleConfig = mockk<AppleConfig>(relaxed = true) {
        every { iosBundleId } returns BUNDLE_ID
        every { productId } returns PRODUCT_ID
    }

    private val paymentRepository = PaymentRepository()

    private val service = PaymentService(
        userService = mockk(),
        paymentRepository = paymentRepository,
        storeEntitlementRepository = StoreEntitlementRepository(),
        stripeConfig = mockk(relaxed = true),
        paypalConfig = mockk(relaxed = true),
        googlePlayConfig = googleConfig,
        appleConfig = appleConfig,
        storePurchaseRevocationRepository =
            StorePurchaseRevocationRepository(),
        googlePlayDeveloperApi = googleApi,
        appStoreServerApi = appleApi
    )

    @Test
    fun `Google refunded order removes access`() = runBlocking {
        withTestPurchase(PaymentProvider.GOOGLE) { payment ->

            mockGoogle(payment, refunded = true, cancelled = false)

            service.syncStoreRefunds()

            assertPurchaseState(payment, refunded = true)
        }
    }

    @Test
    fun `Google cancelled purchase removes access`() = runBlocking {
        withTestPurchase(PaymentProvider.GOOGLE) { payment ->

            mockGoogle(payment, refunded = false, cancelled = true)

            service.syncStoreRefunds()

            assertPurchaseState(payment, refunded = true)
        }
    }

    @Test
    fun `Apple revoked transaction removes access`() = runBlocking {
        withTestPurchase(PaymentProvider.APPLE) { payment ->

            mockApple(payment, revoked = true)

            service.syncStoreRefunds()

            assertPurchaseState(payment, refunded = true)
        }
    }

    @Test
    fun `Valid purchases retain access`() = runBlocking {
        withTestPurchase(PaymentProvider.GOOGLE) { googlePayment ->
            withTestPurchase(PaymentProvider.APPLE) { applePayment ->

                mockGoogle(
                    googlePayment,
                    refunded = false,
                    cancelled = false
                )

                mockApple(applePayment, revoked = false)

                service.syncStoreRefunds()

                assertPurchaseState(googlePayment, refunded = false)
                assertPurchaseState(applePayment, refunded = false)
            }
        }
    }

    @Test
    fun `Unavailable external APIs do not remove access`() = runBlocking {
        withTestPurchase(PaymentProvider.GOOGLE) { googlePayment ->
            withTestPurchase(PaymentProvider.APPLE) { applePayment ->

                coEvery {
                    googleApi.confirmsRefundedOrCancelledPurchase(
                        PACKAGE_NAME,
                        googlePayment.googlePurchaseToken!!,
                        googlePayment.googleOrderId!!,
                        PRODUCT_ID
                    )
                } throws IOException("Simulated Google API failure")

                coEvery {
                    appleApi.getVerifiedTransaction(
                        applePayment.appleTransactionId!!
                    )
                } throws IOException("Simulated Apple API failure")

                service.syncStoreRefunds()

                assertPurchaseState(googlePayment, refunded = false)
                assertPurchaseState(applePayment, refunded = false)
            }
        }
    }

    @Test
    fun `Failure of one purchase does not prevent other refunds`() =
        runBlocking {
            withTestPurchase(PaymentProvider.GOOGLE) { firstPayment ->
                withTestPurchase(PaymentProvider.GOOGLE) { secondPayment ->

                    coEvery {
                        googleApi.confirmsRefundedOrCancelledPurchase(
                            PACKAGE_NAME,
                            firstPayment.googlePurchaseToken!!,
                            firstPayment.googleOrderId!!,
                            PRODUCT_ID
                        )
                    } throws IOException("Simulated API failure")

                    mockGoogle(
                        secondPayment,
                        refunded = true,
                        cancelled = false
                    )

                    service.syncStoreRefunds()

                    assertPurchaseState(firstPayment, refunded = false)
                    assertPurchaseState(secondPayment, refunded = true)
                }
            }
        }

    @Test
    fun `Apple Sandbox response cannot revoke Production purchase`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                mockApple(
                    payment = payment,
                    revoked = true,
                    environment = "Sandbox"
                )

                service.syncStoreRefunds()

                assertPurchaseState(payment, refunded = false)
            }
        }

    private fun mockGoogle(
        payment: Payment,
        refunded: Boolean,
        cancelled: Boolean
    ) {
        coEvery {
            googleApi.confirmsRefundedOrCancelledPurchase(
                PACKAGE_NAME,
                payment.googlePurchaseToken!!,
                payment.googleOrderId!!,
                PRODUCT_ID
            )
        } returns (refunded || cancelled)
    }
    private fun mockApple(
        payment: Payment,
        revoked: Boolean,
        environment: String = "Production",
        signedDate: Long? = null
    ) {
        coEvery {
            appleApi.getVerifiedTransaction(
                payment.appleTransactionId!!
            )
        } returns VerifiedAppleTransaction(
            transactionId = payment.appleTransactionId!!,
            originalTransactionId =
                payment.appleOriginalTransactionId!!,
            bundleId = BUNDLE_ID,
            productId = PRODUCT_ID,
            type = "Non-Consumable",
            environment = environment,
            revocationDate = if (revoked) {
                Instant.now().toEpochMilli()
            } else {
                null
            },
            signedDate = signedDate
        )
    }

    private suspend fun assertPurchaseState(
        payment: Payment,
        refunded: Boolean
    ) {
        val saved = withTransaction {
            requireNotNull(
                paymentRepository.findById(payment.id)
            )
        }

        assertEquals(
            refunded,
            saved.refundedAt != null,
            "Payment refund status"
        )

        assertEquals(
            !refunded,
            service.hasActiveAccess(payment.userId!!),
            "User access status"
        )

        withTransaction {
            val tx = TransactionManager.current()

            val revokedCount = requireNotNull(
                tx.exec(
                    """
                    SELECT count(*)
                    FROM store_entitlement
                    WHERE user_id = '${payment.userId}'
                      AND revoked_at IS NOT NULL
                    """.trimIndent()
                ) { rows ->
                    check(rows.next())
                    rows.getInt(1)
                }
            )

            assertEquals(
                if (refunded) 1 else 0,
                revokedCount,
                "Entitlement revocation status"
            )
        }
    }

    private suspend fun withTestPurchase(
        provider: PaymentProvider,
        block: suspend (Payment) -> Unit
    ) {
        val userId = UUID.randomUUID()
        val transactionId = "sync-test-$userId"

        val payment = Payment.createNew(
            userId = userId,
            provider = provider,
            googlePurchaseToken = if (
                provider == PaymentProvider.GOOGLE
            ) transactionId else null,
            googleOrderId = if (
                provider == PaymentProvider.GOOGLE
            ) "order-$userId" else null,
            appleTransactionId = if (
                provider == PaymentProvider.APPLE
            ) transactionId else null,
            appleOriginalTransactionId = if (
                provider == PaymentProvider.APPLE
            ) transactionId else null,
            appleEnvironment = if (
                provider == PaymentProvider.APPLE
            ) "Production" else null,
            status = PaymentStatus.SUCCESSFUL
        )

        val environment = if (
            provider == PaymentProvider.APPLE
        ) "Production" else "GooglePlay"

        try {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec(
                    """
                    INSERT INTO "user" (id, email, username)
                    VALUES (
                        '$userId',
                        '$userId@example.test',
                        '$userId'
                    )
                    """.trimIndent()
                )

                tx.exec(
                    """
                    INSERT INTO store_entitlement (
                        id,
                        store,
                        store_transaction_id,
                        user_id,
                        product_id,
                        environment
                    )
                    VALUES (
                        '${UUID.randomUUID()}',
                        '${provider.name}',
                        '$transactionId',
                        '$userId',
                        '$PRODUCT_ID',
                        '$environment'
                    )
                    """.trimIndent()
                )

                requireNotNull(
                    paymentRepository.create(payment)
                )
            }

            assertEquals(
                true,
                service.hasActiveAccess(userId),
                "Access before synchronization"
            )

            block(payment)

        } finally {
            withTransaction {
                val tx = TransactionManager.current()

                tx.exec(
                    """
                    DELETE FROM store_purchase_revocation
                    WHERE store_transaction_id = '$transactionId'
                    """.trimIndent()
                )

                tx.exec(
                    """
                    DELETE FROM store_entitlement
                    WHERE user_id = '$userId'
                    """.trimIndent()
                )

                tx.exec(
                    """
                    DELETE FROM payment
                    WHERE user_id = '$userId'
                    """.trimIndent()
                )

                tx.exec(
                    """
                    DELETE FROM "user"
                    WHERE id = '$userId'
                    """.trimIndent()
                )
            }
        }
    }
    @Test
    fun `Apple sync restores access after missed refund reversal notification`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                prepareRefundedApplePurchase(payment)

                mockApple(
                    payment = payment,
                    revoked = false,
                    signedDate = Instant.now().toEpochMilli()
                )

                service.syncStoreRefunds()

                assertPurchaseState(payment, refunded = false)

                service.syncStoreRefunds()

                assertPurchaseState(payment, refunded = false)
            }
        }

    @Test
    fun `Apple sync keeps access revoked when purchase remains refunded`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                prepareRefundedApplePurchase(payment)

                mockApple(
                    payment = payment,
                    revoked = true,
                    signedDate = Instant.now().toEpochMilli()
                )

                service.syncStoreRefunds()

                assertPurchaseState(payment, refunded = true)
            }
        }

    @Test
    fun `Unavailable Apple API cannot restore refunded purchase`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                prepareRefundedApplePurchase(payment)

                coEvery {
                    appleApi.getVerifiedTransaction(
                        payment.appleTransactionId!!
                    )
                } throws IOException("Simulated Apple API failure")

                service.syncStoreRefunds()

                assertPurchaseState(payment, refunded = true)
            }
        }

    @Test
    fun `Apple Sandbox response cannot restore refunded Production purchase`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                prepareRefundedApplePurchase(payment)

                mockApple(
                    payment = payment,
                    revoked = false,
                    environment = "Sandbox",
                    signedDate = Instant.now().toEpochMilli()
                )

                service.syncStoreRefunds()

                assertPurchaseState(payment, refunded = true)
            }
        }

    @Test
    fun `Apple sync cannot restore purchase without valid signed date`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                prepareRefundedApplePurchase(payment)

                for (invalidSignedDate in listOf<Long?>(null, 0L, -1L)) {

                    mockApple(
                        payment = payment,
                        revoked = false,
                        signedDate = invalidSignedDate
                    )

                    service.syncStoreRefunds()

                    assertPurchaseState(payment, refunded = true)
                }
            }
        }

    private suspend fun prepareRefundedApplePurchase(
        payment: Payment
    ) {
        require(payment.provider == PaymentProvider.APPLE)

        service.applyAppleRefund(
            originalTransactionId =
                requireNotNull(payment.appleOriginalTransactionId),
            environment =
                requireNotNull(payment.appleEnvironment),
            refundedAt = Instant.now().minusSeconds(120)
        )

        assertPurchaseState(payment, refunded = true)
    }
    @Test
    fun `Concurrent Google refunds remove access consistently`() =
        runBlocking {
            withTestPurchase(PaymentProvider.GOOGLE) { payment ->

                val refundedAt = Instant.now()

                coroutineScope {
                    (1..5).map {
                        async(Dispatchers.IO) {
                            service.applyGoogleRefund(
                                purchaseToken =
                                    requireNotNull(payment.googlePurchaseToken),
                                refundedAt = refundedAt
                            )
                        }
                    }.awaitAll()
                }

                assertPurchaseState(payment, refunded = true)
            }
        }

    @Test
    fun `Concurrent Apple refunds remove access consistently`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                val refundedAt = Instant.now()

                coroutineScope {
                    (1..5).map {
                        async(Dispatchers.IO) {
                            service.applyAppleRefund(
                                originalTransactionId =
                                    requireNotNull(
                                        payment.appleOriginalTransactionId
                                    ),
                                environment = "Production",
                                refundedAt = refundedAt
                            )
                        }
                    }.awaitAll()
                }

                assertPurchaseState(payment, refunded = true)
            }
        }

    @Test
    fun `Concurrent Apple refund and reversal preserve latest event`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                val transactionId =
                    requireNotNull(payment.appleOriginalTransactionId)

                val refundedAt = Instant.now().minusSeconds(120)
                val reversedAt = refundedAt.plusSeconds(60)

                coroutineScope {
                    val refund = async(Dispatchers.IO) {
                        service.applyAppleRefund(
                            originalTransactionId = transactionId,
                            environment = "Production",
                            refundedAt = refundedAt
                        )
                    }

                    val reversal = async(Dispatchers.IO) {
                        service.applyAppleRefundReversal(
                            originalTransactionId = transactionId,
                            environment = "Production",
                            reversedAt = reversedAt
                        )
                    }

                    awaitAll(refund, reversal)
                }

                assertPurchaseState(payment, refunded = false)
            }
        }
    @Test
    fun `Concurrent Google entitlement grant and refund cannot retain access`() =
        runBlocking {
            withTestPurchase(PaymentProvider.GOOGLE) { payment ->

                val transactionId =
                    requireNotNull(payment.googlePurchaseToken)

                coroutineScope {
                    val grant = async(Dispatchers.IO) {
                        withTransaction {
                            service.grantOrRestoreEntitlement(
                                store = StoreEntitlementProvider.GOOGLE,
                                storeTransactionId = transactionId,
                                userId = requireNotNull(payment.userId),
                                productId = PRODUCT_ID,
                                environment = "GooglePlay"
                            )
                        }
                    }

                    val refund = async(Dispatchers.IO) {
                        service.applyGoogleRefund(
                            purchaseToken = transactionId,
                            refundedAt = Instant.now()
                        )
                    }

                    grant.await()
                    refund.await()
                }

                assertPurchaseState(payment, refunded = true)
            }
        }

    @Test
    fun `Concurrent Apple entitlement grant and refund cannot retain access`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                val transactionId =
                    requireNotNull(payment.appleOriginalTransactionId)

                coroutineScope {
                    val grant = async(Dispatchers.IO) {
                        withTransaction {
                            service.grantOrRestoreEntitlement(
                                store = StoreEntitlementProvider.APPLE,
                                storeTransactionId = transactionId,
                                userId = requireNotNull(payment.userId),
                                productId = PRODUCT_ID,
                                environment = "Production"
                            )
                        }
                    }

                    val refund = async(Dispatchers.IO) {
                        service.applyAppleRefund(
                            originalTransactionId = transactionId,
                            environment = "Production",
                            refundedAt = Instant.now()
                        )
                    }

                    grant.await()
                    refund.await()
                }

                assertPurchaseState(payment, refunded = true)
            }
        }
    @Test
    fun `Apple sync cannot restore access after concurrent new refund`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                prepareRefundedApplePurchase(payment)

                val transactionId =
                    requireNotNull(payment.appleTransactionId)

                val originalTransactionId =
                    requireNotNull(payment.appleOriginalTransactionId)

                coEvery {
                    appleApi.getVerifiedTransaction(transactionId)
                } coAnswers {

                    service.applyAppleRefund(
                        originalTransactionId = originalTransactionId,
                        environment = "Production",
                        refundedAt = Instant.now()
                    )

                    VerifiedAppleTransaction(
                        transactionId = transactionId,
                        originalTransactionId = originalTransactionId,
                        bundleId = "com.calmed.calmedtics",
                        productId = PRODUCT_ID,
                        type = "Non-Consumable",
                        environment = "Production",
                        revocationDate = null,
                        signedDate = Instant.now().plusSeconds(1).toEpochMilli()
                    )
                }

                service.syncStoreRefunds()

                assertPurchaseState(payment, refunded = true)
            }
        }

    @Test
    fun `Apple sync cannot revoke access after concurrent reversal`() =
        runBlocking {
            withTestPurchase(PaymentProvider.APPLE) { payment ->

                prepareRefundedApplePurchase(payment)

                val transactionId =
                    requireNotNull(payment.appleTransactionId)

                val originalTransactionId =
                    requireNotNull(payment.appleOriginalTransactionId)

                coEvery {
                    appleApi.getVerifiedTransaction(transactionId)
                } coAnswers {

                    service.applyAppleRefundReversal(
                        originalTransactionId = originalTransactionId,
                        environment = "Production",
                        reversedAt = Instant.now()
                    )

                    VerifiedAppleTransaction(
                        transactionId = transactionId,
                        originalTransactionId = originalTransactionId,
                        bundleId = "com.calmed.calmedtics",
                        productId = PRODUCT_ID,
                        type = "Non-Consumable",
                        environment = "Production",
                        revocationDate = Instant.now().plusSeconds(1).toEpochMilli(),
                        signedDate = Instant.now().plusSeconds(2).toEpochMilli()
                    )
                }

                service.syncStoreRefunds()

                assertPurchaseState(payment, refunded = false)
            }
        }
}