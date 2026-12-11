package com.calmed.calmedbackend.payment.google

import com.calmed.calmedbackend.config.GooglePlayConfig
import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

class GoogleRtdnTokenVerifier(private val config: GooglePlayConfig) {

    private val jsonFactory = GsonFactory.getDefaultInstance()

    private val verifier by lazy {
        GoogleIdTokenVerifier.Builder(NetHttpTransport(), jsonFactory)
            .setAudience(listOf(config.rtdnAudience))
            .build()
    }

    suspend fun verify(bearerToken: String): Boolean {
        if (!config.rtdnEnabled ||
            config.rtdnAudience.isBlank() ||
            config.rtdnServiceAccountEmail.isBlank() ||
            bearerToken.isBlank()
        ) {
            return false
        }

        return withContext(Dispatchers.IO) {
            val token = try {
                GoogleIdToken.parse(jsonFactory, bearerToken)
            } catch (_: IllegalArgumentException) {
                return@withContext false
            } catch (_: IOException) {
                return@withContext false
            }

            val payload = token.payload
            if (payload.expirationTimeSeconds == null ||
                payload.issuedAtTimeSeconds == null ||
                token.header.algorithm != "RS256"
            ) {
                return@withContext false
            }

            verifier.verify(token) &&
                    payload.email == config.rtdnServiceAccountEmail &&
                    payload.emailVerified == true
        }
    }
}