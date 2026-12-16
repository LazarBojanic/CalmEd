package com.calmed.calmedbackend

import com.calmed.calmedbackend.database.withResultTransaction
import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.raw.user.User
import com.calmed.calmedbackend.model.raw.userinfo.tics.UserInfoTics
import com.calmed.calmedbackend.model.raw.userprogram.UserProgram
import com.calmed.calmedbackend.repository.implementation.UserRepository
import com.calmed.calmedbackend.repository.implementation.UserInfoTicsRepository
import com.calmed.calmedbackend.repository.implementation.UserProgramRepository
import com.calmed.calmedbackend.service.implementation.UserService
import com.calmed.calmedbackend.service.implementation.UserInfoTicsService
import com.calmed.calmedbackend.service.implementation.UserProgramService
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.sql.DriverManager
import java.sql.SQLException
import java.time.LocalDate
import java.util.UUID

class UserRecordConcurrencyTest {

    companion object {
        private const val REQUEST_COUNT = 20

        @JvmStatic
        @BeforeAll
        fun setupDatabase() {
            AppleAuthNonceServiceTest.setupDatabase()
        }
    }

    @Test
    fun concurrentGetUserInfoCreatesExactlyOneRecord() {
        runBlocking {
            withFixture {
                val results = race(REQUEST_COUNT) {
                    infoService.getByUserId(user.id)
                }

                val successful = results.map {
                    success(it)
                }

                assertEquals(REQUEST_COUNT, successful.size)

                val rows = infoRows()

                assertEquals(1, rows.size)

                assertTrue(
                    successful.all {
                        it.id == rows.single().id
                    }
                )

                println("CONCURRENT GET USER INFO: PASSED")
            }
        }
    }

    @Test
    fun concurrentCreateUserInfoPreventsDuplicates() {
        runBlocking {
            withFixture {
                val results = race(REQUEST_COUNT) { index ->
                    infoService.create(
                        newInfo("Test-$index")
                    )
                }

                assertSingleSuccessfulCreation(results)

                val rows = infoRows()

                assertEquals(1, rows.size)

                assertNotNull(rows.single().preferredName)

                println("CONCURRENT CREATE USER INFO: PASSED")
            }
        }
    }

    @Test
    fun concurrentCreateUserProgramPreventsDuplicates() {
        runBlocking {
            withFixture {
                val results = race(REQUEST_COUNT) { index ->
                    programService.create(
                        newProgram(
                            LocalDate.of(2026, 1, 1)
                                .plusDays(index.toLong())
                        )
                    )
                }

                assertSingleSuccessfulCreation(results)

                val rows = programRows()

                assertEquals(1, rows.size)

                println("CONCURRENT CREATE USER PROGRAM: PASSED")
            }
        }
    }

    @Test
    fun concurrentGetDoesNotOverwriteExistingUserInfo() {
        runBlocking {
            withFixture {
                success(
                    infoService.create(
                        newInfo("Existing preferred name")
                    )
                )

                val original = infoRows().single()

                val results = race(REQUEST_COUNT) {
                    infoService.getByUserId(user.id)
                }

                results.forEach {
                    assertEquals(
                        original.id,
                        success(it).id
                    )
                }

                val stored = infoRows().single()

                assertEquals(original.id, stored.id)
                assertEquals(
                    original.preferredName,
                    stored.preferredName
                )

                assertEquals(
                    original.updatedAt,
                    stored.updatedAt
                )

                println("EXISTING USER INFO PRESERVED: PASSED")
            }
        }
    }

    @Test
    fun creationInsideExistingTransactionIsSupported() {
        runBlocking {
            withFixture {
                val result = withResultTransaction {
                    success(
                        infoService.create(
                            newInfo("Nested transaction")
                        )
                    )

                    success(
                        programService.create(newProgram())
                    )

                    AppResult.Success(Unit)
                }

                success(result)

                assertEquals(1, infoRows().size)
                assertEquals(1, programRows().size)

                println("NESTED CREATION TRANSACTION: PASSED")
            }
        }
    }

