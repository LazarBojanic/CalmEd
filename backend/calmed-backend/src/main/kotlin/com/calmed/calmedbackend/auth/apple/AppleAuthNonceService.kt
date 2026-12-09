package com.calmed.calmedbackend.auth.apple

import com.calmed.calmedbackend.model.raw.appleauthnonce.AppleAuthNonceTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID

class AppleAuthNonceService {

    private val secureRandom = SecureRandom()

    private companion object {
        const val NONCE_TTL_MINUTES = 10L
        const val NONCE_SIZE_BYTES = 32
    }

    data class AppleAuthAttempt(
        val attemptId: String,
        val nonce: String
    )

    suspend fun generateNonce(): AppleAuthAttempt {
        val randomBytes = ByteArray(NONCE_SIZE_BYTES)
        secureRandom.nextBytes(randomBytes)

        val nonce = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(randomBytes)

        val attemptId = UUID.randomUUID()
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val hash = hashNonce(nonce)

        suspendTransaction {
            AppleAuthNonceTable.insert {
                it[id] = attemptId
                it[nonceHash] = hash
                it[createdAt] = now
                it[expiresAt] = now.plusMinutes(NONCE_TTL_MINUTES)
            }
        }

        return AppleAuthAttempt(
            attemptId = attemptId.toString(),
            nonce = nonce
        )
    }

    suspend fun validateAndConsume(
        attemptId: String?,
        nonce: String?
    ): Boolean {

        if (attemptId.isNullOrBlank() || attemptId.length != 36) {
            return false
        }

        if (nonce.isNullOrBlank() || nonce.length > 256) {
            return false
        }

        val parsedAttemptId = try {
            UUID.fromString(attemptId)
        } catch (_: IllegalArgumentException) {
            return false
        }

        val hash = hashNonce(nonce)

        return suspendTransaction {
            val now = OffsetDateTime.now(ZoneOffset.UTC)

            val updatedRows = AppleAuthNonceTable.update({
                (AppleAuthNonceTable.id eq parsedAttemptId) and
                        (AppleAuthNonceTable.nonceHash eq hash) and
                        (AppleAuthNonceTable.expiresAt greater now) and
                        AppleAuthNonceTable.consumedAt.isNull()
            }) {
                it[consumedAt] = now
            }

            updatedRows == 1
        }
    }

    suspend fun cleanupExpired(): Int {
        val now = OffsetDateTime.now(ZoneOffset.UTC)

        return suspendTransaction {
            AppleAuthNonceTable.deleteWhere {
                expiresAt lessEq now
            }
        }
    }

    private fun hashNonce(nonce: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(nonce.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}