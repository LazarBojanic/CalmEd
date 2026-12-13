package com.calmed.calmedbackend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.http.clientIpRateLimitKey
import com.calmed.calmedbackend.http.configureRateLimiting
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.routing.paymentRoutes
import com.calmed.calmedbackend.service.specification.IPaymentService
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.plugins.ratelimit.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import java.util.UUID

class RateLimitingTest {
    private val algorithm = Algorithm.HMAC256(UUID.randomUUID().toString())
    private val issuer = "calmed-rate-limit-test"

    private fun token(user: UUID, signer: Algorithm = algorithm): String =
        JWT.create()
            .withIssuer(issuer)
            .withSubject(user.toString())
            .withJWTId(UUID.randomUUID().toString())
            .withClaim("typ", "ACCESS")
            .withClaim("ev", true)
            .sign(signer)

    private fun Application.testJwt() {
        install(Authentication) {
            jwt("auth-jwt") {
                verifier(JWT.require(algorithm).withIssuer(issuer).build())
                validate { credential ->
                    if (credential.payload.getClaim("typ").asString() == "ACCESS" &&
                        credential.payload.getClaim("ev").asBoolean() == true
                    ) JWTPrincipal(credential.payload) else null
                }
            }
        }
    }

    private fun Route.ipRoutes() {
        rateLimit(RateLimitName("auth")) {
            post("/login") { call.respond(HttpStatusCode.OK) }
            post("/register") { call.respond(HttpStatusCode.OK) }
        }
        rateLimit(RateLimitName("auth-reset")) {
            post("/reset") { call.respond(HttpStatusCode.OK) }
        }
        rateLimit(RateLimitName("auth-refresh")) {
            post("/refresh") { call.respond(HttpStatusCode.OK) }
        }
    }

    private fun Route.userRoutes() {
        authenticate("auth-jwt") {
            rateLimit(RateLimitName("support")) {
                post("/support") { call.respond(HttpStatusCode.OK) }
            }
            rateLimit(RateLimitName("auth-logout")) {
                post("/logout") { call.respond(HttpStatusCode.OK) }
            }
            rateLimit(RateLimitName("payment-verify")) {
                post("/verify") { call.respond(HttpStatusCode.OK) }
            }
            rateLimit(RateLimitName("payment-create")) {
                post("/create") { call.respond(HttpStatusCode.OK) }
            }
        }
    }

    @Test
    fun trustedProxyAddressesHaveIndependentAuthBudgets() = testApplication {
        application {
            configureRateLimiting("172.16.1.1", peerAddress = { "172.16.1.1" })
            routing { ipRoutes() }
        }
        repeat(20) {
            assertEquals(HttpStatusCode.OK, client.post("/login") {
                header("X-Real-IP", "192.0.2.1")
            }.status)
        }
        val limited = client.post("/register") {
            header("X-Real-IP", "192.0.2.1")
            header("X-Forwarded-For", "192.0.2.99")
        }
        assertEquals(HttpStatusCode.TooManyRequests, limited.status)
        assertTrue((limited.headers["Retry-After"]?.toLongOrNull() ?: 0) > 0)
        assertEquals(HttpStatusCode.OK, client.post("/login") {
            header("X-Real-IP", "192.0.2.2")
        }.status)
    }

