package com.calmed.calmedbackend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.error.configureStatusPages
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.requestvalidation.configureRequestValidation
import com.calmed.calmedbackend.routing.userExerciseProgressRoutes
import com.calmed.calmedbackend.service.specification.IUserExerciseProgressService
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
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import java.util.UUID

class UserExerciseProgressSyncRouteTest {

    @Test
    fun `sync rejects invalid week and day before calling the service`() = testApplication {
        environment {
            config = MapApplicationConfig()
        }

        val userId = UUID.randomUUID()
        val algorithm = Algorithm.HMAC256(UUID.randomUUID().toString())
        val token = JWT.create()
            .withSubject(userId.toString())
            .sign(algorithm)

        val progressService = mockk<IUserExerciseProgressService>()
        coEvery {
            progressService.syncProgress(userId, any())
        } returns AppResult.Success(Unit)

        application {
            configureSerialization()
            configureRequestValidation()
            configureStatusPages()

            install(Authentication) {
                jwt("auth-jwt") {
                    verifier(JWT.require(algorithm).build())
                    validate { credential -> JWTPrincipal(credential.payload) }
                }
            }

            install(Koin) {
                modules(module {
                    single<IUserExerciseProgressService> { progressService }
                })
            }

            routing {
                userExerciseProgressRoutes()
            }
        }

        suspend fun sendProgress(week: Int, day: Int) =
            client.post("/user-exercise-progress/sync") {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody(
                    """{"week":$week,"day":$day,"session":"MORNING","completed":true}"""
                )
            }

        val invalidCases = listOf(0 to 1, 26 to 1, 1 to 0, 1 to 8)

        for ((week, day) in invalidCases) {
            val response = sendProgress(week, day)
            assertEquals(
                HttpStatusCode.BadRequest,
                response.status,
                "week=$week, day=$day: ${response.bodyAsText()}"
            )
        }

        coVerify(exactly = 0) {
            progressService.syncProgress(any(), any())
        }

        val validBoundaries = listOf(1 to 1, 25 to 7)

        for ((week, day) in validBoundaries) {
            val response = sendProgress(week, day)
            assertEquals(
                HttpStatusCode.OK,
                response.status,
                "week=$week, day=$day: ${response.bodyAsText()}"
            )

            coVerify(exactly = 1) {
                progressService.syncProgress(
                    userId,
                    match { it.week == week && it.day == day }
                )
            }
        }
    }
}