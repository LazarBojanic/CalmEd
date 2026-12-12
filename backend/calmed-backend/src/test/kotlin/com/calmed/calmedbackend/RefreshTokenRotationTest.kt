package com.calmed.calmedbackend

import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.raw.refreshtoken.RefreshToken
import com.calmed.calmedbackend.model.raw.user.User
import com.calmed.calmedbackend.repository.implementation.RefreshTokenRepository
import com.calmed.calmedbackend.repository.implementation.UserRepository
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.Duration
import java.util.UUID

class RefreshTokenRotationTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun setupDatabase() {
            AppleAuthNonceServiceTest.setupDatabase()
        }
    }

    @Test
    fun rotationPersistsReplacementTokenId() {
        runBlocking {
            val users = UserRepository()
            val tokens = RefreshTokenRepository()

            val suffix = UUID.randomUUID().toString().take(12)

            val user = User.createNew(
                email = "rotation-$suffix@example.com",
                username = "rotation-$suffix",
                isEmailVerified = true,
                isOnboarded = false
            )

            val now = Instant.now()

            val oldToken = RefreshToken.createNew(
                replacedBy = null,
                userId = user.id,
                tokenHash = "test-old-$suffix",
                issuedAt = now,
                expiresAt = now.plus(Duration.ofDays(30)),
                revokedAt = null
            )

            val newToken = RefreshToken.createNew(
                replacedBy = null,
                userId = user.id,
                tokenHash = "test-new-$suffix",
                issuedAt = now,
                expiresAt = now.plus(Duration.ofDays(30)),
                revokedAt = null
            )

            try {
                withTransaction {
                    checkNotNull(users.create(user))
                    checkNotNull(tokens.create(oldToken))
                    checkNotNull(tokens.create(newToken))

                    val revokedToken = oldToken.copy(
                        replacedBy = newToken.id,
                        revokedAt = Instant.now(),
                        updatedAt = Instant.now()
                    )

                    checkNotNull(tokens.update(revokedToken))
                }

                withTransaction {
                    val storedOld = checkNotNull(
                        tokens.findById(oldToken.id)
                    )

                    val storedNew = checkNotNull(
                        tokens.findById(newToken.id)
                    )

                    assertNotNull(storedOld.revokedAt)
                    assertEquals(
                        newToken.id,
                        storedOld.replacedBy,
                        "Replacement token ID must be persisted"
                    )

                    assertFalse(storedOld.isActive())

                    assertNull(storedNew.revokedAt)
                    assertNull(storedNew.replacedBy)
                    assertTrue(storedNew.isActive())
                }
            } finally {
                withTransaction {
                    tokens.deleteByUserId(user.id)
                    users.delete(user.id)
                }
            }
        }
    }
}