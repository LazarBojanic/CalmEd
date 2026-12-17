package com.calmed.calmedbackend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.error.configureStatusPages
import com.calmed.calmedbackend.model.dto.response.CalendarMonthDto
import com.calmed.calmedbackend.model.dto.response.HomeDto
import com.calmed.calmedbackend.routing.homeRoutes
import com.calmed.calmedbackend.service.specification.IHomeService
import com.calmed.calmedbackend.util.ProgramTime
import com.calmed.calmedbackend.util.configureSerialization
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import java.time.ZoneId
import java.util.UUID

class HomeTimezoneRouteTest {

    @Test
    fun `valid timezone is forwarded to home service`() =
        withRoute { service, userId, token ->

            val timezone = ZoneId.of("Europe/Belgrade")

            coEvery {
                service.getHome(
                    userId,
                    2026,
                    12,
                    timezone
                )
            } returns sampleHome(timezone.id)

            val response = client.get(
                "/home?year=2026&month=12"
            ) {
                bearerAuth(token)
                header(
                    ProgramTime.TIMEZONE_HEADER,
                    timezone.id
                )
            }

            assertEquals(HttpStatusCode.OK, response.status)

            assertEquals(
                "no-store",
                response.headers[HttpHeaders.CacheControl]
            )

            assertTrue(
                response.bodyAsText().contains("Europe/Belgrade")
            )

            coVerify(exactly = 1) {
                service.getHome(
                    userId,
                    2026,
                    12,
                    timezone
                )
            }
        }

    @Test
    fun `older clients can omit timezone and calendar parameters`() =
        withRoute { service, userId, token ->

            coEvery {
                service.getHome(
                    userId,
                    null,
                    null,
                    null
                )
            } returns sampleHome("UTC")

            val response = client.get("/home") {
                bearerAuth(token)
            }

            assertEquals(HttpStatusCode.OK, response.status)

            coVerify(exactly = 1) {
                service.getHome(
                    userId,
                    null,
                    null,
                    null
                )
            }
        }

    @Test
    fun `invalid timezone is rejected before service invocation`() =
        withRoute { service, _, token ->

            val response = client.get("/home") {
                bearerAuth(token)
                header(
                    ProgramTime.TIMEZONE_HEADER,
                    "Invalid/Timezone"
                )
            }

            assertEquals(
                HttpStatusCode.BadRequest,
                response.status
            )

            coVerify(exactly = 0) {
                service.getHome(any(), any(), any(), any())
            }
        }

    @Test
    fun `unauthenticated request cannot change timezone`() =
        withRoute { service, _, _ ->

            val response = client.get("/home") {
                header(
                    ProgramTime.TIMEZONE_HEADER,
                    "America/New_York"
                )
            }

            assertEquals(
                HttpStatusCode.Unauthorized,
                response.status
            )

            coVerify(exactly = 0) {
                service.getHome(any(), any(), any(), any())
            }
        }

    private fun sampleHome(timezone: String): HomeDto =
        HomeDto(
            greetingName = null,
            avatarUrl = null,
            calendar = CalendarMonthDto(
                year = 2026,
                month = 12,
                days = emptyList()
            ),
            currentWeek = 2,
            programStartDate = "2026-12-14",
            completions = emptyList(),
            timezone = timezone,
            localDate = "2026-12-21",
            currentProgramDay = 8
        )

    private fun withRoute(
        test: suspend ApplicationTestBuilder.(
            IHomeService,
            String,
            String
        ) -> Unit
    ) = testApplication {

        environment {
            config = MapApplicationConfig()
        }

        val userId = UUID.randomUUID().toString()

        val algorithm = Algorithm.HMAC256(
            UUID.randomUUID().toString()
        )

        val token = JWT.create()
            .withSubject(userId)
            .sign(algorithm)

        val service = mockk<IHomeService>()

        application {

            configureSerialization()
            configureStatusPages()

            install(Authentication) {
                jwt("auth-jwt") {
                    verifier(JWT.require(algorithm).build())

                    validate { credential ->
                        JWTPrincipal(credential.payload)
                    }
                }
            }

            install(Koin) {
                modules(module {
                    single<IHomeService> { service }
                })
            }

            routing {
                homeRoutes()
            }
        }

        test(service, userId, token)
    }
}