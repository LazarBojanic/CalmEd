package com.calmed.calmedbackend.service.implementation

import com.apple.itunes.storekit.model.Environment
import com.apple.itunes.storekit.model.NotificationTypeV2
import com.calmed.calmedbackend.config.AppleConfig
import com.calmed.calmedbackend.config.GooglePlayConfig
import com.calmed.calmedbackend.config.PayPalConfig
import com.calmed.calmedbackend.config.StripeConfig
import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.*
import com.calmed.calmedbackend.model.dto.response.*
import com.calmed.calmedbackend.model.raw.payment.Payment
import com.calmed.calmedbackend.model.raw.payment.PaymentProvider
import com.calmed.calmedbackend.model.raw.payment.PaymentStatus
import com.calmed.calmedbackend.model.raw.storeentitlement.EntitlementGrantResult
import com.calmed.calmedbackend.model.raw.storeentitlement.StoreEntitlement
import com.calmed.calmedbackend.model.raw.storeentitlement.StoreEntitlementProvider
import com.calmed.calmedbackend.payment.apple.AppStoreServerApi
import com.calmed.calmedbackend.payment.google.GooglePlayDeveloperApi
import com.calmed.calmedbackend.repository.specification.IPaymentRepository
import com.calmed.calmedbackend.repository.specification.IStoreEntitlementRepository
import com.calmed.calmedbackend.service.specification.IPaymentService
import com.calmed.calmedbackend.service.specification.IUserService
import com.stripe.Stripe
import com.stripe.model.checkout.Session
import com.stripe.net.Webhook
import com.stripe.param.checkout.SessionCreateParams
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.Base64
import java.util.UUID
import com.calmed.calmedbackend.repository.specification.IStorePurchaseRevocationRepository
import com.calmed.calmedbackend.payment.google.GoogleRtdnTokenVerifier
import com.calmed.calmedbackend.payment.google.GooglePubSubEnvelope
import com.calmed.calmedbackend.payment.google.decodeNotification

