package com.calmed.calmedbackend

import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.config.JwtConfig
import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredential
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredentialType
import com.calmed.calmedbackend.model.raw.user.User
import com.calmed.calmedbackend.repository.implementation.AuthCredentialRepository
import com.calmed.calmedbackend.repository.implementation.UserRepository
import com.calmed.calmedbackend.service.implementation.AuthCredentialService
import com.calmed.calmedbackend.service.implementation.AuthService
import com.calmed.calmedbackend.service.implementation.UserService
import com.calmed.calmedbackend.service.specification.IRefreshTokenService
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class PasswordResetTokenTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun setupDatabase() {
            AppleAuthNonceServiceTest.setupDatabase()
        }
    }

    @Test
    fun failedRevocationRollsBackPasswordAndAllowsExactlyOneSuccessfulRetry() {
        runResetScenario(concurrentRetry = false)
    }

    @Test
    fun concurrentResetsWithSameTokenAllowOnlyOnePasswordChange() {
        runResetScenario(concurrentRetry = true)
    }

    private fun runResetScenario(concurrentRetry: Boolean) {
        runBlocking {
            val users = UserRepository()
            val credentials = AuthCredentialRepository()
            val userService = UserService(users)
            val refreshService = mockk<IRefreshTokenService>()

            val testAlgorithm = Algorithm.HMAC512(
                UUID.randomUUID().toString() + UUID.randomUUID().toString()
            )
            val jwtConfig = mockk<JwtConfig> {
                every { passwordResetAlg } returns testAlgorithm
                every { passwordResetTtl } returns Duration.ofMinutes(15)
                every { iss } returns "calmed-reset-test"
                every { aud } returns "calmed-reset-test"
            }

            val service = AuthService(
                userService,
                AuthCredentialService(credentials, userService),
                refreshService,
                mockk(), mockk(), mockk(),
                jwtConfig,
                mockk(), mockk(), mockk(),
                mockk(), mockk()
            )

            val suffix = UUID.randomUUID().toString().take(12)
            val user = User.createNew(
                email = "reset-$suffix@example.com",
                username = "reset-$suffix",
                isEmailVerified = true,
                isOnboarded = false
            )

            val oldHash = successValue(service.hashTextBCrypt("Old-Password-74!"))
            val credential = AuthCredential.createNew(
                userId = user.id,
                type = AuthCredentialType.BASIC,
                passwordHash = oldHash,
                providerUserId = null
            )

            withTransaction {
                checkNotNull(users.create(user))
                checkNotNull(credentials.create(credential))
            }

            suspend fun readStoredHash(): String = withTransaction {
                checkNotNull(credentials.findById(credential.id)?.passwordHash)
            }

            try {
                val token = successValue(
                    service.generatePasswordResetToken(user.id, user.email)
                )
                val newPassword = "New-Password-85!"

                coEvery {
                    refreshService.revokeAllByUserId(user.id, null)
                } returns AppResult.Failure(
                    HttpStatusCode.InternalServerError,
                    "Test revocation failure"
                )

                assertFailureStatus(
                    service.resetPassword(token, newPassword),
                    HttpStatusCode.InternalServerError
                )
                assertEquals(oldHash, readStoredHash())

                coEvery {
                    refreshService.revokeAllByUserId(user.id, null)
                } returns AppResult.Success(Unit)

                val winningPassword = if (concurrentRetry) {
                    coroutineScope {
                        val passwords = listOf(newPassword, "Parallel-Password-96!")
                        val start = CompletableDeferred<Unit>()
                        val ready = passwords.map { CompletableDeferred<Unit>() }

                        val requests = passwords.mapIndexed { index, password ->
                            async(Dispatchers.IO) {
                                ready[index].complete(Unit)
                                start.await()
                                password to service.resetPassword(token, password)
                            }
                        }

                        ready.awaitAll()
                        start.complete(Unit)
                        val results = requests.awaitAll()

                        val successes = results.filter { it.second is AppResult.Success }
                        val failures = results.filter { it.second is AppResult.Failure }

                        assertEquals(1, successes.size, "Tačno jedan reset mora uspeti")
                        assertEquals(1, failures.size, "Drugi reset mora biti odbijen")
                        assertFailureStatus(failures.single().second, HttpStatusCode.Unauthorized)

                        successes.single().first
                    }
                } else {
                    successValue(service.resetPassword(token, newPassword))
                    newPassword
                }
                val hashAfterSuccess = readStoredHash()
                assertNotEquals(oldHash, hashAfterSuccess)
                assertTrue(
                    at.favre.lib.crypto.bcrypt.BCrypt.verifyer()
                        .verify(winningPassword.toCharArray(), hashAfterSuccess)
                        .verified
                )

                assertFailureStatus(
                    service.resetPassword(token, "Another-Password-96!"),
                    HttpStatusCode.Unauthorized
                )
                assertEquals(hashAfterSuccess, readStoredHash())

                coVerify(exactly = 2) {
                    refreshService.revokeAllByUserId(user.id, null)
                }
            } finally {
                withTransaction {
                    credentials.delete(credential.id)
                    users.delete(user.id)
                }
            }
        }
    }

    private fun <T> successValue(result: AppResult<T>): T =
        when (result) {
            is AppResult.Success -> result.data
            is AppResult.Failure -> throw AssertionError(
                "Očekivan uspeh, dobijeno ${result.httpStatusCode}: ${result.message}"
            )
        }

    private fun assertFailureStatus(result: AppResult<*>, expected: HttpStatusCode) {
        assertTrue(result is AppResult.Failure, "Očekivana greška $expected")
        assertEquals(expected, (result as AppResult.Failure).httpStatusCode)
    }
}