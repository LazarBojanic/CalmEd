package com.calmed.calmedbackend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.error.configureStatusPages
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.raw.user.User
import com.calmed.calmedbackend.model.raw.userprogram.UserProgram
import com.calmed.calmedbackend.repository.implementation.UserRepository
import com.calmed.calmedbackend.repository.implementation.UserInfoTicsRepository
import com.calmed.calmedbackend.repository.implementation.UserProgramRepository
import com.calmed.calmedbackend.routing.userInfoTicsRoutes
import com.calmed.calmedbackend.routing.userProgramRoutes
import com.calmed.calmedbackend.service.implementation.UserService
import com.calmed.calmedbackend.service.implementation.UserInfoTicsService
import com.calmed.calmedbackend.service.implementation.UserProgramService
import com.calmed.calmedbackend.service.specification.IUserInfoTicsService
import com.calmed.calmedbackend.service.specification.IUserProgramService
import com.calmed.calmedbackend.util.configureSerialization
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import java.time.LocalDate
import java.util.UUID

class UserRecordConcurrencyRouteTest {

    companion object {
        private const val REQUEST_COUNT = 20

        @JvmStatic
        @BeforeAll
        fun setupDatabase() {
            AppleAuthNonceServiceTest.setupDatabase()
        }
    }

    @Test
    fun concurrentHttpRequestsDoNotCreateDuplicateUserRecords() =
        testApplication {

            environment {
                config = MapApplicationConfig()
            }

            val users = UserRepository()
            val infoRepository = UserInfoTicsRepository()
            val programRepository = UserProgramRepository()

            val userService = UserService(users)

            val infoService = UserInfoTicsService(
                infoRepository,
                userService
            )

            val programService = UserProgramService(
                programRepository,
                userService
            )

            val suffix =
                UUID.randomUUID().toString().take(12)

            val user = User.createNew(
                email = "route-$suffix@example.com",
                username = "route-$suffix",
                isEmailVerified = true,
                isOnboarded = false
            )

            val algorithm = Algorithm.HMAC256(
                UUID.randomUUID().toString()
            )

            val token = JWT.create()
                .withSubject(user.id.toString())
                .sign(algorithm)

            application {
                configureSerialization()
                configureStatusPages()

                install(Authentication) {
                    jwt("auth-jwt") {
                        verifier(
                            JWT.require(algorithm).build()
                        )

                        validate { credential ->
                            JWTPrincipal(credential.payload)
                        }
                    }
                }

                install(Koin) {
                    modules(module {
                        single<IUserInfoTicsService> {
                            infoService
                        }

                        single<IUserProgramService> {
                            programService
                        }
                    })
                }

                routing {
                    userInfoTicsRoutes()
                    userProgramRoutes()
                }
            }

            try {
                withTransaction {
                    checkNotNull(users.create(user))

                    assertNull(
                        infoRepository.findByUserId(user.id)
                    )

                    assertNull(
                        programRepository.findByUserId(user.id)
                    )
                }

                val programResult = programService.create(
                    UserProgram.createNew(
                        userId = user.id,
                        startDate = LocalDate.of(2026, 1, 1)
                    )
                )

                assertTrue(
                    programResult is AppResult.Success
                )

                startApplication()

                // 20 parallel HTTP requests.
                // User info does not exist before the requests.
                val infoResponses = race(REQUEST_COUNT) {
                    val response = client.get(
                        "/user-info-tics/user/${user.id}"
                    ) {
                        bearerAuth(token)
                    }

                    response.status to response.bodyAsText()
                }

                assertEquals(
                    REQUEST_COUNT,
                    infoResponses.size
                )

                val responseIds = infoResponses.map {
                        (status, body) ->

                    assertEquals(
                        HttpStatusCode.OK,
                        status,
                        body
                    )

                    Json.parseToJsonElement(body)
                        .jsonObject
                        .getValue("id")
                        .jsonPrimitive
                        .content
                }

                assertEquals(
                    1,
                    responseIds.toSet().size,
                    "HTTP responses returned different user info IDs"
                )

                val infoRows = withTransaction {
                    infoRepository.findAll().filter {
                        it.userId == user.id
                    }
                }

                assertEquals(1, infoRows.size)

                assertEquals(
                    infoRows.single().id.toString(),
                    responseIds.singleDistinct()
                )

                println(
                    "20 CONCURRENT USER INFO HTTP REQUESTS: PASSED"
                )

                // 20 parallel HTTP requests for the existing program.
                val programResponses = race(REQUEST_COUNT) {
                    val response = client.get(
                        "/user-programs/user/${user.id}"
                    ) {
                        bearerAuth(token)
                    }

                    response.status to response.bodyAsText()
                }

                assertEquals(
                    REQUEST_COUNT,
                    programResponses.size
                )

                val programIds = programResponses.map {
                        (status, body) ->

                    assertEquals(
                        HttpStatusCode.OK,
                        status,
                        body
                    )

                    Json.parseToJsonElement(body)
                        .jsonObject
                        .getValue("id")
                        .jsonPrimitive
                        .content
                }

                assertEquals(
                    1,
                    programIds.toSet().size,
                    "HTTP responses returned different program IDs"
                )

                val programRows = withTransaction {
                    programRepository.findAll().filter {
                        it.userId == user.id
                    }
                }

                assertEquals(1, programRows.size)

                assertEquals(
                    programRows.single().id.toString(),
                    programIds.singleDistinct()
                )

                println(
                    "20 CONCURRENT USER PROGRAM HTTP REQUESTS: PASSED"
                )

                // Final verification.
                withTransaction {
                    assertEquals(
                        1,
                        infoRepository.findAll().count {
                            it.userId == user.id
                        }
                    )

                    assertEquals(
                        1,
                        programRepository.findAll().count {
                            it.userId == user.id
                        }
                    )
                }

                println("HTTP CONCURRENCY TEST: PASSED")

            } finally {
                withTransaction {
                    infoRepository.deleteByUserId(user.id)
                    programRepository.deleteByUserId(user.id)
                    users.delete(user.id)
                }
            }
        }

    private fun List<String>.singleDistinct(): String {
        return toSet().single()
    }

    private suspend fun <T> race(
        count: Int,
        action: suspend () -> T
    ): List<T> = withTimeout(60_000L) {
        coroutineScope {
            val start = CompletableDeferred<Unit>()

            val ready = List(count) {
                CompletableDeferred<Unit>()
            }

            val jobs = List(count) { index ->
                async(Dispatchers.IO) {
                    ready[index].complete(Unit)
                    start.await()
                    action()
                }
            }

            ready.forEach {
                it.await()
            }

            start.complete(Unit)

            jobs.awaitAll()
        }
    }
}