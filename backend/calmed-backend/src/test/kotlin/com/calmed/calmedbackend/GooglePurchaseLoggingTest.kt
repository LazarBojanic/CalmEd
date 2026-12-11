package com.calmed.calmedbackend

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.VerifyGoogleReceiptDto
import com.calmed.calmedbackend.service.implementation.PaymentService
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.util.UUID

class GooglePurchaseLoggingTest {

    @Test
    fun `conflicting Google purchase logs a warning without the purchase token`() {
        val dbUrl = "jdbc:postgresql://127.0.0.1:55432/calmed_nonce_test"
        val dbUser = "nonce_test"

        check(System.getenv("NONCE_TEST_DB_URL") == dbUrl)
        check(System.getenv("NONCE_TEST_DB_USER") == dbUser)

        Database.connect(
            url = dbUrl,
            driver = "org.postgresql.Driver",
            user = dbUser,
            password = requireNotNull(System.getenv("NONCE_TEST_DB_PASSWORD")) {
                "Missing local test database password"
            }
        )

        val ownerId = UUID.randomUUID()
        val requesterId = UUID.randomUUID()
        val testToken = "logging-test-${UUID.randomUUID()}"
        val testProduct = "calmed.test.access"

        val service = PaymentService(
            userService = mockk(),
            paymentRepository = mockk(),
            storePurchaseRevocationRepository = mockk {
                coEvery { lockTransaction(any(), any()) } returns Unit
                coEvery { isRevoked(any(), any(), any()) } returns false
            },
            storeEntitlementRepository = mockk {
                coEvery { findByStoreTransactionId(any(), testToken) } returns mockk {
                    every { userId } returns ownerId
                }
            },
            stripeConfig = mockk(relaxed = true),
            paypalConfig = mockk(relaxed = true),
            googlePlayConfig = mockk(relaxed = true) {
                every { productId } returns testProduct
                every { serviceAccountJson } returns ""
                every { devFallbackEnabled } returns true
            },
            appleConfig = mockk(relaxed = true)
        )

        val logger = LoggerFactory.getLogger(PaymentService::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>()
        appender.start()
        logger.addAppender(appender)

        try {
            val result = runBlocking {
                service.verifyGooglePurchase(
                    requesterId,
                    VerifyGoogleReceiptDto(
                        orderId = "test-order",
                        productId = testProduct,
                        purchaseToken = testToken,
                        purchaseData = "",
                        signature = ""
                    )
                )
            }

            assertTrue(result is AppResult.Failure, "Expected a rejected purchase")
            assertEquals(HttpStatusCode.Conflict, (result as AppResult.Failure).httpStatusCode)

            val events = appender.list.toList()
            assertTrue(
                events.any {
                    it.level == Level.WARN &&
                            it.formattedMessage.contains("already linked to another account")
                },
                "Expected a warning for the account conflict"
            )

            for (event in events) {
                assertFalse(
                    event.formattedMessage.contains(testToken),
                    "Purchase token appeared in a PaymentService log message"
                )
                assertNull(
                    event.throwableProxy,
                    "Unexpected exception details in the conflict log path"
                )
            }
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }
}