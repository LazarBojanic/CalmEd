package com.calmed.calmedtics.billing

import kotlinx.coroutines.flow.Flow

interface BillingService {

    val purchaseResults: Flow<PurchaseResult>
    val reportsPendingPurchases: Boolean
        get() = false

    suspend fun connect()

    suspend fun loadProduct(productId: String): Boolean

    suspend fun productPrice(productId: String): String?

    suspend fun purchase(
        productId: String,
        obfuscatedAccountId: String? = null,
        appAccountId: String? = null
    ): List<PurchaseResult>

    suspend fun restoreForVerification(
        manual: Boolean = false
    ): List<PurchaseResult>

    suspend fun completePurchase(purchaseToken: String)

    fun close()
}