package com.calmed.calmedbackend

import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.auth.apple.AppleAuthNonceService
import com.calmed.calmedbackend.auth.apple.AppleClaims
import com.calmed.calmedbackend.auth.apple.AppleIdTokenVerifier
import com.calmed.calmedbackend.config.JwtConfig
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.joined.UserJoined
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredential
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredentialType
import com.calmed.calmedbackend.service.implementation.AuthService
import com.calmed.calmedbackend.service.specification.*
import io.ktor.http.HttpStatusCode
import io.mockk.*
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class AppleEmailVerificationTest {

    companion object {

        private const val DB_URL =
            "jdbc:postgresql://127.0.0.1:55432/calmed_nonce_test"

        private const val DB_USER = "nonce_test"

        @JvmStatic
        @BeforeAll
        fun setupDatabase() {

            check(System.getenv("NONCE_TEST_DB_URL") == DB_URL)
            check(System.getenv("NONCE_TEST_DB_USER") == DB_USER)

            val password = System.getenv("NONCE_TEST_DB_PASSWORD")
                ?: error("Missing test database password")

            Flyway.configure()
                .dataSource(DB_URL, DB_USER, password)
                .locations("classpath:db/migration")
                .load()
                .migrate()

            Database.connect(
                url = DB_URL,
                driver = "org.postgresql.Driver",
                user = DB_USER,
                password = password
            )
        }
    }

    private val userId = UUID.randomUUID()
    private val email = "apple-test@example.com"
    private val appleSub = "apple-test-sub"
    private val nonce = "test-nonce"
    private val attemptId = UUID.randomUUID().toString()

    private val userService = mockk<IUserService>()
    private val credentialService = mockk<IAuthCredentialService>()
    private val refreshService = mockk<IRefreshTokenService>()
    private val userInfoService = mockk<IUserInfoTicsService>()
    private val programService = mockk<IUserProgramService>()
    private val progressService = mockk<IUserExerciseProgressService>()
    private val nonceService = mockk<AppleAuthNonceService>()
    private val verifier = mockk<AppleIdTokenVerifier>()

    private val jwtConfig = JwtConfig(
        accessAlg = Algorithm.HMAC512(UUID.randomUUID().toString()),
        refreshAlg = Algorithm.HMAC512(UUID.randomUUID().toString()),
        emailVerificationAlg = Algorithm.HMAC512(UUID.randomUUID().toString()),
        passwordResetAlg = Algorithm.HMAC512(UUID.randomUUID().toString()),
        iss = "calmed-test",
        aud = "calmed-test",
        accessTtl = Duration.ofMinutes(15),
        refreshTtl = Duration.ofDays(30),
        emailVerificationTtl = Duration.ofHours(24),
        passwordResetTtl = Duration.ofMinutes(15)
    )

    private lateinit var service: AuthService

    private val existingUser = UserJoined(
        id = userId,
        email = email,
        username = "apple-test",
        profileImageUrl = null,
        isEmailVerified = true,
        isOnboarded = false,
        confirmOverEighteen = false,
        createdAt = Instant.now(),
        updatedAt = Instant.now()
    )

    @BeforeEach
    fun setup() {

        service = AuthService(
            userService,
            credentialService,
            refreshService,
            userInfoService,
            programService,
            progressService,
            jwtConfig,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            nonceService,
            verifier
        )

        coEvery {
            nonceService.validateAndConsume(attemptId, nonce)
        } returns true

        coEvery {
            credentialService.findRawByProviderUserIdAndType(
                appleSub,
                AuthCredentialType.APPLE
            )
        } returns null
    }

    private fun mockAppleClaims(
        appleEmail: String?,
        verified: Boolean?
    ) {
        coEvery {
            verifier.verify("test-token")
        } returns AppleClaims(
            iss = "https://appleid.apple.com",
            aud = "test-client",
            sub = appleSub,
            email = appleEmail,
            emailVerified = verified,
            nonce = nonce
        )
    }

    private suspend fun login() =
        service.loginWithApple(
            identityToken = "test-token",
            nonce = nonce,
            attemptId = attemptId
        )

    private fun assertFailure(
        result: AppResult<*>,
        expectedStatus: HttpStatusCode
    ) {
        assertTrue(result is AppResult.Failure)

        assertEquals(
            expectedStatus,
            (result as AppResult.Failure).httpStatusCode
        )
    }

    private fun verifyNoAccountCreation() {
        coVerify(exactly = 0) {
            userService.create(any())
        }

        coVerify(exactly = 0) {
            credentialService.create(any())
        }

        coVerify(exactly = 0) {
            refreshService.create(any())
        }
    }

    @Test
    fun unverifiedEmailIsRejected() {
        runBlocking {
            mockAppleClaims(email, false)

            assertFailure(login(), HttpStatusCode.Unauthorized)

            verifyNoAccountCreation()
        }
    }

    @Test
    fun missingEmailVerificationIsRejected() {
        runBlocking {
            mockAppleClaims(email, null)

            assertFailure(login(), HttpStatusCode.Unauthorized)

            verifyNoAccountCreation()
        }
    }

    @Test
    fun newAppleUserWithoutEmailIsRejected() {
        runBlocking {
            mockAppleClaims(null, true)

            assertFailure(login(), HttpStatusCode.Unauthorized)

            verifyNoAccountCreation()
        }
    }

    @Test
    fun blankEmailIsRejected() {
        runBlocking {
            mockAppleClaims("   ", true)

            assertFailure(login(), HttpStatusCode.Unauthorized)

            verifyNoAccountCreation()
        }
    }

    @Test
    fun verifiedEmailCannotAutomaticallyLinkExistingAccount() {
        runBlocking {
            mockAppleClaims(email, true)

            coEvery {
                userService.getByEmail(email)
            } returns AppResult.Success(existingUser)

            assertFailure(login(), HttpStatusCode.Conflict)

            verifyNoAccountCreation()
        }
    }

    @Test
    fun unverifiedEmailCannotLinkExistingAccount() {
        runBlocking {
            mockAppleClaims(email, false)

            coEvery {
                userService.getByEmail(email)
            } returns AppResult.Success(existingUser)

            assertFailure(login(), HttpStatusCode.Unauthorized)

            coVerify(exactly = 0) {
                userService.getByEmail(any())
            }

            verifyNoAccountCreation()
        }
    }

    @Test
    fun databaseFailureDoesNotCreateNewUser() {
        runBlocking {
            mockAppleClaims(email, true)

            coEvery {
                userService.getByEmail(email)
            } returns AppResult.Failure(
                HttpStatusCode.InternalServerError,
                "Test database error"
            )

            assertFailure(
                login(),
                HttpStatusCode.InternalServerError
            )

            verifyNoAccountCreation()
        }
    }

    @Test
    fun existingAppleUserCanLoginWithoutEmail() {
        runBlocking {
            mockAppleClaims(null, null)

            val credential = AuthCredential.createNew(
                userId = userId,
                type = AuthCredentialType.APPLE,
                passwordHash = null,
                providerUserId = appleSub
            )

            coEvery {
                credentialService.findRawByProviderUserIdAndType(
                    appleSub,
                    AuthCredentialType.APPLE
                )
            } returns credential

            coEvery {
                userService.getById(userId)
            } returns AppResult.Success(existingUser)

            coEvery {
                refreshService.create(any())
            } returns AppResult.Success(mockk())

            val result = login()

            assertTrue(result is AppResult.Success)

            coVerify(exactly = 0) {
                userService.getByEmail(any())
            }

            coVerify(exactly = 0) {
                userService.create(any())
            }

            coVerify(exactly = 0) {
                credentialService.create(any())
            }

            coVerify(exactly = 1) {
                refreshService.create(any())
            }
        }
    }

    @Test
    fun verifiedEmailCanCreateNewAppleAccount() {
        runBlocking {
            mockAppleClaims(email, true)

            coEvery {
                userService.getByEmail(email)
            } returns AppResult.Failure(
                HttpStatusCode.NotFound,
                "User not found"
            )

            coEvery {
                userService.create(any())
            } returns AppResult.Success(existingUser)

            coEvery {
                credentialService.create(any())
            } returns AppResult.Success(mockk())

            coEvery {
                userInfoService.create(any())
            } returns AppResult.Success(mockk())

            coEvery {
                programService.create(any())
            } returns AppResult.Success(mockk())

            coEvery {
                progressService.initializeUserProgress(any(), any())
            } returns AppResult.Success(Unit)

            coEvery {
                refreshService.create(any())
            } returns AppResult.Success(mockk())

            val result = login()

            assertTrue(result is AppResult.Success)

            coVerify(exactly = 1) {
                userService.create(match {
                    it.email == email && it.isEmailVerified
                })
            }

            coVerify(exactly = 1) {
                credentialService.create(match {
                    it.userId == userId &&
                            it.providerUserId == appleSub &&
                            it.type == AuthCredentialType.APPLE
                })
            }

            coVerify(exactly = 1) {
                refreshService.create(any())
            }
        }
    }
}