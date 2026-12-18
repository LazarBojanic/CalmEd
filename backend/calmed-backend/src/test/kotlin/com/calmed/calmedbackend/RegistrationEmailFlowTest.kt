package com.calmed.calmedbackend

import at.favre.lib.crypto.bcrypt.BCrypt
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.config.EmailConfig
import com.calmed.calmedbackend.config.JwtConfig
import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.RegisterDto
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredentialType
import com.calmed.calmedbackend.model.raw.usedpasswordresettoken.UsedPasswordResetTokenTable
import com.calmed.calmedbackend.repository.implementation.AuthCredentialRepository
import com.calmed.calmedbackend.repository.implementation.UserRepository
import com.calmed.calmedbackend.service.implementation.AuthCredentialService
import com.calmed.calmedbackend.service.implementation.AuthService
import com.calmed.calmedbackend.service.implementation.UserService
import com.calmed.calmedbackend.service.specification.IRefreshTokenService
import com.calmed.calmedbackend.service.specification.IUserExerciseProgressService
import com.calmed.calmedbackend.service.specification.IUserInfoTicsService
import com.calmed.calmedbackend.service.specification.IUserProgramService
import io.ktor.http.HttpStatusCode
import io.mailtrap.client.MailtrapClient
import io.mailtrap.config.MailtrapConfig
import io.mailtrap.factory.MailtrapClientFactory
import io.mailtrap.model.request.emails.MailtrapMail
import io.mailtrap.model.response.emails.SendResponse
import io.mockk.*
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated
import java.time.Duration
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Isolated PostgreSQL, real AuthService and credentials. No live mail or external accounts. */
@Isolated
class RegistrationEmailFlowTest {
    companion object {
        @JvmStatic
        @BeforeAll
        fun prepare() {
            // Reuse the project's guarded test-only Flyway and Exposed configuration.
            AppleAuthNonceServiceTest.setupDatabase()
        }
    }

    private fun <T> value(result: AppResult<T>, step: String): T = when (result) {
        is AppResult.Success -> result.data
        is AppResult.Failure -> throw AssertionError("$step failed: ${result.httpStatusCode} ${result.message}")
    }

    // register() only inspects the success/failure branch for these three services.
    private fun <T> unusedSuccess(): AppResult<T> = mockk<AppResult.Success<T>>()