class PaymentService(
    private val userService: IUserService,
    private val paymentRepository: IPaymentRepository,
    private val storeEntitlementRepository: IStoreEntitlementRepository,
    private val stripeConfig: StripeConfig,
    private val paypalConfig: PayPalConfig,
    private val googlePlayConfig: GooglePlayConfig,
    private val appleConfig: AppleConfig,
    private val storePurchaseRevocationRepository: IStorePurchaseRevocationRepository,
    private val googlePlayDeveloperApi: GooglePlayDeveloperApi =
        GooglePlayDeveloperApi(googlePlayConfig.serviceAccountJson),
    private val appStoreServerApi: AppStoreServerApi =
        AppStoreServerApi(
            issuerId = appleConfig.iapIssuerId,
            keyId = appleConfig.iapKeyId,
            privateKeyPem = appleConfig.iapPrivateKeyPem,
            bundleId = appleConfig.iosBundleId,
            appAppleId = appleConfig.appAppleId
        )
) : IPaymentService {
    private val logger = LoggerFactory.getLogger(PaymentService::class.java)

    private companion object {
        val ALLOWED_REDIRECT_HOSTS = setOf(
            "calm-ed.com",
            "calm-ed.org",
            "calm-ed.net",
            "calm-ed.edu",
            "hostingersite.com",
            "localhost"
        )
    }

    init {
        Stripe.apiKey = stripeConfig.secretKey
    }

    private val paypalHttpClient = HttpClient.newHttpClient()

    private val paymentJson = Json {
        ignoreUnknownKeys = true
    }


    private val googleRtdnTokenVerifier = GoogleRtdnTokenVerifier(googlePlayConfig)
    private suspend fun userHasActivePayment(userId: UUID): Boolean {
        val storeAccess = storeEntitlementRepository.findByUserId(userId).any { it.revokedAt == null }
        if (storeAccess) return true

        val payments = paymentRepository.findByUserId(userId)
        return payments.any { it.status == PaymentStatus.SUCCESSFUL && it.refundedAt == null }
    }

    private suspend fun latestActivePaymentProvider(userId: UUID): PaymentProvider? {
        val entitlements = storeEntitlementRepository.findByUserId(userId).filter { it.revokedAt == null }
        if (entitlements.isNotEmpty()) {
            return entitlements.first().store.let {
                when (it) {
                    StoreEntitlementProvider.GOOGLE -> PaymentProvider.GOOGLE
                    StoreEntitlementProvider.APPLE -> PaymentProvider.APPLE
                }
            }
        }

        return paymentRepository
            .findByUserId(userId)
            .filter { it.status == PaymentStatus.SUCCESSFUL && it.refundedAt == null }
            .maxByOrNull { it.createdAt }
            ?.provider
    }

    private suspend fun latestPaymentStatus(userId: UUID): PaymentStatus? {
        val entitlements = storeEntitlementRepository.findByUserId(userId).filter { it.revokedAt == null }
        if (entitlements.isNotEmpty()) return PaymentStatus.SUCCESSFUL

        return paymentRepository
            .findByUserId(userId)
            .maxByOrNull { it.createdAt }
            ?.status
    }

    internal suspend fun grantOrRestoreEntitlement(
        store: StoreEntitlementProvider,
        storeTransactionId: String,
        userId: UUID,
        productId: String? = null,
        obfuscatedAccountId: String? = null,
        environment: String? = null
    ): EntitlementGrantResult {
        storePurchaseRevocationRepository.lockTransaction(
            store = store,
            storeTransactionId = storeTransactionId
        )
        val existing = storeEntitlementRepository.findByStoreTransactionId(
            store,
            storeTransactionId
        )
        if (store == StoreEntitlementProvider.APPLE) {
            if (environment !in setOf("Production", "Sandbox")) {
                return EntitlementGrantResult.OWNERSHIP_UNVERIFIED
            }

            if (existing != null && existing.environment != environment) {
                return EntitlementGrantResult.OWNERSHIP_UNVERIFIED
            }
        }

        if (existing?.userId != null && existing.userId != userId) {
            return EntitlementGrantResult.CONFLICT
        }
        if (existing?.revokedAt != null) {
            return EntitlementGrantResult.REVOKED
        }
        val revocationEnvironment = when (store) {
            StoreEntitlementProvider.GOOGLE -> "GooglePlay"

            StoreEntitlementProvider.APPLE ->
                environment ?: return EntitlementGrantResult.OWNERSHIP_UNVERIFIED
        }

        if (storePurchaseRevocationRepository.isRevoked(
                store = store,
                storeTransactionId = storeTransactionId,
                environment = revocationEnvironment
            )
        ) {
            return EntitlementGrantResult.REVOKED
        }

        // Provera prvog povezivanja i obnove posle brisanja  naloga.
        if (store == StoreEntitlementProvider.GOOGLE && existing?.userId == null) {
            if (obfuscatedAccountId.isNullOrBlank()) {
                return EntitlementGrantResult.OWNERSHIP_UNVERIFIED
            }

            val expectedId = when (val result = verifiedGoogleAccountId(userId)) {
                is AppResult.Success -> result.data
                is AppResult.Failure -> return EntitlementGrantResult.OWNERSHIP_UNVERIFIED
            }

            if (obfuscatedAccountId != expectedId) {
                return EntitlementGrantResult.CONFLICT
            }

            val previousAccountId = existing?.obfuscatedAccountId
            if (!previousAccountId.isNullOrBlank() && previousAccountId != expectedId) {
                return EntitlementGrantResult.CONFLICT
            }
        }

        if (existing == null) {
            val entitlement = StoreEntitlement.createNew(
                store = store,
                storeTransactionId = storeTransactionId,
                userId = userId,
                productId = productId,
                obfuscatedAccountId = obfuscatedAccountId,
                environment = environment
            )

            if (store != StoreEntitlementProvider.GOOGLE) {
                storeEntitlementRepository.create(entitlement)
                return EntitlementGrantResult.GRANTED
            }

            if (storeEntitlementRepository.tryCreate(entitlement)) {
                return EntitlementGrantResult.GRANTED
            }

            val saved = storeEntitlementRepository.findByStoreTransactionId(
                store,
                storeTransactionId
            )

            return when {
                saved == null || saved.userId == null ->
                    EntitlementGrantResult.OWNERSHIP_UNVERIFIED

                saved.userId != userId ->
                    EntitlementGrantResult.CONFLICT

                saved.revokedAt != null ->
                    EntitlementGrantResult.REVOKED

                else ->
                    EntitlementGrantResult.GRANTED
            }
        }

        val restoringDeletedAccount = existing.userId == null

        storeEntitlementRepository.update(
            existing.copy(
                userId = userId,
                productId = productId ?: existing.productId,
                obfuscatedAccountId = obfuscatedAccountId ?: existing.obfuscatedAccountId,
                environment = environment ?: existing.environment,
                updatedAt = Instant.now()
            )
        )

        return if (restoringDeletedAccount) {
            EntitlementGrantResult.RESTORED
        } else {
            EntitlementGrantResult.GRANTED
        }
    }

    private fun isProductAllowed(
        productId: String,
        store: StoreEntitlementProvider
    ): Boolean {
        val expected = when (store) {
            StoreEntitlementProvider.GOOGLE -> googlePlayConfig.productId
            StoreEntitlementProvider.APPLE -> appleConfig.productId
        }

        return expected.isNotBlank() && productId == expected
    }

    private fun isAllowedRedirectUrl(url: String): Boolean {
        if (url.isBlank()) return false
        return try {
            val uri = URI(url)
            val host = uri.host?.lowercase()
            when (uri.scheme?.lowercase()) {
                "calmed" -> true
                "https" -> host != null && (
                    host in ALLOWED_REDIRECT_HOSTS ||
                        ALLOWED_REDIRECT_HOSTS.any { host == it || host.endsWith(".$it") }
                    )
                else -> false
            }
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun userEmail(userId: UUID): String? {
        return when (val res = userService.getById(userId)) {
            is AppResult.Success -> res.data.email
            is AppResult.Failure -> null
        }
    }
    private suspend fun verifiedGoogleAccountId(userId: UUID): AppResult<String> {
        return when (val result = userService.getById(userId)) {
            is AppResult.Failure -> result

            is AppResult.Success -> {
                val user = result.data
                val email = user.email?.trim().orEmpty()

                if (!user.isEmailVerified || email.isEmpty()) {
                    AppResult.Failure(
                        HttpStatusCode.Forbidden,
                        "Verify your email address before linking a Google Play purchase."
                    )
                } else {
                    AppResult.Success(obfuscateAccountId(email))
                }
            }
        }
    }
    private fun obfuscateAccountId(identifier: String): String {
        var hash = 0xcbf29ce484222325UL
        for (byte in identifier.trim().lowercase().toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toInt() and 0xFF).toULong()
            hash = hash * 0x100000001b3UL
        }
        return hash.toString(16).padStart(16, '0')
    }

    private fun looksLikeValidGooglePurchase(purchaseToken: String): Boolean {
        if (purchaseToken.isBlank()) return false
        val staticIds = listOf(
            "android.test.purchased",
            "android.test.canceled",
            "android.test.refunded",
            "android.test.item_unavailable"
        )
        return staticIds.none { purchaseToken.contains(it) }
    }

    private fun getPayPalAccessToken(): String {
        val credentials = "${paypalConfig.clientId}:${paypalConfig.clientSecret}"
        val encodedCredentials = Base64.getEncoder()
            .encodeToString(credentials.toByteArray())

        val request = HttpRequest.newBuilder()
            .uri(URI.create("${paypalConfig.baseUrl}/v1/oauth2/token"))
            .header("Authorization", "Basic $encodedCredentials")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials"))
            .build()

        val response = paypalHttpClient.send(
            request,
            HttpResponse.BodyHandlers.ofString()
        )

        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("Failed to get PayPal access token: ${response.body()}")
        }

        val json = paymentJson.parseToJsonElement(response.body()).jsonObject
        return json["access_token"]?.jsonPrimitive?.content
            ?: throw IllegalStateException("PayPal response missing access_token")
    }

    override suspend fun hasActiveAccess(userId: UUID): Boolean = withTransaction { userHasActivePayment(userId) }

    override suspend fun paymentStatus(userId: UUID): AppResult<PaymentStatusDto> {
        return try {
            withTransaction {
                val userRes = userService.getById(userId)
                when (userRes) {
                    is AppResult.Success -> {
                        AppResult.Success(
                            PaymentStatusDto(
                                hasAccess = userHasActivePayment(userId),
                                status = latestPaymentStatus(userId),
                                provider = latestActivePaymentProvider(userId),
                                amount = stripeConfig.amount,
                                currency = stripeConfig.currency
                            )
                        )
                    }
                    is AppResult.Failure -> AppResult.Failure(userRes.httpStatusCode, userRes.message)
                }
            }
        } catch (e: Exception) {
            logger.error("Failed to retrieve payment status for user {}", userId, e)
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to retrieve payment status.")
        }
    }

    override suspend fun createCheckoutSession(userId: UUID, dto: CreateCheckoutSessionDto): AppResult<CheckoutSessionResponseDto> {
        return try {
            if (!isAllowedRedirectUrl(dto.successUrl) || !isAllowedRedirectUrl(dto.cancelUrl)) {
                logger.warn("Rejected Stripe checkout with untrusted redirect URL for user {}", userId)
                return AppResult.Failure(HttpStatusCode.BadRequest, "Invalid redirect URL")
            }
            val params = SessionCreateParams.builder()
                .addPaymentMethodType(SessionCreateParams.PaymentMethodType.CARD)
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setSuccessUrl(dto.successUrl)
                .setCancelUrl(dto.cancelUrl)
                .addLineItem(
                    SessionCreateParams.LineItem.builder()
                        .setQuantity(1L)
                        .setPriceData(
                            SessionCreateParams.LineItem.PriceData.builder()
                                .setCurrency(stripeConfig.currency.lowercase())
                                .setUnitAmount(stripeConfig.amountCents)
                                .setProductData(
                                    SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                        .setName("CalmEd Program")
                                        .build()
                                )
                                .build()
                        )
                        .build()
                )
                .putMetadata("userId", userId.toString())
                .build()

            val session = Session.create(params)
            AppResult.Success(CheckoutSessionResponseDto(session.id, session.url))
        } catch (e: Exception) {
            logger.error("Failed to create Stripe checkout session for user {}", userId, e)
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to create checkout session.")
        }
    }

    override suspend fun handleStripeWebhook(payload: String, sigHeader: String): AppResult<Unit> {
        return try {
            val event = Webhook.constructEvent(payload, sigHeader, stripeConfig.webhookSecret)
            val session = event.dataObjectDeserializer.getObject().get() as? Session ?: return AppResult.Success(Unit)
            val userIdStr = session.metadata["userId"]

            withTransaction {
            when (event.type) {
                "checkout.session.completed" -> {
                    if (userIdStr != null) {
                        val userId = UUID.fromString(userIdStr)
                        val isPaid = session.paymentStatus == "paid" || session.status == "complete"
                        val checkoutId = session.id

                        val existing = checkoutId?.let { paymentRepository.findByStripeCheckoutSessionId(it) }
                        if (existing != null) {
                            paymentRepository.update(
                                existing.copy(
                                    status = if (isPaid) PaymentStatus.SUCCESSFUL else PaymentStatus.PENDING,
                                    stripePaymentIntentId = existing.stripePaymentIntentId ?: session.paymentIntent,
                                    updatedAt = Instant.now()
                                )
                            )
                        } else {
                            paymentRepository.create(
                                Payment.createNew(
                                    userId = userId,
                                    provider = PaymentProvider.STRIPE,
                                    stripeCheckoutSessionId = checkoutId,
                                    stripePaymentIntentId = session.paymentIntent,
                                    status = if (isPaid) PaymentStatus.SUCCESSFUL else PaymentStatus.PENDING
                                )
                            )
                        }
                    }
                }
                "checkout.session.expired" -> {
                    if (userIdStr != null) {
                        session.id?.let { checkoutId ->
                            paymentRepository.findByStripeCheckoutSessionId(checkoutId)?.let { existing ->
                                paymentRepository.update(
                                    existing.copy(
                                        status = PaymentStatus.PENDING,
                                        updatedAt = Instant.now()
                                    )
                                )
                            }
                        }
                    }
                }
            }
            }
            AppResult.Success(Unit)
        } catch (e: Exception) {
            logger.error("Stripe webhook processing failed", e)
            AppResult.Failure(HttpStatusCode.BadRequest, "Webhook processing failed.")
        }
    }

    override suspend fun verifyApplePurchase(userId: UUID, dto: VerifyAppleReceiptDto): AppResult<PaymentStatusDto> {
        return try {
            if (dto.transactionId.isBlank()) {
                return AppResult.Failure(HttpStatusCode.BadRequest, "Transaction ID cannot be blank")
            }
            if (dto.productId.isBlank()) {
                return AppResult.Failure(HttpStatusCode.BadRequest, "Product ID is required")
            }
            if (!isProductAllowed(dto.productId, StoreEntitlementProvider.APPLE)) {
                logger.warn("Unexpected Apple product '{}' for user {}", dto.productId, userId)
                return AppResult.Failure(HttpStatusCode.BadRequest, "Unknown product")
            }
            if (!appStoreServerApi.isConfigured()) {
                logger.error("Apple App Store Server API is not configured; cannot verify transaction {}", dto.transactionId)
                return AppResult.Failure(HttpStatusCode.ServiceUnavailable, "Apple purchase verification is not configured")
            }

            val verified = appStoreServerApi.getVerifiedTransaction(dto.transactionId)
                ?: return AppResult.Failure(HttpStatusCode.PaymentRequired, "Apple transaction could not be verified")


            if (verified.bundleId.isBlank() ||
                verified.bundleId != appleConfig.iosBundleId
            ) {
                return AppResult.Failure(
                    HttpStatusCode.BadRequest,
                    "Bundle ID mismatch"
                )
            }

            val appleEnvironment = verified.environment

            if (appleEnvironment != Environment.PRODUCTION.value &&
                appleEnvironment != Environment.SANDBOX.value
            ) {
                return AppResult.Failure(
                    HttpStatusCode.BadRequest,
                    "Invalid Apple transaction environment"
                )
            }

            if (verified.transactionId != dto.transactionId ||
                verified.originalTransactionId.isBlank()
            ) {
                return AppResult.Failure(
                    HttpStatusCode.BadRequest,
                    "Invalid Apple transaction identifiers"
                )
            }

            val entitlementTransactionId = verified.originalTransactionId
            val finalProductId = verified.productId

            if (finalProductId.isBlank() || finalProductId != dto.productId) {
                return AppResult.Failure(
                    HttpStatusCode.BadRequest,
                    "Apple product ID mismatch"
                )
            }
            if (!isProductAllowed(finalProductId, StoreEntitlementProvider.APPLE)) {
                logger.warn("Unexpected Apple product '{}' for user {}", finalProductId, userId)
                return AppResult.Failure(HttpStatusCode.BadRequest, "Unknown product")
            }
            if (verified.revocationDate != null) {
                applyAppleRefund(
                    originalTransactionId = entitlementTransactionId,
                    environment = appleEnvironment,
                    refundedAt = Instant.ofEpochMilli(verified.revocationDate),
                    eventAt = Instant.ofEpochMilli(verified.revocationDate)
                )

                logger.info(
                    "Apple refund or revocation recorded for transaction {}",
                    entitlementTransactionId
                )

                return AppResult.Failure(
                    HttpStatusCode.PaymentRequired,
                    "This purchase has been refunded or revoked"
                )
            }
            val dbResult = withTransaction {
                val grant = grantOrRestoreEntitlement(
                    store = StoreEntitlementProvider.APPLE,
                    storeTransactionId = entitlementTransactionId,
                    userId = userId,
                    productId = finalProductId,
                    environment = appleEnvironment
                )
                when (grant) {
                    EntitlementGrantResult.REVOKED -> {
                        return@withTransaction AppResult.Failure(
                            HttpStatusCode.PaymentRequired,
                            "This purchase has been refunded or revoked."
                        )
                    }

                    EntitlementGrantResult.CONFLICT -> {
                        return@withTransaction AppResult.Failure(
                            HttpStatusCode.Conflict,
                            "This Apple transaction has already been redeemed by another account."
                        )
                    }

                    EntitlementGrantResult.OWNERSHIP_UNVERIFIED -> {
                        return@withTransaction AppResult.Failure(
                            HttpStatusCode.Forbidden,
                            "Apple purchase ownership could not be verified."
                        )
                    }

                    EntitlementGrantResult.GRANTED,
                    EntitlementGrantResult.RESTORED -> Unit
                }

                val existingLedger = paymentRepository.findByAppleOriginalTransactionId(
                    appleOriginalTransactionId = entitlementTransactionId,
                    environment = appleEnvironment
                )
                if (existingLedger == null) {
                    paymentRepository.create(
                        Payment.createNew(
                            userId = userId,
                            provider = PaymentProvider.APPLE,
                            appleTransactionId = verified.transactionId,
                            appleOriginalTransactionId = entitlementTransactionId,
                            appleEnvironment = appleEnvironment,
                            status = PaymentStatus.SUCCESSFUL
                        )
                    )
                } else if (existingLedger.userId == null || existingLedger.userId != userId) {
                    paymentRepository.update(existingLedger.copy(userId = userId, updatedAt = Instant.now()))
                }
                AppResult.Success(Unit)
            }
            if (dbResult is AppResult.Failure) return dbResult

            paymentStatus(userId)
        } catch (e: Exception) {
            logger.error("Failed to verify Apple purchase for user {}", userId, e)
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to verify Apple purchase.")
        }
    }
    internal  suspend fun applyGoogleRefund(
        purchaseToken: String,
        refundedAt: Instant
    ) {
        require(purchaseToken.isNotBlank())

        withTransaction {
            storePurchaseRevocationRepository.lockTransaction(
                store = StoreEntitlementProvider.GOOGLE,
                storeTransactionId = purchaseToken
            )
            val accepted = storePurchaseRevocationRepository.recordRevocation(
                store = StoreEntitlementProvider.GOOGLE,
                storeTransactionId = purchaseToken,
                environment = "GooglePlay",
                revokedAt = refundedAt
            )

            if (!accepted) {
                return@withTransaction
            }

            storeEntitlementRepository.markRevoked(
                store = StoreEntitlementProvider.GOOGLE,
                storeTransactionId = purchaseToken,
                revokedAt = refundedAt
            )

            paymentRepository.markGooglePurchaseRefunded(
                purchaseToken,
                refundedAt
            )
        }
    }
    internal suspend fun applyAppleRefund(
        originalTransactionId: String,
        environment: String,
        refundedAt: Instant,
        eventAt: Instant = refundedAt,
        checkSyncState: Boolean = false,
        expectedLastEventAt: Instant? = null
    ){
        require(originalTransactionId.isNotBlank())
        require(environment in setOf("Production", "Sandbox"))

        withTransaction {
            storePurchaseRevocationRepository.lockTransaction(
                store = StoreEntitlementProvider.APPLE,
                storeTransactionId = originalTransactionId
            )
            if (checkSyncState) {
                val currentLastEventAt =
                    storePurchaseRevocationRepository.findLastEventAt(
                        store = StoreEntitlementProvider.APPLE,
                        storeTransactionId = originalTransactionId,
                        environment = environment
                    )

                if (currentLastEventAt != expectedLastEventAt) {
                    logger.info(
                        "Apple refund sync skipped: purchase state changed during verification"
                    )
                    return@withTransaction
                }
            }
            val accepted = storePurchaseRevocationRepository.recordRevocation(
                store = StoreEntitlementProvider.APPLE,
                storeTransactionId = originalTransactionId,
                environment = environment,
                revokedAt = refundedAt,
                eventAt = eventAt
            )

            if (!accepted) {
                return@withTransaction
            }

            storeEntitlementRepository.markRevoked(
                store = StoreEntitlementProvider.APPLE,
                storeTransactionId = originalTransactionId,
                revokedAt = refundedAt,
                environment = environment
            )

            paymentRepository.markApplePurchaseRefunded(
                originalTransactionId = originalTransactionId,
                environment = environment,
                refundedAt = refundedAt
            )
        }
    }
    internal suspend fun applyAppleRefundReversal(
        originalTransactionId: String,
        environment: String,
        reversedAt: Instant,
        checkSyncState: Boolean = false,
        expectedLastEventAt: Instant? = null
    ) {
        require(originalTransactionId.isNotBlank())
        require(environment in setOf("Production", "Sandbox"))

        withTransaction {
            storePurchaseRevocationRepository.lockTransaction(
                store = StoreEntitlementProvider.APPLE,
                storeTransactionId = originalTransactionId
            )
            if (checkSyncState) {
                val currentLastEventAt =
                    storePurchaseRevocationRepository.findLastEventAt(
                        store = StoreEntitlementProvider.APPLE,
                        storeTransactionId = originalTransactionId,
                        environment = environment
                    )

                if (currentLastEventAt != expectedLastEventAt) {
                    logger.info(
                        "Apple refund reversal sync skipped: purchase state changed during verification"
                    )
                    return@withTransaction
                }
            }
            val accepted =
                storePurchaseRevocationRepository.recordReversal(
                    store = StoreEntitlementProvider.APPLE,
                    storeTransactionId = originalTransactionId,
                    environment = environment,
                    reversedAt = reversedAt
                )

            if (!accepted) {
                return@withTransaction
            }

            storeEntitlementRepository.markAppleRevocationReversed(
                storeTransactionId = originalTransactionId,
                environment = environment
            )

            paymentRepository.markApplePurchaseRefundReversed(
                originalTransactionId = originalTransactionId,
                environment = environment
            )
        }
    }
    private suspend fun syncAppleRefund(payment: Payment) {
        val transactionId = payment.appleTransactionId
        val originalTransactionId = payment.appleOriginalTransactionId
        val environment = payment.appleEnvironment ?: return

        if (
            transactionId.isNullOrBlank() ||
            originalTransactionId.isNullOrBlank() ||
            environment !in setOf("Production", "Sandbox")
        ) {
            logger.warn(
                "Apple refund sync skipped: missing or invalid identifiers for payment {}",
                payment.id
            )
            return
        }
        val lastEventBeforeSync = withTransaction {
            storePurchaseRevocationRepository.findLastEventAt(
                store = StoreEntitlementProvider.APPLE,
                storeTransactionId = originalTransactionId,
                environment = environment
            )
        }
        val verified = appStoreServerApi.getVerifiedTransaction(transactionId)
            ?: throw java.io.IOException(
                "Apple transaction verification unavailable"
            )

        if (
            verified.transactionId != transactionId ||
            verified.originalTransactionId != originalTransactionId ||
            verified.environment != environment ||
            verified.bundleId != appleConfig.iosBundleId ||
            !isProductAllowed(
                verified.productId,
                StoreEntitlementProvider.APPLE
            )
        ) {
            logger.warn(
                "Apple refund sync: transaction mismatch for payment {}",
                payment.id
            )
            return
        }

        val revocationDate = verified.revocationDate

        if (revocationDate == null) {
            if (payment.refundedAt != null) {
                val signedDate = verified.signedDate

                if (signedDate == null || signedDate <= 0) {
                    logger.warn(
                        "Apple refund reversal sync: missing signed date for payment {}",
                        payment.id
                    )
                    return
                }

                applyAppleRefundReversal(
                    originalTransactionId = originalTransactionId,
                    environment = environment,
                    reversedAt = Instant.ofEpochMilli(signedDate),
                    checkSyncState = true,
                    expectedLastEventAt = lastEventBeforeSync
                )
            }

            return
        }

        applyAppleRefund(
            originalTransactionId = originalTransactionId,
            environment = environment,
            refundedAt = Instant.ofEpochMilli(revocationDate),
            eventAt = Instant.ofEpochMilli(revocationDate),
            checkSyncState = true,
            expectedLastEventAt = lastEventBeforeSync
        )

        logger.info(
            "Apple refund synchronized for payment {}",
            payment.id
        )
    }
    private suspend fun syncGoogleRefund(payment: Payment) {
        val purchaseToken = payment.googlePurchaseToken
        val orderId = payment.googleOrderId

        if (purchaseToken.isNullOrBlank() || orderId.isNullOrBlank()) {
            logger.warn(
                "Google refund sync skipped: missing identifiers for payment {}",
                payment.id
            )
            return
        }

        val confirmed =
            googlePlayDeveloperApi.confirmsRefundedOrCancelledPurchase(
                packageName = googlePlayConfig.packageName,
                purchaseToken = purchaseToken,
                expectedOrderId = orderId,
                expectedProductId = googlePlayConfig.productId
            )

        if (confirmed) {
            applyGoogleRefund(
                purchaseToken = purchaseToken,
                refundedAt = Instant.now()
            )

            logger.info(
                "Google refund synchronized for payment {}",
                payment.id
            )
        }
    }
    override suspend fun syncStoreRefunds() {
        val payments = withTransaction {
            paymentRepository.findActiveStorePaymentsForSync()
        }

        logger.info(
            "Store refund sync started: {} purchases",
            payments.size
        )

        for (payment in payments) {
            try {
                when (payment.provider) {
                    PaymentProvider.GOOGLE -> {
                        syncGoogleRefund(payment)
                    }

                    PaymentProvider.APPLE -> {
                        syncAppleRefund(payment)
                    }

                    else -> Unit
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(
                    "Store refund sync failed for payment {} ({})",
                    payment.id,
                    e.javaClass.simpleName
                )
            }
        }

        logger.info("Store refund sync completed")
    }
    override suspend fun processGoogleNotification(payload: String): AppResult<Unit> {
        val notification = try {
            val envelope = paymentJson.decodeFromString<GooglePubSubEnvelope>(payload)
            envelope.decodeNotification(googlePlayConfig)
        } catch (e: IllegalArgumentException) {
            return AppResult.Failure(
                HttpStatusCode.BadRequest,
                "Invalid Google notification"
            )
        } catch (e: java.nio.charset.CharacterCodingException) {
            return AppResult.Failure(
                HttpStatusCode.BadRequest,
                "Invalid Google notification encoding"
            )
        }

        val purchase = notification.voidedPurchaseNotification
            ?: return AppResult.Success(Unit)

        if (!purchase.isFullOneTimeRefund) {
            return AppResult.Success(Unit)
        }

        val eventTimeMillis = notification.eventTimeMillis.toLongOrNull()
        if (eventTimeMillis == null || eventTimeMillis <= 0) {
            return AppResult.Failure(
                HttpStatusCode.BadRequest,
                "Invalid Google notification event time"
            )
        }

        val confirmed = try {
            googlePlayDeveloperApi.confirmsRefundedOrCancelledPurchase(
                packageName = googlePlayConfig.packageName,
                purchaseToken = purchase.purchaseToken,
                expectedOrderId = purchase.orderId,
                expectedProductId = googlePlayConfig.productId
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Google Play refund lookup failed ({})", e.javaClass.simpleName)
            return AppResult.Failure(
                HttpStatusCode.ServiceUnavailable,
                "Google Play purchase verification unavailable"
            )
        }

        if (!confirmed) {
            return AppResult.Failure(
                HttpStatusCode.ServiceUnavailable,
                "Google Play refund could not yet be confirmed"
            )
        }

        applyGoogleRefund(
            purchaseToken = purchase.purchaseToken,
            refundedAt = Instant.ofEpochMilli(eventTimeMillis)
        )

        return AppResult.Success(Unit)
    }
    override suspend fun authenticateGoogleNotification(
        authorizationHeader: String?
    ): AppResult<Unit> {
        if (!googlePlayConfig.rtdnEnabled) {
            return AppResult.Failure(HttpStatusCode.NotFound, "Google RTDN is disabled")
        }

        if (googlePlayConfig.rtdnAudience.isBlank() ||
            googlePlayConfig.rtdnServiceAccountEmail.isBlank() ||
            googlePlayConfig.rtdnSubscription.isBlank()
        ) {
            return AppResult.Failure(
                HttpStatusCode.ServiceUnavailable,
                "Google RTDN configuration is incomplete"
            )
        }

        val header = authorizationHeader.orEmpty()
        val unauthorized = AppResult.Failure(
            HttpStatusCode.Unauthorized,
            "Invalid Google notification credentials"
        )

        if (!header.startsWith("Bearer ", ignoreCase = true)) return unauthorized

        val token = header.substringAfter(' ').trim()
        if (token.isEmpty() || token.any { it.isWhitespace() }) return unauthorized

        return try {
            if (googleRtdnTokenVerifier.verify(token)) {
                AppResult.Success(Unit)
            } else {
                unauthorized
            }
        } catch (e: java.io.IOException) {
            logger.warn("Google RTDN verification unavailable ({})", e.javaClass.simpleName)
            AppResult.Failure(
                HttpStatusCode.ServiceUnavailable,
                "Google notification verification unavailable"
            )
        } catch (e: java.security.GeneralSecurityException) {
            logger.warn("Google RTDN verification failed ({})", e.javaClass.simpleName)
            AppResult.Failure(
                HttpStatusCode.ServiceUnavailable,
                "Google notification verification unavailable"
            )
        }
    }
    override suspend fun processAppleNotification(
        signedPayload: String,
        environment: Environment
    ): Boolean {
        val notification = appStoreServerApi.verifyNotification(
            signedPayload,
            environment
        ) ?: return false

        when (notification.notificationType) {
            NotificationTypeV2.REFUND_REVERSED -> {
                val signedTransactionInfo =
                    notification.data?.signedTransactionInfo
                        ?: return false

                val transaction =
                    appStoreServerApi.verifyNotificationTransaction(
                        signedTransactionInfo,
                        environment
                    ) ?: return false

                if (transaction.bundleId != appleConfig.iosBundleId ||
                    transaction.environment != environment.value ||
                    transaction.transactionId.isBlank() ||
                    transaction.originalTransactionId.isBlank()
                ) {
                    return false
                }

                if (!isProductAllowed(
                        transaction.productId,
                        StoreEntitlementProvider.APPLE
                    )
                ) {
                    return false
                }

                val verified =
                    appStoreServerApi.getVerifiedTransaction(
                        transaction.transactionId
                    ) ?: return false

                if (verified.transactionId != transaction.transactionId ||
                    verified.originalTransactionId != transaction.originalTransactionId ||
                    verified.bundleId != appleConfig.iosBundleId ||
                    verified.productId != transaction.productId ||
                    verified.environment != environment.value
                ) {
                    return false
                }

                if (verified.revocationDate != null) {
                    return false
                }

                val signedDate = notification.signedDate ?: return false

                if (signedDate <= 0) {
                    return false
                }

                applyAppleRefundReversal(
                    originalTransactionId = transaction.originalTransactionId,
                    environment = environment.value,
                    reversedAt = Instant.ofEpochMilli(signedDate)
                )

                logger.info(
                    "Apple refund reversal processed for transaction {}",
                    transaction.originalTransactionId
                )
            }
            NotificationTypeV2.REFUND,
            NotificationTypeV2.REVOKE -> {
                val signedTransactionInfo =
                    notification.data?.signedTransactionInfo
                        ?: return false

                val transaction =
                    appStoreServerApi.verifyNotificationTransaction(
                        signedTransactionInfo,
                        environment
                    ) ?: return false

                if (transaction.bundleId != appleConfig.iosBundleId) {
                    return false
                }

                if (!isProductAllowed(transaction.productId, StoreEntitlementProvider.APPLE)) {
                    return false
                }

                val originalTransactionId =
                    transaction.originalTransactionId.ifBlank {
                        transaction.transactionId
                    }

                if (originalTransactionId.isBlank()) {
                    return false
                }

                val revocationDate =
                    transaction.revocationDate ?: return false
                val signedDate = notification.signedDate ?: return false

                if (signedDate <= 0 || revocationDate <= 0) {
                    return false
                }
                applyAppleRefund(
                    originalTransactionId = originalTransactionId,
                    environment = environment.value,
                    refundedAt = Instant.ofEpochMilli(revocationDate),
                    eventAt = Instant.ofEpochMilli(signedDate)
                )

                logger.info(
                    "Apple refund/revocation processed for transaction {}",
                    originalTransactionId
                )
            }

            else -> {
                logger.info(
                    "Apple notification received: {}",
                    notification.notificationType
                )
            }
        }

        return true
    }
    override suspend fun verifyGooglePurchase(userId: UUID, dto: VerifyGoogleReceiptDto): AppResult<PaymentStatusDto> {
        return try {
            var productId = dto.productId
            var purchaseToken = dto.purchaseToken

            if (dto.purchaseData.isNotBlank()) {
                val purchaseJson = runCatching { Json.parseToJsonElement(dto.purchaseData).jsonObject }.getOrNull()
                if (purchaseJson != null) {
                    if (productId.isBlank()) productId = purchaseJson["productId"]?.jsonPrimitive?.content ?: ""
                    if (purchaseToken.isBlank()) purchaseToken = purchaseJson["purchaseToken"]?.jsonPrimitive?.content ?: ""
                }
            }

            if (purchaseToken.isBlank()) {
                return AppResult.Failure(HttpStatusCode.BadRequest, "Google purchase token is required")
            }
            if (productId.isBlank()) {
                return AppResult.Failure(HttpStatusCode.BadRequest, "Product ID is required")
            }
            if (!isProductAllowed(productId, StoreEntitlementProvider.GOOGLE)) {
                logger.warn("Unexpected Google product '{}' for user {}", productId, userId)
                return AppResult.Failure(HttpStatusCode.BadRequest, "Unknown product")
            }
            val apiConfigured = googlePlayDeveloperApi.isConfigured()

            if (!apiConfigured && !googlePlayConfig.devFallbackEnabled) {
                logger.error("Google Play Developer API is not configured; cannot verify purchase for user {}", userId)
                return AppResult.Failure(HttpStatusCode.ServiceUnavailable, "Google purchase verification is not configured")
            }

            var serverPurchase: GooglePlayDeveloperApi.ProductPurchase? = null
            if (apiConfigured) {
                serverPurchase = try {
                    googlePlayDeveloperApi.validateProductPurchase(
                        packageName = googlePlayConfig.packageName,
                        productId = productId,
                        token = purchaseToken
                    )
                } catch (e: Exception) {
                    logger.warn("Google Play Developer API validation failed ({})", e.javaClass.simpleName)
                    null
                }
            }

            val orderId: String?
            val obfuscatedAccountId: String?
            var environment: String? = null

            when {
                serverPurchase != null && serverPurchase.purchaseState == 0 -> {
                    orderId = serverPurchase.orderId

                    if (orderId.isNullOrBlank()) {
                        return AppResult.Failure(
                            HttpStatusCode.ServiceUnavailable,
                            "Google Play did not return a valid order ID."
                        )
                    }

                    obfuscatedAccountId = serverPurchase.obfuscatedExternalAccountId

                    val obfuscated = serverPurchase.obfuscatedExternalAccountId
                    if (!obfuscated.isNullOrBlank()) {
                        val expected = userEmail(userId)?.let { obfuscateAccountId(it) }
                        if (expected != null && expected != obfuscated) {
                            logger.warn("Google purchase obfuscated account mismatch: expected {}, got {} for user {}", expected, obfuscated, userId)
                        }
                    }
                }
                serverPurchase != null -> {
                    if (serverPurchase.purchaseState == 1) {
                        applyGoogleRefund(
                            purchaseToken = purchaseToken,
                            refundedAt = Instant.now()
                        )
                    }

                    logger.warn(
                        "Google purchase state {} for user {} (not purchased)",
                        serverPurchase.purchaseState,
                        userId
                    )

                    return AppResult.Failure(
                        HttpStatusCode.PaymentRequired,
                        "Google purchase is not in a purchased state"
                    )
                }
                googlePlayConfig.devFallbackEnabled && looksLikeValidGooglePurchase(purchaseToken) -> {
                    logger.warn("DEV-ONLY: granting Google entitlement without Play API validation for user {} (product '{}')", userId, productId)
                    orderId = dto.orderId
                    obfuscatedAccountId = null
                    environment = "DEV_LOCAL"
                }
                else -> {
                    return AppResult.Failure(HttpStatusCode.PaymentRequired, "Google purchase could not be verified")
                }
            }

            val dbResult = withTransaction {
                val grant = grantOrRestoreEntitlement(
                    store = StoreEntitlementProvider.GOOGLE,
                    storeTransactionId = purchaseToken,
                    userId = userId,
                    productId = productId,
                    obfuscatedAccountId = obfuscatedAccountId,
                    environment = environment
                )
                if (grant == EntitlementGrantResult.OWNERSHIP_UNVERIFIED) {
                    return@withTransaction AppResult.Failure(
                        HttpStatusCode.Forbidden,
                        "Could not verify ownership of this Google Play purchase."
                    )
                }
                if (grant == EntitlementGrantResult.REVOKED) {
                    return@withTransaction AppResult.Failure(
                        HttpStatusCode.PaymentRequired,
                        "This purchase has been refunded or revoked."
                    )
                }
                if (grant == EntitlementGrantResult.CONFLICT) {
                    logger.warn("Google Play purchase verification rejected: purchase already linked to another account")
                    return@withTransaction AppResult.Failure(HttpStatusCode.Conflict, "This Google Play purchase has already been redeemed by another account")
                }

                val ledgerKey = orderId.takeIf { it.isNotBlank() } ?: purchaseToken
                val existingLedger = paymentRepository.findByGoogleOrderId(ledgerKey)
                if (existingLedger == null) {
                    paymentRepository.create(
                        Payment.createNew(
                            userId = userId,
                            provider = PaymentProvider.GOOGLE,
                            googleOrderId = orderId,
                            googlePurchaseToken = purchaseToken,
                            status = PaymentStatus.SUCCESSFUL
                        )
                    )
                } else if (existingLedger.userId == null || existingLedger.userId != userId) {
                    paymentRepository.update(existingLedger.copy(userId = userId, updatedAt = Instant.now()))
                }
                AppResult.Success(Unit)
            }
            if (dbResult is AppResult.Failure) return dbResult

            paymentStatus(userId)
        } catch (e: Exception) {
            logger.error("Google purchase processing failed ({})", e.javaClass.simpleName)
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to process Google purchase.")
        }
    }

    override suspend fun verifyStripeSession(userId: UUID, sessionId: String): AppResult<PaymentStatusDto> {
        return try {
            val session = Session.retrieve(sessionId)

            val metadataUserId = session.metadata?.get("userId")
            if (metadataUserId != userId.toString()) {
                logger.warn("Stripe session {} does not belong to user {}", sessionId, userId)
                return AppResult.Failure(HttpStatusCode.Forbidden, "Stripe session does not belong to this account")
            }

            val amountMatches = session.amountTotal == stripeConfig.amountCents
            val currencyMatches = session.currency?.equals(stripeConfig.currency, ignoreCase = true) == true
            if (!amountMatches || !currencyMatches) {
                logger.warn("Stripe session {} amount/currency mismatch for user {}", sessionId, userId)
                return AppResult.Failure(HttpStatusCode.BadRequest, "Stripe session amount or currency mismatch")
            }

            val isPaid = session.paymentStatus == "paid" || session.status == "complete"

            withTransaction {
                val existing = paymentRepository.findByStripeCheckoutSessionId(sessionId)
                if (existing != null) {
                    paymentRepository.update(
                        existing.copy(
                            status = if (isPaid) PaymentStatus.SUCCESSFUL else PaymentStatus.PENDING,
                            stripePaymentIntentId = existing.stripePaymentIntentId ?: session.paymentIntent,
                            updatedAt = Instant.now()
                        )
                    )
                } else {
                    paymentRepository.create(
                        Payment.createNew(
                            userId = userId,
                            provider = PaymentProvider.STRIPE,
                            stripeCheckoutSessionId = sessionId,
                            stripePaymentIntentId = session.paymentIntent,
                            status = if (isPaid) PaymentStatus.SUCCESSFUL else PaymentStatus.PENDING
                        )
                    )
                }
            }

            if (isPaid) {
                paymentStatus(userId)
            } else {
                AppResult.Failure(
                    HttpStatusCode.PaymentRequired,
                    "Stripe session payment status is not paid (status: ${session.paymentStatus})"
                )
            }
        } catch (e: Exception) {
            logger.error("Failed to verify Stripe session {} for user {}", sessionId, userId, e)
            try {
                withTransaction {
                    paymentRepository.create(
                        Payment.createNew(
                            userId = userId,
                            provider = PaymentProvider.STRIPE,
                            stripeCheckoutSessionId = sessionId,
                            status = PaymentStatus.PENDING
                        )
                    )
                }
            } catch (ignored: Exception) {}
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to verify Stripe session.")
        }
    }

    override suspend fun createPayPalOrder(userId: UUID): AppResult<PayPalOrderResponseDto> {
        return try {
            val accessToken = getPayPalAccessToken()
            val requestBody = """
                {
                    "intent": "CAPTURE",
                    "purchase_units": [
                        {
                            "amount": {
                                "currency_code": "${paypalConfig.currency}",
                                "value": "${paypalConfig.amount}"
                            },
                            "reference_id": "$userId"
                        }
                    ]
                }
            """.trimIndent()

            val request = HttpRequest.newBuilder()
                .uri(URI.create("${paypalConfig.baseUrl}/v2/checkout/orders"))
                .header("Authorization", "Bearer $accessToken")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build()

            val response = withContext(Dispatchers.IO) {
	            paypalHttpClient.send(request, HttpResponse.BodyHandlers.ofString())
            }
            val json = paymentJson.parseToJsonElement(response.body()).jsonObject
            val orderId = json["id"]?.jsonPrimitive?.content ?: ""

            AppResult.Success(PayPalOrderResponseDto(orderId))
        } catch (e: Exception) {
            logger.error("Failed to create PayPal order for user {}", userId, e)
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to create PayPal order.")
        }
    }

    override suspend fun capturePayPalOrder(userId: UUID, dto: CapturePayPalOrderDto): AppResult<PaymentStatusDto> {
        return try {
            val accessToken = getPayPalAccessToken()
            val request = HttpRequest.newBuilder()
                .uri(URI.create("${paypalConfig.baseUrl}/v2/checkout/orders/${dto.orderId}/capture"))
                .header("Authorization", "Bearer $accessToken")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(""))
                .build()

            val response = withContext(Dispatchers.IO) {
	            paypalHttpClient.send(request, HttpResponse.BodyHandlers.ofString())
            }
            val json = paymentJson.parseToJsonElement(response.body()).jsonObject
            val status = json["status"]?.jsonPrimitive?.content
            val successful = status == "COMPLETED"

            val purchaseUnit = json["purchase_units"]?.jsonArray?.firstOrNull()?.jsonObject
            val referenceId = purchaseUnit?.get("reference_id")?.jsonPrimitive?.content
            if (referenceId != userId.toString()) {
                logger.warn("PayPal order {} reference mismatch for user {}", dto.orderId, userId)
                return AppResult.Failure(HttpStatusCode.Forbidden, "PayPal order does not belong to this account")
            }

            val capture = purchaseUnit
	            .get("payments")
                ?.jsonObject
                ?.get("captures")
                ?.jsonArray
                ?.firstOrNull()
                ?.jsonObject
            val captureId = capture?.get("id")?.jsonPrimitive?.content

            if (successful) {
                val capturedAmount = capture?.get("amount")?.jsonObject?.get("value")?.jsonPrimitive?.content
                val capturedCurrency = capture?.get("amount")?.jsonObject?.get("currency_code")?.jsonPrimitive?.content
                val amountMatches = capturedAmount?.toDoubleOrNull()
                    ?.let { kotlin.math.abs(it - paypalConfig.amount.toDouble()) < 0.005 } ?: false
                val currencyMatches = capturedCurrency?.equals(paypalConfig.currency, ignoreCase = true) ?: false
                if (!amountMatches || !currencyMatches) {
                    logger.warn("PayPal order {} captured amount/currency mismatch for user {}", dto.orderId, userId)
                    return AppResult.Failure(HttpStatusCode.PaymentRequired, "PayPal captured amount or currency mismatch")
                }
            }

            withTransaction {
                val existing = paymentRepository.findByPayPalOrderId(dto.orderId)
                if (existing != null) {
                    paymentRepository.update(
                        existing.copy(
                            status = if (successful) PaymentStatus.SUCCESSFUL else PaymentStatus.PENDING,
                            paypalCaptureId = captureId ?: existing.paypalCaptureId,
                            updatedAt = Instant.now()
                        )
                    )
                } else {
                    paymentRepository.create(
                        Payment.createNew(
                            userId = userId,
                            provider = PaymentProvider.PAYPAL,
                            paypalOrderId = dto.orderId,
                            paypalCaptureId = captureId,
                            status = if (successful) PaymentStatus.SUCCESSFUL else PaymentStatus.PENDING
                        )
                    )
                }
            }

            if (successful) {
                paymentStatus(userId)
            } else {
                AppResult.Failure(
                    HttpStatusCode.PaymentRequired,
                    "PayPal order capture not completed (status: ${status ?: "UNKNOWN"})"
                )
            }
        } catch (e: Exception) {
            logger.error("Failed to capture PayPal order {} for user {}", dto.orderId, userId, e)
            try {
                withTransaction {
                    paymentRepository.create(
                        Payment.createNew(
                            userId = userId,
                            provider = PaymentProvider.PAYPAL,
                            paypalOrderId = dto.orderId,
                            status = PaymentStatus.PENDING
                        )
                    )
                }
            } catch (ignored: Exception) {}
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to capture PayPal order.")
        }
    }

    override suspend fun getAll(): AppResult<List<Payment>> {
        return try {
            withTransaction { AppResult.Success(paymentRepository.findAll()) }
        } catch (e: Exception) {
            logger.error("Failed to fetch all payments", e)
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to retrieve payments.")
        }
    }

    override suspend fun getById(id: UUID): AppResult<Payment> {
        return try {
            withTransaction {
                val payment = paymentRepository.findById(id)
                if (payment != null) {
                    AppResult.Success(payment)
                } else {
                    AppResult.Failure(HttpStatusCode.NotFound, "Payment not found")
                }
            }
        } catch (e: Exception) {
            logger.error("Failed to fetch payment {}", id, e)
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to retrieve payment.")
        }
    }

    override suspend fun getByUserId(userId: UUID): AppResult<List<Payment>> {
        return try {
            withTransaction { AppResult.Success(paymentRepository.findByUserId(userId)) }
        } catch (e: Exception) {
            logger.error("Failed to fetch payments for user {}", userId, e)
            AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to retrieve payments.")
        }
    }
}
