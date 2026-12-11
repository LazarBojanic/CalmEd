package com.calmed.calmedbackend

import com.calmed.calmedbackend.config.GooglePlayConfig
import com.calmed.calmedbackend.payment.google.GooglePubSubEnvelope
import com.calmed.calmedbackend.payment.google.GooglePubSubMessage
import com.calmed.calmedbackend.payment.google.decodeNotification
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class GoogleRtdnNotificationTest {

    private val config = GooglePlayConfig(
        packageName = "com.calmed.calmedtics",
        serviceAccountJson = "",
        productId = "app_access",
        devFallbackEnabled = false,
        rtdnSubscription = "projects/test-project/subscriptions/calmed-test"
    )

    @Test
    fun `full refund of a one-time purchase qualifies for verification`() {
        assertTrue(decodeRefund(productType = 2, refundType = 1).isFullOneTimeRefund)
    }

    @Test
    fun `partial refund of a one-time purchase does not qualify`() {
        assertFalse(decodeRefund(productType = 2, refundType = 2).isFullOneTimeRefund)
    }

    @Test
    fun `subscription refund does not qualify as a one-time refund`() {
        assertFalse(decodeRefund(productType = 1, refundType = 1).isFullOneTimeRefund)
    }

    private fun decodeRefund(productType: Int, refundType: Int) =
        requireNotNull(
            envelopeFor(productType, refundType)
                .decodeNotification(config)
                .voidedPurchaseNotification
        )

    private fun envelopeFor(productType: Int, refundType: Int): GooglePubSubEnvelope {
        val json = """
            {
              "version": "1.0",
              "packageName": "com.calmed.calmedtics",
              "eventTimeMillis": "1700000000000",
              "voidedPurchaseNotification": {
                "purchaseToken": "test-token",
                "orderId": "test-order",
                "productType": $productType,
                "refundType": $refundType
              }
            }
        """.trimIndent()

        return GooglePubSubEnvelope(
            subscription = config.rtdnSubscription,
            message = GooglePubSubMessage(
                messageId = "test-message",
                data = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
            )
        )
    }
}