    @Test
    fun registerVerifyAndResetOnce() {
        val suffix = UUID.randomUUID().toString().replace("-", "").take(16)
        val address = "flow-$suffix@example.com"
        val oldPassword = "First-$suffix-73A!"
        val newPassword = "Second-$suffix-85B!"
        val users = UserRepository()
        val credentials = AuthCredentialRepository()
        val userService = UserService(users)
        val authCredentials = AuthCredentialService(credentials, userService)
        val info = mockk<IUserInfoTicsService>()
        val program = mockk<IUserProgramService>()
        val progress = mockk<IUserExerciseProgressService>()
        val refresh = mockk<IRefreshTokenService>()
        val registrationId = slot<UUID>()
        coEvery { info.create(any()) } returns unusedSuccess()
        coEvery { program.create(any()) } returns unusedSuccess()
        coEvery { progress.initializeUserProgress(capture(registrationId), any()) } returns unusedSuccess()
        coEvery { refresh.revokeAllByUserId(any(), null) } returns AppResult.Success(Unit)

        fun signingKey() = Algorithm.HMAC512(UUID.randomUUID().toString() + UUID.randomUUID())
        val verificationKey = signingKey()
        val resetKey = signingKey()
        val jwt = mockk<JwtConfig> {
            every { iss } returns "calmed-flow-test"
            every { aud } returns "calmed-flow-test"
            every { emailVerificationAlg } returns verificationKey
            every { passwordResetAlg } returns resetKey
            every { emailVerificationTtl } returns Duration.ofMinutes(15)
            every { passwordResetTtl } returns Duration.ofMinutes(15)
        }
        val emailConfig = mockk<EmailConfig> {
            every { appEmail } returns "sender@example.com"
            every { verificationBaseUrl } returns "https://example.com"
            every { mailtrapApiToken } returns "offline-test-only"
            every { mailtrapInboxId } returns 12345L
        }
        val service = AuthService(
            userService, authCredentials, refresh, info, program, progress,
            jwt, emailConfig, mockk(), mockk(), mockk(), mockk()
        )
        val outbox = LinkedBlockingQueue<MailtrapMail>()
        val mail = mockk<MailtrapClient>()
        every { mail.send(any()) } answers {
            outbox.add(firstArg<MailtrapMail>())
            SendResponse().apply { setSuccess(true) }
        }
        fun receive(subject: String, path: String): String {
            val message = outbox.poll(20, TimeUnit.SECONDS)
                ?: throw AssertionError("No intercepted mail for $path after 20 seconds")
            assertEquals(subject, message.subject)
            assertEquals(address, message.to.single().email)
            val prefix = "https://example.com/auth/$path?token="
            val body = message.text.orEmpty()
            assertTrue(body.contains(prefix), "Expected link missing for $path")
            return Regex("""^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")
                .find(body.substringAfter(prefix))?.value
                ?: throw AssertionError("Malformed token for $path")
        }

        mockkStatic(MailtrapClientFactory::class)
        try {
            every { MailtrapClientFactory.createMailtrapClient(any<MailtrapConfig>()) } returns mail
            runBlocking {
                var resetId: UUID? = null
                val dto = RegisterDto(
                    email = address, username = "flow$suffix",
                    password = oldPassword, confirmPassword = oldPassword
                )
                value(service.register(dto, ZoneId.of("Europe/Belgrade")), "Registration")
                try {
                    val id = registrationId.captured
                    suspend fun account() = withTransaction {
                        value(userService.getById(id), "Read account")
                    }
                    suspend fun credential() = withTransaction {
                        value(authCredentials.getByUserIdAndType(id, AuthCredentialType.BASIC), "Read credential")
                    }
                    val created = account()
                    assertEquals(address, created.email)
                    assertFalse(created.isEmailVerified)
                    val verification = receive("Verify your email address", "verify-email")
                    value(service.verifyEmail(verification), "Verify email")
                    assertTrue(account().isEmailVerified)
                    val before = checkNotNull(credential().passwordHash)
                    assertTrue(BCrypt.verifyer().verify(oldPassword.toCharArray(), before).verified)

                    value(service.sendPasswordResetEmail(address), "Request reset")
                    val reset = receive("Reset your password", "reset-password")
                    val verified = service.passwordResetVerifier().verify(reset)
                    assertEquals(id.toString(), verified.subject)
                    resetId = UUID.fromString(verified.id)
                    value(service.resetPassword(reset, newPassword), "Reset password")
                    val after = checkNotNull(credential().passwordHash)
                    assertTrue(BCrypt.verifyer().verify(newPassword.toCharArray(), after).verified)
                    assertFalse(BCrypt.verifyer().verify(oldPassword.toCharArray(), after).verified)
                    val replay = service.resetPassword(reset, oldPassword)
                    assertTrue(replay is AppResult.Failure)
                    assertEquals(HttpStatusCode.Unauthorized, (replay as AppResult.Failure).httpStatusCode)
                    assertEquals(after, credential().passwordHash)
                    coVerify(exactly = 1) { refresh.revokeAllByUserId(id, null) }
                    verify(exactly = 2) { mail.send(any()) }
                } finally {
                    // Only delete the identity captured from this successful registration.
                    val ownId = registrationId.captured
                    withTransaction {
                        val ownUser = value(userService.getById(ownId), "Check cleanup identity")
                        check(ownUser.email == address)
                        val ownCredential = value(
                            authCredentials.getByUserIdAndType(ownId, AuthCredentialType.BASIC),
                            "Find test credential"
                        )
                        resetId?.let { tokenId ->
                            UsedPasswordResetTokenTable.deleteWhere {
                                UsedPasswordResetTokenTable.id eq tokenId
                            }
                        }
                        credentials.delete(ownCredential.id)
                        users.delete(ownId)
                    }
                }
            }
        } finally {
            unmockkStatic(MailtrapClientFactory::class)
        }
    }
}