    @Test
    fun untrustedPeerCannotBypassLimitWithForgedHeaders() = testApplication {
        application {
            configureRateLimiting("172.16.1.1", peerAddress = { "198.51.100.5" })
            routing { ipRoutes() }
        }
        repeat(20) { i ->
            assertEquals(HttpStatusCode.OK, client.post("/login") {
                header("X-Real-IP", "192.0.2.${i + 1}")
                header("X-Forwarded-For", "192.0.2.${i + 1}")
            }.status)
        }
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/login") {
            header("X-Real-IP", "192.0.2.100")
            header("X-Forwarded-For", "192.0.2.100")
        }.status)
    }

    @Test
    fun proxyHeadersAreIgnoredWhenProxyIsNotConfigured() {
        assertEquals(
            "ip:172.16.1.1",
            clientIpRateLimitKey("172.16.1.1", null, listOf("192.0.2.2"))
        )
    }

    @Test
    fun invalidOrAmbiguousProxyHeadersFallBackToPeer() {
        for (headers in listOf(
            emptyList(), listOf(""), listOf("example.com"),
            listOf("192.0.2.1, 192.0.2.2"),
            listOf("192.0.2.1", "192.0.2.2"),
            listOf("999.0.0.1"), listOf("192.0.2.1:1234")
        )) {
            assertEquals(
                "ip:172.16.1.1",
                clientIpRateLimitKey("172.16.1.1", "172.16.1.1", headers)
            )
        }
        assertEquals(
            clientIpRateLimitKey("172.16.1.1", "172.16.1.1", listOf("2001:db8::1")),
            clientIpRateLimitKey("172.16.1.1", "172.16.1.1", listOf("2001:0db8:0:0:0:0:0:1"))
        )
    }

    @Test
    fun resetAndRefreshHaveSeparateBudgetsFromLogin() = testApplication {
        application {
            configureRateLimiting(null, peerAddress = { "192.0.2.1" })
            routing { ipRoutes() }
        }
        repeat(20) { assertEquals(HttpStatusCode.OK, client.post("/login").status) }
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/login").status)
        repeat(5) { assertEquals(HttpStatusCode.OK, client.post("/reset").status) }
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/reset").status)
        repeat(30) { assertEquals(HttpStatusCode.OK, client.post("/refresh").status) }
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/refresh").status)
    }

    @Test
    fun supportIsPerUserEvenWhenAccessTokenChanges() = testApplication {
        application {
            configureRateLimiting(null, peerAddress = { "192.0.2.1" })
            testJwt()
            routing { userRoutes() }
        }
        val userA = UUID.randomUUID()
        val userB = UUID.randomUUID()
        repeat(5) {
            assertEquals(HttpStatusCode.OK, client.post("/support") {
                bearerAuth(token(userA))
            }.status)
        }
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/support") {
            bearerAuth(token(userA))
        }.status)
        assertEquals(HttpStatusCode.OK, client.post("/support") {
            bearerAuth(token(userB))
        }.status)
        assertEquals(HttpStatusCode.OK, client.post("/logout") {
            bearerAuth(token(userA))
        }.status)
        assertEquals(HttpStatusCode.OK, client.post("/verify") {
            bearerAuth(token(userA))
        }.status)
    }

    @Test
    fun invalidJwtCannotConsumeAnotherUsersBudget() = testApplication {
        application {
            configureRateLimiting(null)
            testJwt()
            routing { userRoutes() }
        }
        val user = UUID.randomUUID()
        val otherSigner = Algorithm.HMAC256("different-test-signing-secret")
        repeat(6) {
            assertEquals(HttpStatusCode.Unauthorized, client.post("/support") {
                bearerAuth(token(user, otherSigner))
            }.status)
        }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/support").status)
        repeat(5) {
            assertEquals(HttpStatusCode.OK, client.post("/support") {
                bearerAuth(token(user))
            }.status)
        }
    }

    @Test
    fun paymentCreationAndVerificationAreIndependentPerUser() = testApplication {
        application {
            configureRateLimiting(null)
            testJwt()
            routing { userRoutes() }
        }
        val a = token(UUID.randomUUID())
        val b = token(UUID.randomUUID())
        repeat(10) {
            assertEquals(HttpStatusCode.OK, client.post("/verify") { bearerAuth(a) }.status)
        }
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/verify") { bearerAuth(a) }.status)
        assertEquals(HttpStatusCode.OK, client.post("/verify") { bearerAuth(b) }.status)
        repeat(10) {
            assertEquals(HttpStatusCode.OK, client.post("/create") { bearerAuth(a) }.status)
        }
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/create") { bearerAuth(a) }.status)
        assertEquals(HttpStatusCode.OK, client.post("/create") { bearerAuth(b) }.status)
    }

    @Test
    fun actualPaymentRoutesShareVerificationBudgetButNotStatusOrWebhooks() = testApplication {
        val service = mockk<IPaymentService>()
        coEvery { service.verifyStripeSession(any(), any()) } returns
            AppResult.Failure(HttpStatusCode.BadRequest, "test")
        coEvery { service.paymentStatus(any()) } returns
            AppResult.Failure(HttpStatusCode.BadRequest, "test")
        coEvery { service.authenticateGoogleNotification(any()) } returns
            AppResult.Failure(HttpStatusCode.Unauthorized, "test")

        application {
            install(Koin) { modules(module { single<IPaymentService> { service } }) }
            configureRateLimiting(null)
            testJwt()
            install(StatusPages) {
                exception<BusinessException> { call, _ ->
                    call.respond(HttpStatusCode.BadRequest)
                }
            }
            routing { paymentRoutes() }
        }
        val userA = UUID.randomUUID()
        val a = token(userA)
        val b = token(UUID.randomUUID())
        repeat(10) {
            assertEquals(HttpStatusCode.BadRequest, client.post("/payment/stripe/verify-session?sessionId=test") {
                bearerAuth(a)
            }.status)
        }
        for (path in listOf(
            "/payment/stripe/verify-session?sessionId=test",
            "/payment/google/verify", "/payment/apple/verify", "/payment/paypal/capture-order"
        )) {
            assertEquals(HttpStatusCode.TooManyRequests, client.post(path) {
                bearerAuth(a)
            }.status, path)
        }
        assertEquals(HttpStatusCode.BadRequest, client.post("/payment/stripe/verify-session?sessionId=test") {
            bearerAuth(b)
        }.status)
        repeat(12) {
            assertEquals(HttpStatusCode.BadRequest, client.get("/payment/status") {
                bearerAuth(a)
            }.status)
            assertEquals(HttpStatusCode.Unauthorized, client.post("/payment/google/notifications").status)
        }
        coVerify(exactly = 10) { service.verifyStripeSession(userA, "test") }
        coVerify(exactly = 12) { service.authenticateGoogleNotification(any()) }
    }
}
