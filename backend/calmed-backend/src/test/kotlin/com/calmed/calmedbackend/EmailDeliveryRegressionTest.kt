package com.calmed.calmedbackend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.config.EmailConfig
import com.calmed.calmedbackend.config.JwtConfig
import com.calmed.calmedbackend.error.configureStatusPages
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.requestvalidation.configureRequestValidation
import com.calmed.calmedbackend.routing.authRoutes
import com.calmed.calmedbackend.routing.supportRoutes
import com.calmed.calmedbackend.service.implementation.AuthService
import com.calmed.calmedbackend.service.specification.IAuthService
import com.calmed.calmedbackend.service.specification.IUserService
import com.calmed.calmedbackend.util.configureSerialization
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.plugins.ratelimit.*
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mailtrap.client.MailtrapClient
import io.mailtrap.config.MailtrapConfig
import io.mailtrap.factory.MailtrapClientFactory
import io.mailtrap.model.request.emails.MailtrapMail
import io.mailtrap.model.response.emails.SendResponse
import io.mockk.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import java.time.Duration
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

// The Mailtrap factory is a JVM-wide static mock. Restore it after each scenario.
@Isolated
class EmailDeliveryRegressionTest {
    private val sender = "sender@example.com"
    private val recipient = "recipient@example.com"
    private val support = "support@example.com"
    private val userId = UUID.randomUUID()
    private val algorithm = Algorithm.HMAC512(UUID.randomUUID().toString() + UUID.randomUUID())
    private val users = mockk<IUserService>()
    private val mailConfig = mockk<EmailConfig> {
        every { appEmail } returns sender
        every { supportEmail } returns support
        every { verificationBaseUrl } returns "https://example.com"
        every { mailtrapApiToken } returns "offline-test-only"
        every { mailtrapInboxId } returns 12345L
    }

    private fun withService(test: suspend (AuthService, MailtrapClient) -> Unit) {
        val jwtConfig = mockk<JwtConfig> {
            every { iss } returns "test-issuer"
            every { aud } returns "test-audience"
            every { emailVerificationAlg } returns algorithm
            every { emailVerificationTtl } returns Duration.ofMinutes(15)
        }
        val mailClient = mockk<MailtrapClient>()
        mockkStatic(MailtrapClientFactory::class)
        try {
            every { MailtrapClientFactory.createMailtrapClient(any<MailtrapConfig>()) } returns mailClient
            val service = AuthService(
                users, mockk(), mockk(), mockk(), mockk(), mockk(),
                jwtConfig, mailConfig, mockk(), mockk(), mockk(), mockk()
            )
            runBlocking { test(service, mailClient) }
        } finally {
            unmockkStatic(MailtrapClientFactory::class)
        }
    }

    private fun accepted(value: Boolean) = SendResponse().apply { setSuccess(value) }

    private fun assertRejected(result: AppResult<Unit>) {
        assertTrue(result is AppResult.Failure)
        val failure = result as AppResult.Failure
        assertEquals(HttpStatusCode.BadGateway, failure.httpStatusCode)
        assertEquals("Failed to send email.", failure.message)
    }

    @Test
    fun acceptedMailReturnsSuccess() = withService { service, mail ->
        every { mail.send(any()) } returns accepted(true)
        val result = service.sendEmail(sender, recipient, "Test", "Offline message")
        assertTrue(result is AppResult.Success)
        verify(exactly = 1) {
            mail.send(match<MailtrapMail> {
                it.subject == "Test" && it.text == "Offline message" &&
                        it.from.email == sender && it.to.single().email == recipient
            })
        }
    }

    @Test
    fun rejectedMailReturnsBadGateway() = withService { service, mail ->
        every { mail.send(any()) } returns accepted(false)
        assertRejected(service.sendEmail(sender, recipient, "Test", "Offline message"))
        verify(exactly = 1) { mail.send(any()) }
    }

    @Test
    fun transportFailureDoesNotExposeExceptionDetails() = withService { service, mail ->
        every { mail.send(any()) } throws IllegalStateException("private provider detail")
        assertRejected(service.sendEmail(sender, recipient, "Test", "Offline message"))
        verify(exactly = 1) { mail.send(any()) }
    }

