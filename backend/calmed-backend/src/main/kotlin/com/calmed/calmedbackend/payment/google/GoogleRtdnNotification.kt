package com.calmed.calmedbackend.payment.google

import kotlinx.serialization.Serializable
import com.calmed.calmedbackend.config.GooglePlayConfig
import kotlinx.serialization.json.Json
import java.util.Base64

@Serializable
internal data class GooglePubSubEnvelope(
    val subscription: String,
    val message: GooglePubSubMessage
)

@Serializable
internal data class GooglePubSubMessage(
    val messageId: String,
    val data: String
)

@Serializable
internal data class GoogleRtdnNotification(
    val packageName: String,
    val eventTimeMillis: String,
    val voidedPurchaseNotification: GoogleVoidedPurchaseNotification? = null
)

@Serializable
internal data class GoogleVoidedPurchaseNotification(
    val purchaseToken: String,
    val orderId: String,
    val productType: Int,
    val refundType: Int
) {
    val isFullOneTimeRefund: Boolean
        get() = productType == ONE_TIME_PRODUCT && refundType == FULL_REFUND

    private companion object {
        const val ONE_TIME_PRODUCT = 2
        const val FULL_REFUND = 1
    }
}
private val googleRtdnJson = Json {
    ignoreUnknownKeys = true
}

internal fun GooglePubSubEnvelope.decodeNotification(
    config: GooglePlayConfig
): GoogleRtdnNotification {
    require(config.rtdnSubscription.isNotBlank() &&
            subscription == config.rtdnSubscription
    ) {
        "Unexpected Pub/Sub subscription"
    }

    require(message.messageId.isNotBlank() && message.data.isNotBlank()) {
        "Incomplete Pub/Sub message"
    }

    val decoded = Base64.getDecoder().decode(message.data)
    val notification = googleRtdnJson.decodeFromString<GoogleRtdnNotification>(
        decoded.decodeToString(throwOnInvalidSequence = true)
    )

    require(config.packageName.isNotBlank() &&
            notification.packageName == config.packageName
    ) {
        "Unexpected Google Play package"
    }

    notification.voidedPurchaseNotification?.let { purchase ->
        require(purchase.purchaseToken.isNotBlank() && purchase.orderId.isNotBlank()) {
            "Incomplete Google Play voided purchase"
        }
    }

    return notification
}