    @Test
    fun databaseConstraintsRejectDirectDuplicateInserts() {
        runBlocking {
            withFixture {
                success(
                    infoService.create(newInfo("Original"))
                )

                success(
                    programService.create(newProgram())
                )

                val dbUrl =
                    "jdbc:postgresql://127.0.0.1:55432/calmed_nonce_test"

                check(
                    System.getenv("NONCE_TEST_DB_URL") == dbUrl
                ) {
                    "Only the isolated nonce test database is allowed"
                }

                check(
                    System.getenv("NONCE_TEST_DB_USER") == "nonce_test"
                )

                val password = requireNotNull(
                    System.getenv("NONCE_TEST_DB_PASSWORD")
                ) {
                    "Missing test database password"
                }

                DriverManager.getConnection(
                    dbUrl,
                    "nonce_test",
                    password
                ).use { connection ->

                    connection.createStatement().use { statement ->
                        statement.executeQuery(
                            "SELECT current_database(), current_user"
                        ).use { result ->
                            check(result.next())
                            check(
                                result.getString(1) ==
                                        "calmed_nonce_test"
                            )
                            check(result.getString(2) == "nonce_test")
                        }
                    }

                    connection.autoCommit = true

                    val infoException = assertThrows(
                        SQLException::class.java
                    ) {
                        connection.prepareStatement(
                            """
                            INSERT INTO public.user_info_tics (
                                id,
                                user_id,
                                created_at,
                                updated_at
                            )
                            SELECT
                                ?,
                                user_id,
                                created_at,
                                updated_at
                            FROM public.user_info_tics
                            WHERE user_id = ?
                            """.trimIndent()
                        ).use { statement ->
                            statement.setObject(
                                1,
                                UUID.randomUUID()
                            )

                            statement.setObject(2, user.id)
                            statement.executeUpdate()
                        }
                    }

                    assertEquals(
                        "23505",
                        infoException.sqlState
                    )

                    val programException = assertThrows(
                        SQLException::class.java
                    ) {
                        connection.prepareStatement(
                            """
                            INSERT INTO public.user_program (
                                id,
                                user_id,
                                start_date,
                                created_at,
                                updated_at
                            )
                            SELECT
                                ?,
                                user_id,
                                start_date,
                                created_at,
                                updated_at
                            FROM public.user_program
                            WHERE user_id = ?
                            """.trimIndent()
                        ).use { statement ->
                            statement.setObject(
                                1,
                                UUID.randomUUID()
                            )

                            statement.setObject(2, user.id)
                            statement.executeUpdate()
                        }
                    }

                    assertEquals(
                        "23505",
                        programException.sqlState
                    )
                }

                assertEquals(1, infoRows().size)
                assertEquals(1, programRows().size)

                println("DATABASE UNIQUE CONSTRAINTS: PASSED")
            }
        }
    }

    private class Fixture {

        val users = UserRepository()
        val infoRepository = UserInfoTicsRepository()
        val programRepository = UserProgramRepository()

        private val userService = UserService(users)

        val infoService = UserInfoTicsService(
            infoRepository,
            userService
        )

        val programService = UserProgramService(
            programRepository,
            userService
        )

        private val suffix =
            UUID.randomUUID().toString().take(12)

        val user = User.createNew(
            email = "record-$suffix@example.com",
            username = "record-$suffix",
            isEmailVerified = true,
            isOnboarded = false
        )

        suspend fun setup() {
            withTransaction {
                checkNotNull(users.create(user))
            }
        }

        suspend fun cleanup() {
            withTransaction {
                infoRepository.deleteByUserId(user.id)
                programRepository.deleteByUserId(user.id)
                users.delete(user.id)
            }
        }

        fun newInfo(
            preferredName: String? = null
        ): UserInfoTics {
            return UserInfoTics.createNew(
                userId = user.id,
                preferredName = preferredName,
                age = null,
                stressLevel = null,
                ticType = null,
                ticFrequency = null,
                ticDuration = null,
                goal = null
            )
        }

        fun newProgram(
            startDate: LocalDate = LocalDate.of(2026, 1, 1)
        ): UserProgram {
            return UserProgram.createNew(
                userId = user.id,
                startDate = startDate
            )
        }

        suspend fun infoRows(): List<UserInfoTics> {
            return withTransaction {
                infoRepository.findAll().filter {
                    it.userId == user.id
                }
            }
        }

        suspend fun programRows(): List<UserProgram> {
            return withTransaction {
                programRepository.findAll().filter {
                    it.userId == user.id
                }
            }
        }
    }

    private suspend fun withFixture(
        block: suspend Fixture.() -> Unit
    ) {
        val fixture = Fixture()

        try {
            fixture.setup()
            fixture.block()
        } finally {
            fixture.cleanup()
        }
    }

    private suspend fun <T> race(
        count: Int,
        action: suspend (Int) -> T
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
                    action(index)
                }
            }

            ready.forEach { it.await() }

            start.complete(Unit)

            jobs.awaitAll()
        }
    }

    private fun <T> success(
        result: AppResult<T>
    ): T {
        return when (result) {
            is AppResult.Success -> result.data

            is AppResult.Failure -> throw AssertionError(
                "Expected success, got " +
                        "${result.httpStatusCode}: ${result.message}"
            )
        }
    }

    private fun assertSingleSuccessfulCreation(
        results: List<AppResult<*>>
    ) {
        assertEquals(
            REQUEST_COUNT,
            results.size
        )

        val successes = results.count {
            it is AppResult.Success
        }

        val failures = results.filterIsInstance<AppResult.Failure>()

        assertEquals(1, successes)

        assertEquals(
            REQUEST_COUNT - 1,
            failures.size
        )

        failures.forEach {
            assertEquals(
                HttpStatusCode.Conflict,
                it.httpStatusCode
            )
        }
    }
}