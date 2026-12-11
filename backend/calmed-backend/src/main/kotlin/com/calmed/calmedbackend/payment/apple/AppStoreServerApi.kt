package com.calmed.calmedbackend.payment.apple

import com.apple.itunes.storekit.model.Environment
import com.apple.itunes.storekit.model.ResponseBodyV2DecodedPayload
import com.apple.itunes.storekit.verification.SignedDataVerifier
import com.calmed.calmedbackend.util.EcPrivateKeyLoader
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.Date
import java.time.Duration

data class VerifiedAppleTransaction(
    val transactionId: String,
    val originalTransactionId: String,
    val bundleId: String,
    val productId: String,
    val type: String,
    val environment: String?,
    val revocationDate: Long?,
    val signedDate: Long? = null
)


class AppStoreServerApi(
    private val issuerId: String,
    private val keyId: String,
    private val privateKeyPem: String,
    private val bundleId: String,
    private val appAppleId: Long?
) {
    private val logger = LoggerFactory.getLogger(AppStoreServerApi::class.java)

    private val httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    private fun createSignedDataVerifier(
        environment: Environment
    ): SignedDataVerifier {
        val appleRootCertificate = requireNotNull(
            javaClass.getResourceAsStream("/apple/AppleRootCA-G3.cer")
        ) {
            "Apple Root CA G3 certificate not found"
        }

        return appleRootCertificate.use { certificate ->
            SignedDataVerifier(
                setOf(certificate),
                bundleId,
                appAppleId,
                environment,
                true
            )
        }
    }
    suspend fun verifyNotification(
        signedPayload: String,
        environment: Environment
    ): ResponseBodyV2DecodedPayload? =
        withContext(Dispatchers.IO) {
            try {
                createSignedDataVerifier(environment)
                    .verifyAndDecodeNotification(signedPayload)
            } catch (e: Exception) {
                logger.warn(
                    "Failed to verify Apple server notification",
                    e
                )
                null
            }
        }
    suspend fun verifyNotificationTransaction(
        signedTransactionInfo: String,
        environment: Environment
    ): VerifiedAppleTransaction? =
        withContext(Dispatchers.IO) {
            verifyJws(signedTransactionInfo, environment)
        }
    private val productionBase = "https://api.storekit.itunes.apple.com"
    private val sandboxBase = "https://api.storekit-sandbox.itunes.apple.com"

    fun isConfigured(): Boolean =
        issuerId.isNotBlank() && issuerId != "placeholder" &&
            keyId.isNotBlank() && keyId != "placeholder" &&
            privateKeyPem.isNotBlank() && privateKeyPem != "placeholder" &&
            bundleId.isNotBlank() && bundleId != "placeholder"


    suspend fun getVerifiedTransaction(
        transactionId: String
    ): VerifiedAppleTransaction? {
        require(isConfigured()) {
            "Apple App Store Server API is not configured"
        }

        val productionJws = productionGetTransaction(transactionId)

        if (productionJws != null) {
            return withContext(Dispatchers.IO) {
                verifyJws(productionJws, Environment.PRODUCTION)
            }
        }

        val sandboxJws = sandboxGetTransaction(transactionId)
            ?: return null

        return withContext(Dispatchers.IO) {
            verifyJws(sandboxJws, Environment.SANDBOX)
        }
    }

    private suspend fun productionGetTransaction(transactionId: String): String? =
        call(productionBase, transactionId)

    private suspend fun sandboxGetTransaction(transactionId: String): String? =
        call(sandboxBase, transactionId)

    private suspend fun call(baseUrl: String, transactionId: String): String? {
        val token = generateServerToken()
        return withContext(Dispatchers.IO) {
            val request = HttpRequest.newBuilder()
                .uri(URI.create("$baseUrl/inApps/v1/transactions/$transactionId"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer $token")
                .GET()
                .build()

            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() == 404) {
                return@withContext null
            }
            if (response.statusCode() !in 200..299) {
                logger.warn("App Store Server API returned {}: {}", response.statusCode(), response.body())
                return@withContext null
            }
            val obj = json.parseToJsonElement(response.body()).jsonObject
            obj["signedTransactionInfo"]?.jsonPrimitive?.content
        }
    }

    private fun verifyJws(
        jws: String,
        environment: Environment
    ): VerifiedAppleTransaction? {
        return try {
            val verifier = createSignedDataVerifier(environment)
            val transaction = verifier.verifyAndDecodeTransaction(jws)

            VerifiedAppleTransaction(
                transactionId = transaction.transactionId ?: "",
                originalTransactionId = transaction.originalTransactionId ?: "",
                bundleId = transaction.bundleId ?: "",
                productId = transaction.productId ?: "",
                type = transaction.type?.value ?: "",
                environment = transaction.environment?.value,
                revocationDate = transaction.revocationDate,
                signedDate = transaction.signedDate
            )
        } catch (e: Exception) {
            logger.warn("Failed to verify Apple transaction JWS", e)
            null
        }
    }

    private fun generateServerToken(): String {
        val now = Instant.now()
        val claims = JWTClaimsSet.Builder()
            .issuer(issuerId)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(20 * 60)))
            .audience("appstoreconnect-v1")
            .claim("bid", bundleId)
            .build()

        val header = JWSHeader.Builder(JWSAlgorithm.ES256)
            .keyID(keyId)
            .type(JOSEObjectType.JWT)
            .build()

        val jwt = SignedJWT(header, claims)
        jwt.sign(ECDSASigner(EcPrivateKeyLoader.load(privateKeyPem)))
        return jwt.serialize()
    }
}
