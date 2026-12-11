package com.calmed.calmedbackend

import com.calmed.calmedbackend.payment.google.GooglePlayDeveloperApi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.spyk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException

class GoogleRefundFallbackTest {

    companion object {
        private const val PACKAGE_NAME = "com.calmed.calmedtics"
        private const val PURCHASE_TOKEN = "test-purchase-token"
        private const val ORDER_ID = "test-order-id"
        private const val PRODUCT_ID = "app_access"
    }

    private val api = spyk(
        GooglePlayDeveloperApi("test-service-account")
    )

    private suspend fun confirm(): Boolean =
        api.confirmsRefundedOrCancelledPurchase(
            packageName = PACKAGE_NAME,
            purchaseToken = PURCHASE_TOKEN,
            expectedOrderId = ORDER_ID,
            expectedProductId = PRODUCT_ID
        )

    private fun mockOrder(refunded: Boolean) {
        coEvery {
            api.confirmsRefundedOrder(
                PACKAGE_NAME,
                PURCHASE_TOKEN,
                ORDER_ID,
                PRODUCT_ID
            )
        } returns refunded
    }

    private fun mockPurchase(cancelled: Boolean) {
        coEvery {
            api.confirmsCancelledPurchase(
                PACKAGE_NAME,
                PURCHASE_TOKEN,
                ORDER_ID,
                PRODUCT_ID
            )
        } returns cancelled
    }

    private fun mockOrderFailure() {
        coEvery {
            api.confirmsRefundedOrder(
                PACKAGE_NAME,
                PURCHASE_TOKEN,
                ORDER_ID,
                PRODUCT_ID
            )
        } throws IOException("Orders API unavailable")
    }

    @Test
    fun `Refunded order does not require second API call`() =
        runBlocking {
            mockOrder(true)
            mockPurchase(false)

            assertTrue(confirm())

            coVerify(exactly = 0) {
                api.confirmsCancelledPurchase(
                    any(), any(), any(), any()
                )
            }
        }

    @Test
    fun `Cancelled purchase confirms refund`() =
        runBlocking {
            mockOrder(false)
            mockPurchase(true)

            assertTrue(confirm())
        }

    @Test
    fun `Valid purchase is not treated as refunded`() =
        runBlocking {
            mockOrder(false)
            mockPurchase(false)

            assertFalse(confirm())
        }

    @Test
    fun `Unavailable Orders API falls back to purchase API`() =
        runBlocking {
            mockOrderFailure()
            mockPurchase(true)

            assertTrue(confirm())

            coVerify(exactly = 1) {
                api.confirmsCancelledPurchase(
                    PACKAGE_NAME,
                    PURCHASE_TOKEN,
                    ORDER_ID,
                    PRODUCT_ID
                )
            }
        }

    @Test
    fun `Unavailable Orders API cannot confirm active purchase`() {
        mockOrderFailure()
        mockPurchase(false)

        assertThrows(IOException::class.java) {
            runBlocking {
                confirm()
            }
        }
    }

    @Test
    fun `Both unavailable APIs produce verification failure`() {
        mockOrderFailure()

        coEvery {
            api.confirmsCancelledPurchase(
                PACKAGE_NAME,
                PURCHASE_TOKEN,
                ORDER_ID,
                PRODUCT_ID
            )
        } throws IOException("Purchase API unavailable")

        assertThrows(IOException::class.java) {
            runBlocking {
                confirm()
            }
        }

        coVerify(exactly = 1) {
            api.confirmsCancelledPurchase(
                PACKAGE_NAME,
                PURCHASE_TOKEN,
                ORDER_ID,
                PRODUCT_ID
            )
        }
    }

    @Test
    fun `Coroutine cancellation does not trigger fallback`() {
        coEvery {
            api.confirmsRefundedOrder(
                PACKAGE_NAME,
                PURCHASE_TOKEN,
                ORDER_ID,
                PRODUCT_ID
            )
        } throws CancellationException("Test cancellation")

        mockPurchase(true)

        assertThrows(CancellationException::class.java) {
            runBlocking {
                confirm()
            }
        }

        coVerify(exactly = 0) {
            api.confirmsCancelledPurchase(
                any(), any(), any(), any()
            )
        }
    }
}