    @Test
    fun verificationPropagatesDeliveryFailure() = withService { service, mail ->
        val captured = slot<MailtrapMail>()
        every { mail.send(capture(captured)) } returns accepted(false)
        assertRejected(service.sendVerificationEmail(userId, recipient))
        assertEquals("Verify your email address", captured.captured.subject)
        assertTrue(captured.captured.text.contains("/auth/verify-email?token="))
        verify(exactly = 1) { mail.send(any()) }
    }

    @Test
    fun unknownResetAccountDoesNotSendEmail() = withService { service, mail ->
        coEvery { users.getByEmail(recipient) } returns
                AppResult.Failure(HttpStatusCode.NotFound, "User not found.")
        assertTrue(service.sendPasswordResetEmail(recipient) is AppResult.Success)
        coVerify(exactly = 1) { users.getByEmail(recipient) }
        verify(exactly = 0) { mail.send(any()) }
    }

    private fun routeScenario(checkSupport: Boolean) = testApplication {
        environment { config = MapApplicationConfig() }
        val auth = mockk<IAuthService>()
        val failure: AppResult<Unit> = AppResult.Failure(HttpStatusCode.BadGateway, "private provider detail")
        val subject = "Test request"
        val message = "Offline support message"
        if (checkSupport) {
            coEvery { users.getById(userId) } returns AppResult.Success(mockk(relaxed = true))
            coEvery { auth.sendEmail(any(), support, subject, message) } returns failure
        } else {
            coEvery { auth.sendPasswordResetEmail(recipient) } returns AppResult.Success(Unit)
            coEvery { auth.sendPasswordResetEmail("failed@example.com") } returns failure
        }
        application {
            configureSerialization()
            configureRequestValidation()
            configureStatusPages()
            install(Authentication) {
                jwt("auth-jwt") {
                    verifier(JWT.require(algorithm).build())
                    validate { JWTPrincipal(it.payload) }
                }
            }
            install(RateLimit) {
                val names = listOf(
                    "support",
                    "auth",
                    "auth-reset",
                    "auth-refresh",
                    "auth-logout"
                )
                names.forEach { name ->
                    register(RateLimitName(name)) {
                        rateLimiter(limit = 50, refillPeriod = 1.minutes)
                    }
                }
            }
            install(Koin) {
                modules(module {
                    single<IAuthService> { auth }
                    single<IUserService> { users }
                    single<EmailConfig> { mailConfig }
                })
            }
            routing {
                if (checkSupport) supportRoutes() else authRoutes()
            }
        }

        if (checkSupport) {
            val token = JWT.create().withSubject(userId.toString()).sign(algorithm)
            val response = client.post("/support/message") {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody("""{"subject":"$subject","message":"$message"}""")
            }
            val body = response.bodyAsText()
            assertEquals(HttpStatusCode.BadGateway, response.status, body)
            val json = Json.parseToJsonElement(body).jsonObject
            assertFalse(json.getValue("success").jsonPrimitive.boolean)
            assertEquals("Unable to send your message. Please try again later.",
                json.getValue("message").jsonPrimitive.content)
            assertFalse(body.contains("private provider detail"))
            coVerify(exactly = 1) { auth.sendEmail(any(), support, subject, message) }
        } else {
            suspend fun requestReset(address: String): JsonObject {
                val response = client.post("/auth/forgot-password") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"email":"$address"}""")
                }
                val body = response.bodyAsText()
                assertEquals(HttpStatusCode.OK, response.status, body)
                assertFalse(body.contains("private provider detail"))
                coVerify(exactly = 1) { auth.sendPasswordResetEmail(address) }
                return Json.parseToJsonElement(body).jsonObject
            }
            val ok = requestReset(recipient)
            val failed = requestReset("failed@example.com")
            assertEquals(ok, failed)
            assertTrue(ok.values.any { it == JsonPrimitive(
                "If an account exists for this email address, a password reset link will be sent."
            ) })
        }
    }

    @Test
    fun supportNeverReportsSuccessWhenDeliveryFails() = routeScenario(true)

    @Test
    fun forgotPasswordReturnsSameResponseForSuccessAndFailure() = routeScenario(false)
}
