package com.calmed.calmedbackend

import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.VerifyGoogleReceiptDto
import com.calmed.calmedbackend.payment.google.GooglePlayDeveloperApi
import com.calmed.calmedbackend.repository.specification.IStoreEntitlementRepository
import com.calmed.calmedbackend.service.implementation.PaymentService
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import com.calmed.calmedbackend.model.raw.storeentitlement.StoreEntitlement
import com.calmed.calmedbackend.model.raw.storeentitlement.StoreEntitlementProvider
class GooglePurchaseOwnershipTest {

    @Test
    fun `first claim from another account is rejected without writing entitlement`() {
        val dbUrl = "jdbc:postgresql://127.0.0.1:55432/calmed_nonce_test"
        val dbUser = "nonce_test"

        check(System.getenv("NONCE_TEST_DB_URL") == dbUrl)
        check(System.getenv("NONCE_TEST_DB_USER") == dbUser)

        Database.connect(
            url = dbUrl,
            driver = "org.postgresql.Driver",
            user = dbUser,
            password = requireNotNull(System.getenv("NONCE_TEST_DB_PASSWORD"))
        )

        val requesterId = UUID.randomUUID()
        val product = "calmed.test.access"
        val token = "ownership-test-${UUID.randomUUID()}"
        val packageName = "com.calmed.calmedtics"

        val entitlements = mockk<IStoreEntitlementRepository>()
        coEvery {
            entitlements.findByStoreTransactionId(any(), token)
        } returns null

        mockkConstructor(GooglePlayDeveloperApi::class)
        try {
            every {
                anyConstructed<GooglePlayDeveloperApi>().isConfigured()
            } returns true

            coEvery {
                anyConstructed<GooglePlayDeveloperApi>()
                    .validateProductPurchase(packageName, product, token)
            } returns mockk(relaxed = true) {
                every { purchaseState } returns 0
                every { orderId } returns "test-order"
                every { obfuscatedExternalAccountId } returns "1234567890abcdef"
            }

            val service = PaymentService(
                userService = mockk {
                    coEvery { getById(requesterId) } returns AppResult.Success(
                        mockk {
                            every { email } returns "account-b@example.com"
                            every { isEmailVerified } returns true
                        }
                    )
                },
                paymentRepository = mockk(),
                storePurchaseRevocationRepository = mockk {
                    coEvery { lockTransaction(any(), any()) } returns Unit
                    coEvery { isRevoked(any(), any(), any()) } returns false
                },
                storeEntitlementRepository = entitlements,
                stripeConfig = mockk(relaxed = true),
                paypalConfig = mockk(relaxed = true),
                googlePlayConfig = mockk(relaxed = true) {
                    every { this@mockk.productId } returns product
                    every { this@mockk.packageName } returns packageName
                    every { serviceAccountJson } returns ""
                    every { devFallbackEnabled } returns false
                },
                appleConfig = mockk(relaxed = true)
            )

            val result = runBlocking {
                service.verifyGooglePurchase(
                    requesterId,
                    VerifyGoogleReceiptDto(
                        orderId = "test-order",
                        productId = product,
                        purchaseToken = token,
                        purchaseData = "",
                        signature = ""
                    )
                )
            }

            assertTrue(result is AppResult.Failure, "Expected the first claim to be rejected")
            assertEquals(
                HttpStatusCode.Conflict,
                (result as AppResult.Failure).httpStatusCode
            )

            coVerify(exactly = 1) {
                entitlements.findByStoreTransactionId(any(), token)
            }
            coVerify(exactly = 0) { entitlements.tryCreate(any()) }
            coVerify(exactly = 0) { entitlements.create(any()) }
            coVerify(exactly = 0) { entitlements.update(any()) }
        } finally {
            unmockkConstructor(GooglePlayDeveloperApi::class)
        }
    }
    @Test
    fun `verified owner can restore a detached Google purchase to a recreated account`() {
        val dbUrl = "jdbc:postgresql://127.0.0.1:55432/calmed_nonce_test"
        val dbUser = "nonce_test"

        check(System.getenv("NONCE_TEST_DB_URL") == dbUrl)
        check(System.getenv("NONCE_TEST_DB_USER") == dbUser)

        Database.connect(
            url = dbUrl,
            driver = "org.postgresql.Driver",
            user = dbUser,
            password = requireNotNull(System.getenv("NONCE_TEST_DB_PASSWORD"))
        )

        val deletedUserId = UUID.randomUUID()
        val newUserId = UUID.randomUUID()
        val otherUserId = UUID.randomUUID()
        val ownerEmail = "owner@example.com"
        val ownerAccountId = "b2d25b0df6c6daf9"
        val product = "calmed.test.access"
        val token = "restore-test-${UUID.randomUUID()}"
        val order = "test-order-${UUID.randomUUID()}"
        val appPackage = "com.calmed.calmedtics"

        // Stanje koje ostavlja detachByUserId nakon brisanja starog naloga.
        val detached = StoreEntitlement.createNew(
            store = StoreEntitlementProvider.GOOGLE,
            storeTransactionId = token,
            userId = deletedUserId,
            productId = product,
            obfuscatedAccountId = ownerAccountId,
            environment = null
        ).copy(userId = null)

        var stored = detached
        val entitlements = mockk<IStoreEntitlementRepository>()

        coEvery {
            entitlements.findByStoreTransactionId(StoreEntitlementProvider.GOOGLE, token)
        } answers { stored }

        coEvery { entitlements.update(any()) } answers {
            stored = firstArg<StoreEntitlement>()
            stored
        }

        coEvery { entitlements.findByUserId(newUserId) } answers {
            if (stored.userId == newUserId) listOf(stored) else emptyList()
        }

        mockkConstructor(GooglePlayDeveloperApi::class)
        try {
            every {
                anyConstructed<GooglePlayDeveloperApi>().isConfigured()
            } returns true

            coEvery {
                anyConstructed<GooglePlayDeveloperApi>()
                    .validateProductPurchase(appPackage, product, token)
            } returns mockk(relaxed = true) {
                every { purchaseState } returns 0
                every { orderId } returns order
                every { obfuscatedExternalAccountId } returns ownerAccountId
            }

            val service = PaymentService(
                userService = mockk {
                    coEvery { getById(otherUserId) } returns AppResult.Success(
                        mockk {
                            every { email } returns "other@example.com"
                            every { isEmailVerified } returns true
                        }
                    )
                    coEvery { getById(newUserId) } returns AppResult.Success(
                        mockk {
                            every { email } returns ownerEmail
                            every { isEmailVerified } returns true
                        }
                    )
                },
                paymentRepository = mockk(relaxed = true) {
                    coEvery { findByGoogleOrderId(order) } returns null
                },
                storeEntitlementRepository = entitlements,
                stripeConfig = mockk(relaxed = true),
                paypalConfig = mockk(relaxed = true),
                googlePlayConfig = mockk(relaxed = true) {
                    every { productId } returns product
                    every { packageName } returns appPackage
                    every { serviceAccountJson } returns ""
                    every { devFallbackEnabled } returns false
                },
                appleConfig = mockk(relaxed = true),
                storePurchaseRevocationRepository = mockk {
                    coEvery { lockTransaction(any(), any()) } returns Unit
                    coEvery { isRevoked(any(), any(), any()) } returns false
                },
            )
            val rejected = runBlocking {
                service.verifyGooglePurchase(
                    otherUserId,
                    VerifyGoogleReceiptDto(
                        orderId = order,
                        productId = product,
                        purchaseToken = token,
                        purchaseData = "",
                        signature = ""
                    )
                )
            }

            assertTrue(rejected is AppResult.Failure, "Expected the other account to be rejected")
            assertEquals(HttpStatusCode.Conflict, (rejected as AppResult.Failure).httpStatusCode)
            assertEquals(detached, stored, "Rejected restore must leave the purchase unchanged")

            coVerify(exactly = 0) { entitlements.update(any()) }
            coVerify(exactly = 0) { entitlements.tryCreate(any()) }
            coVerify(exactly = 0) { entitlements.create(any()) }

            val result = runBlocking {
                service.verifyGooglePurchase(
                    newUserId,
                    VerifyGoogleReceiptDto(
                        orderId = order,
                        productId = product,
                        purchaseToken = token,
                        purchaseData = "",
                        signature = ""
                    )
                )
            }

            assertTrue(result is AppResult.Success, "Expected restore to succeed")
            if (result is AppResult.Success) {
                assertTrue(result.data.hasAccess, "The recreated account should have access")
            }

            assertEquals(detached.id, stored.id)
            assertEquals(newUserId, stored.userId)
            assertEquals(ownerAccountId, stored.obfuscatedAccountId)
            assertEquals(token, stored.storeTransactionId)

            coVerify(exactly = 1) { entitlements.update(any()) }
            coVerify(exactly = 0) { entitlements.tryCreate(any()) }
            coVerify(exactly = 0) { entitlements.create(any()) }
        } finally {
            unmockkConstructor(GooglePlayDeveloperApi::class)
        }
    }
}
