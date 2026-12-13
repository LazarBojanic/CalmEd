package com.calmed.calmedbackend

import com.calmed.calmedbackend.error.configureStatusPages
import com.calmed.calmedbackend.http.configureRateLimiting
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.requestvalidation.configureRequestValidation
import com.calmed.calmedbackend.routing.authRoutes
import com.calmed.calmedbackend.service.specification.IAuthService
import com.calmed.calmedbackend.util.configureSerialization
import io.ktor.client.request.*
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin

class InvalidApiRequestTest {

    private fun Application.fixture(service: IAuthService) {
        install(Koin) { modules(module { single<IAuthService> { service } }) }
        configureRateLimiting(null)
        install(Authentication) {
            bearer("auth-jwt") {
                authenticate { null }
            }
        }
        configureSerialization()
        configureRequestValidation()
        configureStatusPages()
        routing {
            authRoutes()
            get("/test/internal-error") { error("private-internal-test-detail") }
            get("/test/too-large") { throw PayloadTooLargeException(1024L) }
            get("/test/not-found") { throw NotFoundException("private-resource-detail") }
        }
    }

    private suspend fun assertFailure(response: HttpResponse, expected: HttpStatusCode): String {
        assertEquals(expected, response.status)
        val body = response.bodyAsText()
        val error = Json.parseToJsonElement(body).jsonObject
        assertTrue(error.getValue("httpStatusCode").jsonPrimitive.content.contains("code: ${expected.value},"))
        return error.getValue("message").jsonPrimitive.content
    }

    @Test
    fun emptyJsonObjectIsBadRequest() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        assertFailure(client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("{}")
        }, HttpStatusCode.BadRequest)
        coVerify(exactly = 0) { service.login(any()) }
    }

    @Test
    fun emptyRequestBodyIsBadRequest() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        assertFailure(client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("")
        }, HttpStatusCode.BadRequest)
        coVerify(exactly = 0) { service.login(any()) }
    }

    @Test
    fun missingRequiredFieldsAreBadRequest() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        for (body in listOf(
            """{"email":"qa@example.com"}""",
            """{"password":"test-password"}"""
        )) {
            assertFailure(client.post("/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }, HttpStatusCode.BadRequest)
        }
        coVerify(exactly = 0) { service.login(any()) }
    }

    @Test
    fun malformedJsonIsBadRequestAndDoesNotExposeInput() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        val marker = "SENSITIVE_TEST_MARKER"
        for (body in listOf(
            "{\"email\":\"qa@example.com\",\"password\":\"$marker\"",
            """{email:"qa@example.com",password:"$marker"}""",
            """{"email":"qa@example.com","password":"$marker",}"""
        )) {
            val message = assertFailure(client.post("/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }, HttpStatusCode.BadRequest)
            assertFalse(message.contains(marker))
            assertFalse(message.contains("Exception"))
        }
        coVerify(exactly = 0) { service.login(any()) }
    }

    @Test
    fun invalidJsonTypesAreBadRequest() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        for (body in listOf(
            """{"email":{},"password":"test-password"}""",
            """{"email":"qa@example.com","password":12345}""",
            """{"email":"qa@example.com","password":null}""",
            """{"email":"qa@example.com","password":[]}""",
            """[]""",
            """null"""
        )) {
            assertFailure(client.post("/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }, HttpStatusCode.BadRequest)
        }
        coVerify(exactly = 0) { service.login(any()) }
    }

    @Test
    fun existingDtoValidationMessagesArePreserved() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        val invalidEmail = assertFailure(client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"not-an-email","password":"test-password"}""")
        }, HttpStatusCode.BadRequest)
        assertEquals("Invalid email address.", invalidEmail)

        val blankPassword = assertFailure(client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"qa@example.com","password":""}""")
        }, HttpStatusCode.BadRequest)
        assertEquals("Password is required.", blankPassword)
        coVerify(exactly = 0) { service.login(any()) }
    }

    @Test
    fun validJsonReachesServiceAndPreservesUnauthorizedStatus() = testApplication {
        val service = mockk<IAuthService>()
        coEvery { service.login(any()) } returns
            AppResult.Failure(HttpStatusCode.Unauthorized, "Invalid credentials")
        application { fixture(service) }

        val message = assertFailure(client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"qa@example.com","password":"test-password","futureField":true}""")
        }, HttpStatusCode.Unauthorized)
        assertEquals("Invalid credentials", message)
        coVerify(exactly = 1) {
            service.login(match { it.email == "qa@example.com" && it.password == "test-password" })
        }
    }

    @Test
    fun unsupportedContentTypeIs415() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        assertFailure(client.post("/auth/login") {
            contentType(ContentType.Text.Plain)
            setBody("not-json")
        }, HttpStatusCode.UnsupportedMediaType)
        coVerify(exactly = 0) { service.login(any()) }
    }

    @Test
    fun invalidRequestsToOtherAuthRoutesAlsoReturn400() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        for (path in listOf("/auth/register", "/auth/refresh", "/auth/google", "/auth/reset-password")) {
            assertFailure(client.post(path) {
                contentType(ContentType.Application.Json)
                setBody("{}")
            }, HttpStatusCode.BadRequest)
        }
        coVerify(exactly = 0) { service.register(any()) }
        coVerify(exactly = 0) { service.refresh(any()) }
        coVerify(exactly = 0) { service.loginWithGoogle(any()) }
        coVerify(exactly = 0) { service.resetPassword(any(), any()) }
    }

    @Test
    fun actualServerFailureRemains500WithoutInternalDetails() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        val message = assertFailure(client.get("/test/internal-error"), HttpStatusCode.InternalServerError)
        assertEquals("Unexpected error occurred", message)
        assertFalse(message.contains("private-internal-test-detail"))
    }

    @Test
    fun knownKtorExceptionsKeepTheirStatusCodes() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        assertFailure(client.get("/test/too-large"), HttpStatusCode.PayloadTooLarge)
        val message = assertFailure(client.get("/test/not-found"), HttpStatusCode.NotFound)
        assertFalse(message.contains("private-resource-detail"))
    }

    @Test
    fun invalidRequestsStillConsumeRateLimitBudget() = testApplication {
        val service = mockk<IAuthService>()
        application { fixture(service) }
        repeat(20) {
            assertFailure(client.post("/auth/login") {
                contentType(ContentType.Application.Json)
                setBody("{}")
            }, HttpStatusCode.BadRequest)
        }
        val limited = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.TooManyRequests, limited.status)
        assertTrue((limited.headers["Retry-After"]?.toLongOrNull() ?: 0) > 0)
        coVerify(exactly = 0) { service.login(any()) }
    }
}
