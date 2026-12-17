package com.calmed.calmedtics.billing

import com.calmed.calmedtics.model.raw.PaymentProvider
import kotlinx.serialization.Serializable

@Serializable
sealed class PurchaseResult {

    @Serializable
    data class Success(
        val paymentProvider: PaymentProvider,
        val appleTransactionId: String? = null,
        val googleOrderId: String? = null,
        val googlePurchaseToken: String? = null,
        val purchaseData: String? = null,
        val signature: String? = null,
        val productId: String,
        val appAccountId: String? = null
    ) : PurchaseResult()

    @Serializable
    data class Failure(
        val message: String = ""
    ) : PurchaseResult()

    @Serializable
    object Cancelled : PurchaseResult()

    @Serializable
    object Pending : PurchaseResult()

    @Serializable
    object AlreadyOwned : PurchaseResult()

    @Serializable
    object RestoreFailed : PurchaseResult()

    @Serializable
    object NothingToRestore : PurchaseResult()
    @Serializable
    object Uncertain : PurchaseResult()
    @Serializable
    object Busy : PurchaseResult()
}