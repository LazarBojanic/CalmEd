package com.calmed.calmedbackend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.config.JwtConfig
import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.LoginDto
import com.calmed.calmedbackend.model.dto.request.RefreshDto
import com.calmed.calmedbackend.model.dto.response.TokenPairDto
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredential
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredentialType
import com.calmed.calmedbackend.model.raw.refreshtoken.RefreshToken
import com.calmed.calmedbackend.model.raw.user.User
import com.calmed.calmedbackend.repository.implementation.AuthCredentialRepository
import com.calmed.calmedbackend.repository.implementation.RefreshTokenRepository
import com.calmed.calmedbackend.repository.implementation.UserRepository
import com.calmed.calmedbackend.service.implementation.AccountDeletionService
import com.calmed.calmedbackend.service.implementation.AuthCredentialService
import com.calmed.calmedbackend.service.implementation.AuthService
import com.calmed.calmedbackend.service.implementation.RefreshTokenService
import com.calmed.calmedbackend.service.implementation.UserService
import io.ktor.http.HttpStatusCode
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class AuthSessionConcurrencyTest {

    companion object {
        private const val OLD_PASSWORD = "Old-Password-74!"
        private const val NEW_PASSWORD = "New-Password-85!"

        @JvmStatic
        @BeforeAll
        fun setupDatabase() {
            AppleAuthNonceServiceTest.setupDatabase()
        }
    }

    @Test
    fun normalRefreshRevokesOldTokenAndPersistsReplacement() {
        runBlocking {
            withFixture {
                val original = login()
                val rotated = success(refresh(original))

                val old = row(original)
                assertNotNull(old.revokedAt)
                assertEquals(id(rotated), old.replacedBy)
                assertOnlyActive(rotated)
                assertNotEquals(id(original), id(rotated))
            }
        }
    }

    @Test
    fun retryWithinGraceRevokesPreviousReplacementWithoutExtendingOriginalGrace() {
        runBlocking {
            withFixture {
                val original = login()
                val first = success(refresh(original))
                val originalRevokedAt = backdateRevocation(original, 20)

                val retry = success(refresh(original))

                assertEquals(originalRevokedAt, row(original).revokedAt)
                assertEquals(id(retry), row(original).replacedBy)
                assertNotNull(row(first).revokedAt)
                assertEquals(id(retry), row(first).replacedBy)
                assertOnlyActive(retry)
                assertEquals(3, rows().size)
            }
        }
    }

    @Test
    fun reuseOutsideGraceRevokesAllSessionsAndDoesNotCreateToken() {
        runBlocking {
            withFixture {
                val original = login()
                val rotated = success(refresh(original))
                login() // Independent session belonging to the same user.
                backdateRevocation(original, 120)

                assertFailure(refresh(original), HttpStatusCode.Unauthorized)
                assertEquals(3, rows().size)
                assertNoActive()
                assertTrue(rows().all { it.replacedBy == null })
                assertNotNull(row(rotated).revokedAt)
            }
        }
    }

    @Test
    fun olderTokenCannotBranchAfterItsReplacementHasRotated() {
        runBlocking {
            withFixture {
                val first = login()
                val second = success(refresh(first))
                val third = success(refresh(second))

                assertFailure(refresh(first), HttpStatusCode.Unauthorized)
                assertOnlyActive(third)
                assertEquals(3, rows().size)
            }
        }
    }

    @Test
    fun concurrentRefreshRequestsLeaveExactlyOneActiveReplacement() {
        runBlocking {
            withFixture {
                val original = login()
                val (left, right) = race(
                    { refresh(original) },
                    { refresh(original) }
                )

                val first = success(left)
                val second = success(right)
                assertNotEquals(id(first), id(second))
                val stored = rows()
                assertEquals(3, stored.size)
                val active = stored.filter { it.isActive() }.single()
                assertTrue(active.id in setOf(id(first), id(second)))
                assertEquals(active.id, row(original).replacedBy)
                val superseded = stored.single {
                    it.id != id(original) && it.id != active.id
                }
                assertNotNull(superseded.revokedAt)
                assertEquals(active.id, superseded.replacedBy)
            }
        }
    }

    @Test
    fun logoutClearsGraceAndOldTokenCannotRevokeNewLogin() {
        runBlocking {
            withFixture {
                val original = login()
                val rotated = success(refresh(original))

                success(auth.logout(user.id))
                assertNoActive()
                assertTrue(rows().all { it.replacedBy == null })

                val fresh = login()
                assertFailure(refresh(original), HttpStatusCode.Unauthorized)
                assertFailure(refresh(rotated), HttpStatusCode.Unauthorized)
                assertOnlyActive(fresh)
                assertEquals(3, rows().size)
            }
        }
    }

    @Test
    fun concurrentRefreshAndLogoutLeaveNoActiveSessions() {
        runBlocking {
            withFixture {
                val original = login()
                val (refreshResult, logoutResult) = race(
                    { refresh(original) },
                    { auth.logout(user.id) }
                )

                success(logoutResult)
                assertSuccessOrUnauthorized(refreshResult)
                assertNoActive()
                assertTrue(rows().all { it.replacedBy == null })
                assertFailure(refresh(original), HttpStatusCode.Unauthorized)
            }
        }
    }

    @Test
    fun concurrentRefreshAndPasswordResetLeaveNoOldSessions() {
        runBlocking {
            withFixture {
                val original = login()
                val resetToken = passwordResetToken()

                val (refreshResult, resetResult) = race(
                    { refresh(original) },
                    { auth.resetPassword(resetToken, NEW_PASSWORD) }
                )

                success(resetResult)
                assertSuccessOrUnauthorized(refreshResult)
                assertNoActive()
                assertTrue(rows().all { it.replacedBy == null })
                assertFailure(refresh(original), HttpStatusCode.Unauthorized)
                assertTrue(auth.login(loginDto(OLD_PASSWORD)) is AppResult.Failure)
                val newSession = login(NEW_PASSWORD)
                assertOnlyActive(newSession)
            }
        }
    }

    @Test
    fun concurrentOldPasswordLoginAndPasswordResetLeaveNoOldSessions() {
        runBlocking {
            withFixture {
                login()
                val resetToken = passwordResetToken()

                val (loginResult, resetResult) = race(
                    { auth.login(loginDto(OLD_PASSWORD)) },
                    { auth.resetPassword(resetToken, NEW_PASSWORD) }
                )

                success(resetResult)
                assertSuccessOrUnauthorized(loginResult)
                assertNoActive()
                assertTrue(auth.login(loginDto(OLD_PASSWORD)) is AppResult.Failure)
                assertOnlyActive(login(NEW_PASSWORD))
            }
        }
    }

    @Test
    fun concurrentRefreshAndAccountDeletionLeaveNoUserOrTokens() {
        runBlocking {
            withFixture {
                val original = login()
                // Auth/user/token storage is real PostgreSQL storage.
                // Unrelated account data is absent and its repositories are mocked.
                val deletion = AccountDeletionService(
                    users, tokens, credentials,
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                    mockk(relaxed = true)
                )

                val (refreshResult, deletionResult) = race(
                    { refresh(original) },
                    { deletion.deleteAccount(user.id) }
                )

                success(deletionResult)
                if (refreshResult is AppResult.Failure) {
                    assertTrue(
                        refreshResult.httpStatusCode in setOf(
                            HttpStatusCode.Unauthorized,
                            HttpStatusCode.NotFound
                        ),
                        "Unexpected refresh error: ${refreshResult.httpStatusCode}"
                    )
                }
                withTransaction {
                    assertNull(users.findById(user.id))
                    assertTrue(tokens.findAllByUserId(user.id).isEmpty())
                }
                val afterDeletion = refresh(original)
                assertTrue(afterDeletion is AppResult.Failure)
                assertTrue(
                    (afterDeletion as AppResult.Failure).httpStatusCode in setOf(
                        HttpStatusCode.Unauthorized,
                        HttpStatusCode.NotFound
                    )
                )
            }
        }
    }

    @Test
    fun expiredSignedTokenDoesNotRevokeValidSession() {
        runBlocking {
            withFixture {
                val active = login()
                val expired = success(
                    auth.generateRefreshToken(
                        user.id, user.email,
                        Instant.now().minus(Duration.ofDays(31))
                    )
                )

                assertFailure(
                    auth.refresh(RefreshDto(expired)),
                    HttpStatusCode.Unauthorized
                )
                assertOnlyActive(active)
                assertEquals(1, rows().size)
            }
        }
    }

    private class Fixture {
        val users = UserRepository()
        val credentials = AuthCredentialRepository()
        val tokens = RefreshTokenRepository()
        private val userService = UserService(users)
        private val refreshService = RefreshTokenService(tokens, userService)

        private val algorithm = Algorithm.HMAC512(
            UUID.randomUUID().toString() + UUID.randomUUID().toString()
        )

        private val jwtConfig = mockk<JwtConfig> {
            every { accessAlg } returns algorithm
            every { refreshAlg } returns algorithm
            every { passwordResetAlg } returns algorithm
            every { accessTtl } returns Duration.ofMinutes(15)
            every { refreshTtl } returns Duration.ofDays(30)
            every { passwordResetTtl } returns Duration.ofMinutes(15)
            every { iss } returns "calmed-session-test"
            every { aud } returns "calmed-session-test"
        }

        val auth = AuthService(
            userService,
            AuthCredentialService(credentials, userService),
            refreshService,
            mockk(), mockk(), mockk(),
            jwtConfig,
            mockk(), mockk(), mockk(),
            mockk(), mockk()
        )

        private val suffix = UUID.randomUUID().toString().take(12)
        val user = User.createNew(
            email = "session-$suffix@example.com",
            username = "session-$suffix",
            isEmailVerified = true,
            isOnboarded = false
        )

        private var credential: AuthCredential? = null
        private val resetIds = mutableListOf<UUID>()

        suspend fun setup() {
            val c = AuthCredential.createNew(
                userId = user.id,
                type = AuthCredentialType.BASIC,
                passwordHash = success(auth.hashTextBCrypt(OLD_PASSWORD)),
                providerUserId = null
            )
            credential = c
            withTransaction {
                checkNotNull(users.create(user))
                checkNotNull(credentials.create(c))
            }
        }

        suspend fun cleanup() {
            withTransaction {
                for (id in resetIds) {
                    // UUID is generated from our own signed JWT, not external input.
                    TransactionManager.current().exec(
                        "DELETE FROM public.used_password_reset_token WHERE jti = '$id'"
                    )
                }
                tokens.deleteByUserId(user.id)
                credential?.let { credentials.delete(it.id) }
                users.delete(user.id)
            }
        }

        fun loginDto(inputPassword: String): LoginDto = mockk {
            every { email } returns user.email
            every { password } returns inputPassword
        }

        suspend fun login(password: String = OLD_PASSWORD): TokenPairDto =
            success(auth.login(loginDto(password)))

        suspend fun refresh(pair: TokenPairDto): AppResult<TokenPairDto> =
            auth.refresh(RefreshDto(pair.refresh))

        suspend fun passwordResetToken(): String {
            val jwt = success(auth.generatePasswordResetToken(user.id, user.email))
            resetIds.add(UUID.fromString(JWT.decode(jwt).id))
            return jwt
        }

        suspend fun rows(): List<RefreshToken> = withTransaction {
            tokens.findAllByUserId(user.id)
        }

        suspend fun row(pair: TokenPairDto): RefreshToken = withTransaction {
            checkNotNull(tokens.findById(id(pair)))
        }

        suspend fun backdateRevocation(pair: TokenPairDto, seconds: Long): Instant {
            withTransaction {
                val stored = checkNotNull(tokens.findById(id(pair)))
                checkNotNull(stored.revokedAt)
                checkNotNull(
                    tokens.update(
                        stored.copy(revokedAt = Instant.now().minusSeconds(seconds))
                    )
                )
            }
            // Read after commit to account for PostgreSQL timestamp precision.
            return checkNotNull(row(pair).revokedAt)
        }

        suspend fun assertOnlyActive(pair: TokenPairDto) {
            assertEquals(listOf(id(pair)), rows().filter { it.isActive() }.map { it.id })
            assertNull(row(pair).replacedBy)
            assertNull(row(pair).revokedAt)
        }

        suspend fun assertNoActive() {
            assertTrue(rows().none { it.isActive() }, "An old session remains active")
        }
    }

    private suspend fun withFixture(block: suspend Fixture.() -> Unit) {
        val fixture = Fixture()
        try {
            fixture.setup()
            fixture.block()
        } finally {
            fixture.cleanup()
        }
    }

    private suspend fun <A, B> race(
        first: suspend () -> A,
        second: suspend () -> B
    ): Pair<A, B> = withTimeout(45_000L) {
        coroutineScope {
            val start = CompletableDeferred<Unit>()
            val firstReady = CompletableDeferred<Unit>()
            val secondReady = CompletableDeferred<Unit>()
            val left = async(Dispatchers.IO) {
                firstReady.complete(Unit)
                start.await()
                first()
            }
            val right = async(Dispatchers.IO) {
                secondReady.complete(Unit)
                start.await()
                second()
            }
            firstReady.await()
            secondReady.await()
            start.complete(Unit)
            left.await() to right.await()
        }
    }
}

private fun id(pair: TokenPairDto): UUID =
    UUID.fromString(JWT.decode(pair.refresh).id)

private fun <T> success(result: AppResult<T>): T = when (result) {
    is AppResult.Success -> result.data
    is AppResult.Failure -> throw AssertionError(
        "Expected success, got ${result.httpStatusCode}: ${result.message}"
    )
}

private fun assertFailure(result: AppResult<*>, expected: HttpStatusCode) {
    assertTrue(result is AppResult.Failure, "Expected failure: $expected")
    assertEquals(expected, (result as AppResult.Failure).httpStatusCode)
}

private fun assertSuccessOrUnauthorized(result: AppResult<*>) {
    if (result is AppResult.Failure) {
        assertEquals(HttpStatusCode.Unauthorized, result.httpStatusCode)
    }
}
