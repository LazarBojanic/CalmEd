package com.calmed.calmedbackend.payment.google

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Date
import kotlinx.serialization.json.jsonArray

class GooglePlayDeveloperApi(private val serviceAccountJson: String) {

    private val logger = LoggerFactory.getLogger(GooglePlayDeveloperApi::class.java)

    private val httpClient = HttpClient.newBuilder()
        .connectTimeout(java.time.Duration.ofSeconds(10))
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedAccessToken: String? = null

    @Volatile
    private var cachedAccessTokenExpiry: Instant = Instant.EPOCH

    fun isConfigured(): Boolean =
        serviceAccountJson.isNotBlank() && serviceAccountJson.trim() != "placeholder"

    @Serializable
    private data class ServiceAccount(
        val client_email: String? = null,
        val private_key: String? = null,
        val token_uri: String? = null
    )

    data class ProductPurchase(
        val purchaseState: Int,
        val productId: String,
        val purchaseToken: String,
        val orderId: String?,
        val acknowledgementState: Int,
        val obfuscatedExternalAccountId: String?,
        val obfuscatedExternalProfileId: String?
    )


    suspend fun validateProductPurchase(packageName: String, productId: String, token: String): ProductPurchase? {
        require(isConfigured()) { "Google Play service account is not configured" }

        val accessToken = getAccessToken()
        val url = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/" +
            "$packageName/purchases/products/$productId/tokens/$token"

        return withContext(Dispatchers.IO) {
            val request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Authorization", "Bearer $accessToken")
                .timeout(java.time.Duration.ofSeconds(15))
                .GET()
                .build()

            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() == 404) {
                logger.warn("Google Play purchase token not found for product '{}'", productId)
                return@withContext null
            }
            if (response.statusCode() == 401) {
                logger.error(
                    "Google Play Developer API returned 401 (permission denied) for product '{}'. " +
                        "Grant this service account 'View financial data' in Google Play Console > Users and permissions > API access.",
                    productId
                )
                return@withContext null
            }
            if (response.statusCode() !in 200..299) {
                logger.warn("Google Play Developer API returned HTTP {}", response.statusCode())
                return@withContext null
            }

            val obj = json.parseToJsonElement(response.body()).jsonObject
            ProductPurchase(
                purchaseState = obj["purchaseState"]?.jsonPrimitive?.content?.toIntOrNull() ?: -1,
                productId = obj["productId"]?.jsonPrimitive?.content ?: "",
                purchaseToken = obj["purchaseToken"]?.jsonPrimitive?.content ?: token,
                orderId = obj["orderId"]?.jsonPrimitive?.content,
                acknowledgementState = obj["acknowledgementState"]?.jsonPrimitive?.content?.toIntOrNull() ?: -1,
                obfuscatedExternalAccountId = obj["obfuscatedExternalAccountId"]?.jsonPrimitive?.content,
                obfuscatedExternalProfileId = obj["obfuscatedExternalProfileId"]?.jsonPrimitive?.content
            )
        }
    }
    suspend fun confirmsRefundedOrCancelledPurchase(
        packageName: String,
        purchaseToken: String,
        expectedOrderId: String,
        expectedProductId: String
    ): Boolean {
        val orderRefunded = try {
            confirmsRefundedOrder(
                packageName = packageName,
                purchaseToken = purchaseToken,
                expectedOrderId = expectedOrderId,
                expectedProductId = expectedProductId
            )
        } catch (e: java.io.IOException) {
            logger.warn(
                "Google Orders API unavailable; checking purchase status"
            )

            val cancelled = confirmsCancelledPurchase(
                packageName = packageName,
                purchaseToken = purchaseToken,
                expectedOrderId = expectedOrderId,
                expectedProductId = expectedProductId
            )

            if (cancelled) return true

            throw e
        }

        if (orderRefunded) return true

        return confirmsCancelledPurchase(
            packageName = packageName,
            purchaseToken = purchaseToken,
            expectedOrderId = expectedOrderId,
            expectedProductId = expectedProductId
        )
    }
    suspend fun confirmsRefundedOrder(
        packageName: String,
        purchaseToken: String,
        expectedOrderId: String,
        expectedProductId: String
    ): Boolean {
        require(packageName.isNotBlank())
        require(purchaseToken.isNotBlank())
        require(expectedOrderId.isNotBlank())
        require(expectedProductId.isNotBlank())

        check(isConfigured()) {
            "Google Play service account is not configured"
        }

        val encodedPackage = URLEncoder.encode(
            packageName, Charsets.UTF_8
        ).replace("+", "%20")

        val encodedOrderId = URLEncoder.encode(
            expectedOrderId, Charsets.UTF_8
        ).replace("+", "%20")

        val uri = URI.create(
            "https://androidpublisher.googleapis.com/androidpublisher/v3/" +
                    "applications/$encodedPackage/orders/$encodedOrderId"
        )

        val accessToken = getAccessToken()

        val request = HttpRequest.newBuilder(uri)
            .header("Authorization", "Bearer $accessToken")
            .timeout(java.time.Duration.ofSeconds(15))
            .GET()
            .build()

        return withContext(Dispatchers.IO) {
            val response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString()
            )

            if (response.statusCode() != 200) {
                throw java.io.IOException(
                    "Google Play order lookup returned HTTP ${response.statusCode()}"
                )
            }

            val order = json.parseToJsonElement(
                response.body()
            ).jsonObject

            val state = order["state"]?.jsonPrimitive?.content
            val orderId = order["orderId"]?.jsonPrimitive?.content
            val token = order["purchaseToken"]?.jsonPrimitive?.content

            val matchesProduct = order["lineItems"]?.jsonArray?.any { item ->
                item.jsonObject["productId"]?.jsonPrimitive?.content ==
                        expectedProductId
            } == true

            state == "REFUNDED" &&
                    orderId == expectedOrderId &&
                    token == purchaseToken &&
                    matchesProduct
        }
    }
    suspend fun confirmsCancelledPurchase(
        packageName: String,
        purchaseToken: String,
        expectedOrderId: String,
        expectedProductId: String
    ): Boolean {
        require(packageName.isNotBlank())
        require(purchaseToken.isNotBlank())
        require(expectedOrderId.isNotBlank())
        require(expectedProductId.isNotBlank())
        check(isConfigured()) { "Google Play service account is not configured" }

        val encodedPackage = URLEncoder.encode(packageName, Charsets.UTF_8)
            .replace("+", "%20")
        val encodedToken = URLEncoder.encode(purchaseToken, Charsets.UTF_8)
            .replace("+", "%20")
        val uri = URI.create(
            "https://androidpublisher.googleapis.com/androidpublisher/v3/" +
                    "applications/$encodedPackage/purchases/productsv2/tokens/$encodedToken"
        )

        val accessToken = getAccessToken()
        val request = HttpRequest.newBuilder(uri)
            .header("Authorization", "Bearer $accessToken")
            .timeout(java.time.Duration.ofSeconds(15))
            .GET()
            .build()

        return withContext(Dispatchers.IO) {
            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) {
                throw java.io.IOException(
                    "Google Play purchase lookup returned HTTP ${response.statusCode()}"
                )
            }

            val purchase = json.parseToJsonElement(response.body()).jsonObject
            val state = purchase["purchaseStateContext"]?.jsonObject
                ?.get("purchaseState")?.jsonPrimitive?.content
            val orderId = purchase["orderId"]?.jsonPrimitive?.content
            val matchesProduct = purchase["productLineItem"]?.jsonArray?.any { item ->
                item.jsonObject["productId"]?.jsonPrimitive?.content == expectedProductId
            } == true

            state == "CANCELLED" && orderId == expectedOrderId && matchesProduct
        }
    }

    private suspend fun getAccessToken(): String {
        val now = Instant.now()
        val cached = cachedAccessToken
        if (cached != null && now.isBefore(cachedAccessTokenExpiry)) return cached

        val account = json.decodeFromString<ServiceAccount>(serviceAccountJson)
        val clientEmail = account.client_email ?: error("service account missing client_email")
        val privateKeyPem = account.private_key ?: error("service account missing private_key")
        val tokenUri = account.token_uri ?: "https://oauth2.googleapis.com/token"

        val assertion = buildJwtAssertion(clientEmail, privateKeyPem, tokenUri)

        val form = "grant_type=" + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", "UTF-8") +
            "&assertion=" + URLEncoder.encode(assertion, "UTF-8")

        return withContext(Dispatchers.IO) {
            val request = HttpRequest.newBuilder()
                .uri(URI.create(tokenUri))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(java.time.Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build()

            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() !in 200..299) {
                throw java.io.IOException(
                    "Failed to obtain Google Play access token (HTTP ${response.statusCode()})"
                )
            }
            val obj = json.parseToJsonElement(response.body()).jsonObject
            val accessToken = obj["access_token"]?.jsonPrimitive?.content
                ?: error("Google token response missing access_token")
            val expiresIn = obj["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 3600L
            cachedAccessTokenExpiry = Instant.now().plusSeconds((expiresIn - 60).coerceAtLeast(60))
            cachedAccessToken = accessToken
            accessToken
        }
    }

    private fun buildJwtAssertion(clientEmail: String, privateKeyPem: String, tokenUri: String): String {
        val privateKey = loadRsaPrivateKey(privateKeyPem)
        val now = Instant.now()
        val claims = JWTClaimsSet.Builder()
            .issuer(clientEmail)
            .claim("scope", "https://www.googleapis.com/auth/androidpublisher")
            .audience(tokenUri)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(3600)))
            .build()

        val jwt = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).build(), claims)
        jwt.sign(RSASSASigner(privateKey))
        return jwt.serialize()
    }

    private fun loadRsaPrivateKey(pem: String): PrivateKey {
        val clean = pem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace(Regex("\\s"), "")
        val keyBytes = Base64.getDecoder().decode(clean)
        val keySpec = PKCS8EncodedKeySpec(keyBytes)
        return KeyFactory.getInstance("RSA").generatePrivate(keySpec)
    }
}
