package com.calmed.calmedbackend

import com.calmed.calmedbackend.auth.apple.AppleAuthNonceService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import java.sql.DriverManager
import java.util.UUID
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource

class AppleAuthNonceServiceTest {

    private val service = AppleAuthNonceService()

    companion object {

        private const val DB_URL =
            "jdbc:postgresql://127.0.0.1:55432/calmed_nonce_test"

        private const val DB_USER = "nonce_test"

        private val dbPassword: String
            get() = System.getenv("NONCE_TEST_DB_PASSWORD")
                ?: error("Missing test database password")

        @JvmStatic
        @BeforeAll
        fun setupDatabase() {

            check(System.getenv("NONCE_TEST_DB_URL") == DB_URL) {
                "Only the isolated nonce test database is allowed"
            }

            check(System.getenv("NONCE_TEST_DB_USER") == DB_USER) {
                "Invalid test database user"
            }

            Flyway.configure()
                .dataSource(DB_URL, DB_USER, dbPassword)
                .locations("classpath:db/migration")
                .load()
                .migrate()

            val hikariConfig = HikariConfig().apply {
                driverClassName = "org.postgresql.Driver"
                jdbcUrl = DB_URL

                username = DB_USER
                password = dbPassword

                maximumPoolSize = 5
                minimumIdle = 1

                isAutoCommit = false
                transactionIsolation = "TRANSACTION_REPEATABLE_READ"

                connectionTimeout = 10_000
                initializationFailTimeout = 10_000
            }

            Database.connect(HikariDataSource(hikariConfig))
        }

        private fun expireAttempt(attemptId: String) {
            DriverManager.getConnection(
                DB_URL,
                DB_USER,
                dbPassword
            ).use { connection ->

                connection.prepareStatement(
                    """
                    UPDATE apple_auth_nonce
                    SET created_at = CURRENT_TIMESTAMP
                        - INTERVAL '20 minutes',
                        expires_at = CURRENT_TIMESTAMP
                        - INTERVAL '10 minutes'
                    WHERE id = ?
                    """.trimIndent()
                ).use { statement ->
                    statement.setObject(
                        1,
                        UUID.fromString(attemptId)
                    )

                    assertEquals(1, statement.executeUpdate())
                }
            }
        }
    }

    @Test
    fun validNonceIsAccepted() {
        runBlocking {
            val attempt = service.generateNonce()

            assertTrue(
                service.validateAndConsume(
                    attempt.attemptId,
                    attempt.nonce
                )
            )
        }
    }

    @Test
    fun invalidNonceIsRejected() {
        runBlocking {
            val attempt = service.generateNonce()

            assertFalse(
                service.validateAndConsume(
                    attempt.attemptId,
                    "invalid-nonce"
                )
            )

            assertTrue(
                service.validateAndConsume(
                    attempt.attemptId,
                    attempt.nonce
                )
            )
        }
    }

    @Test
    fun invalidAttemptIdIsRejected() {
        runBlocking {
            val attempt = service.generateNonce()

            assertFalse(
                service.validateAndConsume(
                    UUID.randomUUID().toString(),
                    attempt.nonce
                )
            )

            assertTrue(
                service.validateAndConsume(
                    attempt.attemptId,
                    attempt.nonce
                )
            )
        }
    }

    @Test
    fun missingNonceIsRejected() {
        runBlocking {
            val attempt = service.generateNonce()

            assertFalse(
                service.validateAndConsume(
                    attempt.attemptId,
                    null
                )
            )
        }
    }

    @Test
    fun missingAttemptIdIsRejected() {
        runBlocking {
            val attempt = service.generateNonce()

            assertFalse(
                service.validateAndConsume(
                    null,
                    attempt.nonce
                )
            )
        }
    }

    @Test
    fun expiredNonceIsRejected() {
        runBlocking {
            val attempt = service.generateNonce()

            expireAttempt(attempt.attemptId)

            assertFalse(
                service.validateAndConsume(
                    attempt.attemptId,
                    attempt.nonce
                )
            )
        }
    }

    @Test
    fun replayAttackIsRejected() {
        runBlocking {
            val attempt = service.generateNonce()

            assertTrue(
                service.validateAndConsume(
                    attempt.attemptId,
                    attempt.nonce
                )
            )

            assertFalse(
                service.validateAndConsume(
                    attempt.attemptId,
                    attempt.nonce
                )
            )
        }
    }

    @Test
    fun concurrentRequestsAllowOnlyOneSuccess() {
        runBlocking {
            val attempt = service.generateNonce()

            val results = (1..10).map {
                async(Dispatchers.IO) {
                    service.validateAndConsume(
                        attempt.attemptId,
                        attempt.nonce
                    )
                }
            }.awaitAll()

            assertEquals(1, results.count { it })
            assertEquals(9, results.count { !it })
        }
    }

    @Test
    fun expiredRecordsAreDeleted() {
        runBlocking {
            val attempt = service.generateNonce()
            val validAttempt = service.generateNonce()

            expireAttempt(attempt.attemptId)

            assertTrue(service.cleanupExpired() >= 1)

            DriverManager.getConnection(
                DB_URL,
                DB_USER,
                dbPassword
            ).use { connection ->

                connection.prepareStatement(
                    "SELECT COUNT(*) FROM apple_auth_nonce WHERE id = ?"
                ).use { statement ->
                    statement.setObject(
                        1,
                        UUID.fromString(attempt.attemptId)
                    )

                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(0, result.getInt(1))
                    }
                }
            }

            assertTrue(
                service.validateAndConsume(
                    validAttempt.attemptId,
                    validAttempt.nonce
                )
            )
        }
    }
}