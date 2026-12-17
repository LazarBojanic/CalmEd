package com.calmed.calmedtics.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.calmed.calmedtics.model.raw.PaymentProvider
import com.calmed.calmedtics.logging.AppLog
import com.calmed.calmedtics.logging.LogTags
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.minutes

class AndroidBillingService(
    context: Context,
    private val activityProvider: () -> Activity?
) : BillingService, PurchasesUpdatedListener {

    private val log = AppLog(LogTags.BILLING)

    override val reportsPendingPurchases: Boolean = true
    private val billingScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _purchaseResults = MutableSharedFlow<PurchaseResult>()

    override val purchaseResults = _purchaseResults.asSharedFlow()

    private val operationMutex = Mutex()

    private var activePurchase:
            CompletableDeferred<List<PurchaseResult>>? = null

    private val billingClient: BillingClient =
        BillingClient.newBuilder(context.applicationContext)
            .setListener(this)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .build()
            )
            .enableAutoServiceReconnection()
            .build()

    private val productCache = mutableMapOf<String, ProductDetails>()
    private val connectionMutex = Mutex()

    override suspend fun connect() {

        if (billingClient.isReady) return

        connectionMutex.withLock {

            if (billingClient.isReady) return@withLock

            val connected = withTimeoutOrNull(20.seconds) {

                suspendCancellableCoroutine<Boolean> { cont ->

                    billingClient.startConnection(
                        object : BillingClientStateListener {

                            override fun onBillingSetupFinished(
                                result: BillingResult
                            ) {

                                if (cont.isActive) {
                                    cont.resume(
                                        result.responseCode ==
                                                BillingClient.BillingResponseCode.OK
                                    )
                                }
                            }

                            override fun onBillingServiceDisconnected() {

                                log.warn("Billing service disconnected.")

                                if (cont.isActive) {
                                    cont.resume(false)
                                }
                            }
                        }
                    )
                }
            }

            if (connected != true) {
                throw IllegalStateException(
                    "Billing service connection unavailable."
                )
            }
        }
    }

    override suspend fun purchase(
        productId: String,
        obfuscatedAccountId: String?,
        appAccountId: String?
    ): List<PurchaseResult> = withContext(Dispatchers.Main.immediate) {

        if (activePurchase != null || !operationMutex.tryLock()) {
            return@withContext listOf(PurchaseResult.Busy)
        }

        try {
            connect()

            val activity = activityProvider()
                ?: throw IllegalStateException(
                    "Cannot launch billing flow without an active Activity."
                )

            val productDetails =
                productCache[productId] ?: fetchProductDetails(productId)
                ?: throw IllegalStateException("Product details not found.")

            val productDetailsParamsBuilder =
                BillingFlowParams.ProductDetailsParams.newBuilder()
                    .setProductDetails(productDetails)

            val offerToken = when (productDetails.productType) {
                BillingClient.ProductType.SUBS ->
                    productDetails.subscriptionOfferDetails
                        ?.firstOrNull()
                        ?.offerToken
                        ?.takeIf { it.isNotBlank() }

                BillingClient.ProductType.INAPP ->
                    productDetails.oneTimePurchaseOfferDetailsList
                        ?.firstOrNull()
                        ?.offerToken
                        ?.takeIf { it.isNotBlank() }
                        ?: productDetails.oneTimePurchaseOfferDetails
                            ?.offerToken
                            ?.takeIf { it.isNotBlank() }

                else -> null
            }

            if (offerToken != null) {
                productDetailsParamsBuilder.setOfferToken(offerToken)
            }

            val flowParamsBuilder = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(
                    listOf(productDetailsParamsBuilder.build())
                )

            if (!obfuscatedAccountId.isNullOrBlank()) {
                flowParamsBuilder.setObfuscatedAccountId(
                    obfuscatedAccountId
                )
            }

            val resultWaiter =
                CompletableDeferred<List<PurchaseResult>>()

            activePurchase = resultWaiter
            billingScope.launch {

                delay(5.minutes)

                if (activePurchase === resultWaiter) {

                    activePurchase = null

                    resultWaiter.complete(
                        listOf(PurchaseResult.Uncertain)
                    )
                }
            }

            val launchResult = try {
                billingClient.launchBillingFlow(
                    activity,
                    flowParamsBuilder.build()
                )
            } catch (e: Exception) {
                activePurchase = null
                throw e
            }

            if (launchResult.responseCode !=
                BillingClient.BillingResponseCode.OK
            ) {
                activePurchase = null

                return@withContext listOf(
                    mapBillingFailure(launchResult)
                )
            }

            try {
                resultWaiter.await()
            } catch (e: CancellationException) {
                resultWaiter.cancel()
                throw e
            }

        } finally {
            operationMutex.unlock()
        }
    }


    override suspend fun restoreForVerification(
        manual: Boolean
    ): List<PurchaseResult> =
        withContext(Dispatchers.Main.immediate) {

            if (activePurchase != null ||
                !operationMutex.tryLock()
            ) {
                return@withContext listOf(PurchaseResult.Busy)
            }

            try {
                connect()

                val inAppPurchases =
                    queryOwnedPurchases(BillingClient.ProductType.INAPP)

                val subPurchases =
                    queryOwnedPurchases(BillingClient.ProductType.SUBS)

                val restored =
                    (inAppPurchases.orEmpty() + subPurchases.orEmpty())
                        .distinctBy { it.purchaseToken }

                val results = restored
                    .mapNotNull(::toPurchaseResult)
                    .toMutableList<PurchaseResult>()

                if (inAppPurchases == null ||
                    subPurchases == null
                ) {
                    results.add(PurchaseResult.RestoreFailed)
                }

                if (results.isEmpty()) {
                    results.add(PurchaseResult.NothingToRestore)
                }

                results

            } finally {
                operationMutex.unlock()
            }
        }
    override fun close() {
        if (billingClient.isReady) {
            billingClient.endConnection()
        }
    }
    override fun onPurchasesUpdated(
        result: BillingResult,
        purchases: MutableList<Purchase>?
    ) {
        billingScope.launch {

            val results = if (
                result.responseCode ==
                BillingClient.BillingResponseCode.OK
            ) {
                purchases.orEmpty()
                    .mapNotNull(::toPurchaseResult)
                    .ifEmpty {
                        listOf(PurchaseResult.Failure())
                    }
            } else {
                listOf(mapBillingFailure(result))
            }

            val waiter = activePurchase
            activePurchase = null

            if (waiter == null || !waiter.complete(results)) {

                for (purchaseResult in results) {

                    if (purchaseResult is PurchaseResult.Success ||
                        purchaseResult is PurchaseResult.Pending
                    ) {
                        _purchaseResults.emit(purchaseResult)
                    }
                }
            }
        }
    }

    private fun mapBillingFailure(
        result: BillingResult
    ): PurchaseResult {
        return when (result.responseCode) {

            BillingClient.BillingResponseCode.USER_CANCELED ->
                PurchaseResult.Cancelled

            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED ->
                PurchaseResult.AlreadyOwned

            else -> {
                log.error(
                    "Billing error: ${result.responseCode}"
                )
                PurchaseResult.Failure()
            }
        }
    }

    override suspend fun loadProduct(productId: String): Boolean {
        connect()
        return fetchProductDetails(productId) != null
    }

    override suspend fun productPrice(productId: String): String? {
        connect()
        val details = productCache[productId] ?: fetchProductDetails(productId) ?: return null
        return when (details.productType) {
            BillingClient.ProductType.SUBS ->
                details.subscriptionOfferDetails
                    ?.firstOrNull()
                    ?.pricingPhases
                    ?.pricingPhaseList
                    ?.firstOrNull()
                    ?.formattedPrice
            else ->
                details.oneTimePurchaseOfferDetails?.formattedPrice
                    ?: details.oneTimePurchaseOfferDetailsList?.firstOrNull()?.formattedPrice
        }
    }

    private suspend fun fetchProductDetails(
        productId: String
    ): ProductDetails? {

        log.debug("Fetching product details for: $productId")

        suspend fun tryQuery(type: String): ProductDetails? {

            val query = QueryProductDetailsParams.newBuilder()
                .setProductList(
                    listOf(
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(productId)
                            .setProductType(type)
                            .build()
                    )
                )
                .build()

            return withTimeoutOrNull(20.seconds) {

                suspendCancellableCoroutine<ProductDetails?> { cont ->

                    billingClient.queryProductDetailsAsync(query) { result, productDetailsResult ->

                        if (result.responseCode !=
                            BillingClient.BillingResponseCode.OK
                        ) {
                            if (cont.isActive) {
                                cont.resume(null)
                            }

                            return@queryProductDetailsAsync
                        }

                        val found =
                            productDetailsResult.productDetailsList
                                .firstOrNull {
                                    it.productId == productId
                                }

                        if (cont.isActive) {
                            cont.resume(found)
                        }
                    }
                }
            }
        }

        var found = tryQuery(BillingClient.ProductType.INAPP)

        if (found == null) {
            log.debug("Product not found as INAPP, trying SUBS.")
            found = tryQuery(BillingClient.ProductType.SUBS)
        }

        if (found != null) {
            productCache[productId] = found
        } else {
            log.warn("Product not found in any category.")
        }

        return found
    }

    private suspend fun queryOwnedPurchases(
        productType: String
    ): List<Purchase>? {

        val params = QueryPurchasesParams.newBuilder()
            .setProductType(productType)
            .build()

        return withTimeoutOrNull(20.seconds) {

            suspendCancellableCoroutine<List<Purchase>?> { cont ->

                billingClient.queryPurchasesAsync(params) { result, purchases ->

                    if (result.responseCode ==
                        BillingClient.BillingResponseCode.OK
                    ) {
                        if (cont.isActive) {
                            cont.resume(purchases)
                        }
                    } else {
                        log.warn(
                            "Query owned purchases failed: ${result.responseCode}"
                        )

                        if (cont.isActive) {
                            cont.resume(null)
                        }
                    }
                }
            }
        }
    }


    private fun toPurchaseResult(
        purchase: Purchase
    ): PurchaseResult? {

        if (BillingProducts.APP_ACCESS !in purchase.products) {
            return null
        }

        return when (purchase.purchaseState) {

            Purchase.PurchaseState.PENDING ->
                PurchaseResult.Pending

            Purchase.PurchaseState.PURCHASED ->
                PurchaseResult.Success(
                    paymentProvider = PaymentProvider.GOOGLE,
                    googleOrderId = purchase.orderId,
                    googlePurchaseToken = purchase.purchaseToken,
                    purchaseData = purchase.originalJson,
                    signature = purchase.signature,
                    productId = BillingProducts.APP_ACCESS
                )

            else ->
                PurchaseResult.Failure()
        }
    }

    override suspend fun completePurchase(
        purchaseToken: String
    ) {
        require(purchaseToken.isNotBlank())

        connect()

        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchaseToken)
            .build()

        val result = withTimeoutOrNull(20.seconds) {

            suspendCancellableCoroutine<BillingResult> { cont ->

                billingClient.acknowledgePurchase(params) { billingResult ->

                    if (cont.isActive) {
                        cont.resume(billingResult)
                    }
                }
            }
        }

        if (result?.responseCode ==
            BillingClient.BillingResponseCode.OK
        ) {
            log.debug(
                "Purchase acknowledged after server verification."
            )
            return
        }

        val alreadyAcknowledged =
            queryOwnedPurchases(BillingClient.ProductType.INAPP)
                .orEmpty()
                .any {
                    it.purchaseToken == purchaseToken &&
                            it.isAcknowledged
                } ||
                    queryOwnedPurchases(BillingClient.ProductType.SUBS)
                        .orEmpty()
                        .any {
                            it.purchaseToken == purchaseToken &&
                                    it.isAcknowledged
                        }

        if (alreadyAcknowledged) {
            return
        }

        throw IllegalStateException(
            "Purchase acknowledgment could not be confirmed."
        )
    }
}
