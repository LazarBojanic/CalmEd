package com.calmed.calmedtics.billing

import com.calmed.calmedtics.model.raw.PaymentProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSUUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class IosBillingService : BillingService {

    private val billingScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _purchaseResults =
        MutableSharedFlow<PurchaseResult>()

    override val purchaseResults =
        _purchaseResults.asSharedFlow()

    private val operationMutex = Mutex()

    private data class PurchaseRequest(
        val id: String,
        val deferred: CompletableDeferred<PurchaseResult> =
            CompletableDeferred()
    )

    private data class RestoreRequest(
        val id: String,
        val results: MutableList<PurchaseResult> =
            mutableListOf(),
        val deferred: CompletableDeferred<List<PurchaseResult>> =
            CompletableDeferred()
    )

    private data class FinishRequest(
        val id: String,
        val deferred: CompletableDeferred<Boolean> =
            CompletableDeferred()
    )

    private var activePurchase: PurchaseRequest? = null
    private var activeRestore: RestoreRequest? = null
    private var activeFinish: FinishRequest? = null

    private val notificationCenter =
        NSNotificationCenter.defaultCenter

    private fun parseSuccess(
        notification: NSNotification?
    ): PurchaseResult.Success? {

        val info = notification?.userInfo

        val transactionId =
            info?.get("transactionId") as? String

        val productId =
            info?.get("productId") as? String

        val accountId =
            info?.get("appAccountId") as? String

        if (transactionId.isNullOrBlank() ||
            productId != BillingProducts.APP_ACCESS
        ) {
            return null
        }

        return PurchaseResult.Success(
            paymentProvider = PaymentProvider.APPLE,
            appleTransactionId = transactionId,
            productId = productId,
            appAccountId = accountId
        )
    }

    private val transactionObserver =
        notificationCenter.addObserverForName(
            name = "OnApplePurchaseSuccess",
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification ->

            val result = parseSuccess(notification)

            if (result != null) {
                billingScope.launch {
                    _purchaseResults.emit(result)
                }
            }
        }

    private val purchaseObserver =
        notificationCenter.addObserverForName(
            name = "OnApplePurchaseResult",
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification ->

            val info = notification?.userInfo

            val requestId =
                info?.get("requestId") as? String

            val status =
                info?.get("status") as? String

            val result = when (status) {

                "success" ->
                    parseSuccess(notification)
                        ?: PurchaseResult.Failure()

                "cancelled" ->
                    PurchaseResult.Cancelled

                "pending" ->
                    PurchaseResult.Pending
                "uncertain" -> PurchaseResult.Uncertain
                "busy" ->
                    PurchaseResult.Busy

                else ->
                    PurchaseResult.Failure()
            }

            val request = activePurchase

            if (request != null &&
                request.id == requestId
            ) {
                request.deferred.complete(result)

            } else if (result is PurchaseResult.Success) {

                billingScope.launch {
                    _purchaseResults.emit(result)
                }
            }
        }

    private val restorePurchaseObserver =
        notificationCenter.addObserverForName(
            name = "OnAppleRestorePurchase",
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification ->

            val requestId =
                notification?.userInfo?.get("requestId") as? String

            val request = activeRestore

            if (request != null &&
                request.id == requestId
            ) {
                request.results.add(
                    parseSuccess(notification)
                        ?: PurchaseResult.RestoreFailed
                )
            }
        }

    private val restoreCompleteObserver =
        notificationCenter.addObserverForName(
            name = "OnAppleRestoreComplete",
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification ->

            val info = notification?.userInfo

            val requestId =
                info?.get("requestId") as? String

            val status =
                info?.get("status") as? String

            val request = activeRestore

            if (request != null &&
                request.id == requestId
            ) {

                val results = request.results.toMutableList()

                when (status) {

                    "success" -> {
                        if (results.isEmpty()) {
                            results.add(
                                PurchaseResult.NothingToRestore
                            )
                        }
                    }

                    "cancelled" ->
                        results.add(PurchaseResult.Cancelled)

                    "busy" ->
                        results.add(PurchaseResult.Busy)

                    else ->
                        results.add(PurchaseResult.RestoreFailed)
                }

                request.deferred.complete(results)
            }
        }

    private val finishObserver =
        notificationCenter.addObserverForName(
            name = "OnAppleFinishResult",
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification ->

            val info = notification?.userInfo

            val requestId =
                info?.get("requestId") as? String

            val status =
                info?.get("status") as? String

            val request = activeFinish

            if (request != null &&
                request.id == requestId
            ) {
                request.deferred.complete(
                    status == "success"
                )
            }
        }

    override suspend fun connect() {
        // StoreKit does not require a BillingClient connection.
    }

    override suspend fun purchase(
        productId: String,
        obfuscatedAccountId: String?,
        appAccountId: String?
    ): List<PurchaseResult> =
        withContext(Dispatchers.Main.immediate) {

            if (!operationMutex.tryLock()) {
                return@withContext listOf(PurchaseResult.Busy)
            }

            val request = PurchaseRequest(
                id = NSUUID().UUIDString
            )

            activePurchase = request

            try {

                notificationCenter.postNotificationName(
                    aName = "TriggerApplePurchase",
                    `object` = null,
                    userInfo = mapOf(
                        "requestId" to request.id,
                        "productId" to productId,
                        "appAccountId" to (appAccountId ?: "")
                    )
                )

                val result = withTimeoutOrNull(5.minutes) {
                    request.deferred.await()
                } ?: PurchaseResult.Uncertain

                listOf(result)

            } finally {

                activePurchase = null
                operationMutex.unlock()
            }
        }

    override suspend fun restoreForVerification(
        manual: Boolean
    ): List<PurchaseResult> =
        withContext(Dispatchers.Main.immediate) {

            if (!operationMutex.tryLock()) {
                return@withContext listOf(PurchaseResult.Busy)
            }

            val request = RestoreRequest(
                id = NSUUID().UUIDString
            )

            activeRestore = request

            try {

                notificationCenter.postNotificationName(
                    aName = "TriggerAppleRestore",
                    `object` = null,
                    userInfo = mapOf(
                        "requestId" to request.id,
                        "manual" to manual.toString()
                    )
                )

                withTimeoutOrNull(60.seconds) {
                    request.deferred.await()
                } ?: (
                        request.results.toList() +
                                PurchaseResult.RestoreFailed
                        )

            } finally {

                activeRestore = null
                operationMutex.unlock()
            }
        }

    override suspend fun completePurchase(
        purchaseToken: String
    ) = withContext(Dispatchers.Main.immediate) {

        require(purchaseToken.isNotBlank())

        if (!operationMutex.tryLock()) {
            throw IllegalStateException(
                "Another billing operation is active."
            )
        }

        val request = FinishRequest(
            id = NSUUID().UUIDString
        )

        activeFinish = request

        try {

            notificationCenter.postNotificationName(
                aName = "TriggerAppleFinish",
                `object` = null,
                userInfo = mapOf(
                    "requestId" to request.id,
                    "transactionId" to purchaseToken
                )
            )

            val finished = withTimeoutOrNull(30.seconds) {
                request.deferred.await()
            }

            if (finished != true) {
                throw IllegalStateException(
                    "StoreKit transaction finish could not be confirmed."
                )
            }

        } finally {

            activeFinish = null
            operationMutex.unlock()
        }
    }

    override suspend fun loadProduct(
        productId: String
    ): Boolean = true

    override suspend fun productPrice(
        productId: String
    ): String? = null

    override fun close() {

        notificationCenter.removeObserver(transactionObserver)
        notificationCenter.removeObserver(purchaseObserver)
        notificationCenter.removeObserver(restorePurchaseObserver)
        notificationCenter.removeObserver(restoreCompleteObserver)
        notificationCenter.removeObserver(finishObserver)

        activePurchase?.deferred?.cancel()
        activeRestore?.deferred?.cancel()
        activeFinish?.deferred?.cancel()

        billingScope.cancel()
    }
}