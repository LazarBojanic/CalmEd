package com.calmed.calmedbackend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.auth.configureSecurity
import com.calmed.calmedbackend.error.configureStatusPages
import com.calmed.calmedbackend.service.specification.IAuthService
import com.calmed.calmedbackend.util.configureSerialization
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.response.respondText
import io.ktor.server.routing.*
import io.ktor.server.testing.testApplication
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import java.util.UUID

class InvalidAuthorizationHeaderTest {
    private val algorithm = Algorithm.HMAC256(UUID.randomUUID().toString())
    private val issuer = "test-issuer"
    private val audience = "test-audience"
    private val subject = UUID.randomUUID().toString()

    private fun token(signingAlgorithm: Algorithm = algorithm): String =
        JWT.create()
            .withIssuer(issuer)
            .withAudience(audience)
            .withSubject(subject)
            .withClaim("typ", "ACCESS")
            .withClaim("ev", true)
            .sign(signingAlgorithm)

    private fun checkRequest(value: String?, expected: HttpStatusCode) = testApplication {
        val service = mockk<IAuthService>()
        val verifier = JWT.require(algorithm)
            .withIssuer(issuer)
            .withAudience(audience)
            .build()
        every { service.accessVerifier() } returns verifier

        application {
            install(Koin) { modules(module { single<IAuthService> { service } }) }
            configureSecurity()
            configureSerialization()
            routing {
                authenticate("auth-jwt") {
                    get("/test/protected") {
                        val principal = requireNotNull(call.principal<JWTPrincipal>())
                        call.respondText(requireNotNull(principal.payload.subject))
                    }
                }
            }
            configureStatusPages()
        }

        val response = client.get("/test/protected") {
            if (value != null) header(HttpHeaders.Authorization, value)
        }
        assertEquals(expected, response.status)
        val body = response.bodyAsText()
        if (expected == HttpStatusCode.OK) {
            assertEquals(subject, body)
        } else {
            assertFalse(body.contains(subject))
            assertFalse(body.contains("BadRequestException"))
            assertFalse(body.contains("private-test-marker"))
            if (value != null) assertFalse(body.contains(value.removePrefix("Bearer ")))
        }
    }

    @Test
    fun multipleCredentialsInOneHeaderReturn400() =
        checkRequest("Bearer private-test-marker, Bearer second", HttpStatusCode.BadRequest)

    @Test
    fun missingHeaderReturns401() =
        checkRequest(null, HttpStatusCode.Unauthorized)

    @Test
    fun invalidSignatureReturns401() =
        checkRequest("Bearer " + token(Algorithm.HMAC256(UUID.randomUUID().toString())), HttpStatusCode.Unauthorized)

    @Test
    fun validAccessTokenReturnsAuthenticatedSubject() =
        checkRequest("Bearer " + token(), HttpStatusCode.OK)
}
