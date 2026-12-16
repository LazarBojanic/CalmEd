package com.calmed.calmedbackend

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.DriverManager

internal const val INDEX_MIGRATION_VERSION = "20261216200000"

internal fun isolatedFlywayTestUrl(dbName: String): String {
    require(
        dbName in setOf(
            "calmed_flyway_fresh_check",
            "calmed_flyway_check"
        )
    ) {
        "Only isolated Flyway test databases are allowed"
    }

    return "jdbc:postgresql://127.0.0.1:55432/$dbName"
}

internal fun withIsolatedFlywayConnection(
    dbName: String,
    password: String,
    action: (Connection) -> Unit
) {
    DriverManager.getConnection(
        isolatedFlywayTestUrl(dbName),
        "nonce_test",
        password
    ).use { connection ->

        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT current_database(), current_user"
            ).use { result ->

                check(result.next())
                check(result.getString(1) == dbName)
                check(result.getString(2) == "nonce_test")
            }
        }

        action(connection)
    }
}

internal fun resetIsolatedFlywaySchema(
    dbName: String,
    password: String
) {
    withIsolatedFlywayConnection(dbName, password) { connection ->

        connection.autoCommit = false

        try {
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "DROP SCHEMA IF EXISTS public CASCADE"
                )

                statement.executeUpdate(
                    "CREATE SCHEMA public AUTHORIZATION nonce_test"
                )
            }

            connection.commit()

        } catch (e: Exception) {
            connection.rollback()
            throw e
        }
    }
}

internal fun verifyUserLookupIndexes(
    dbName: String,
    password: String
) {
    val expected = mapOf(
        "payment_user_id_idx" to "payment",
        "refresh_token_user_id_idx" to "refresh_token",
        "user_info_tics_user_id_idx" to "user_info_tics",
        "user_program_user_id_idx" to "user_program",
        "store_entitlement_user_id_idx" to "store_entitlement"
    )

    val actual = mutableMapOf<String, String>()

    withIsolatedFlywayConnection(dbName, password) { connection ->
        connection.createStatement().use { statement ->

            statement.executeQuery(
                """
                SELECT
                    idx.relname AS index_name,
                    tbl.relname AS table_name,
                    pg_get_indexdef(i.indexrelid) AS index_definition
                FROM pg_index i
                JOIN pg_class idx ON idx.oid = i.indexrelid
                JOIN pg_class tbl ON tbl.oid = i.indrelid
                JOIN pg_namespace ns ON ns.oid = tbl.relnamespace
                WHERE ns.nspname = 'public'
                  AND i.indisvalid
                  AND i.indisready
                """.trimIndent()
            ).use { result ->

                while (result.next()) {
                    val indexName = result.getString(1)

                    if (indexName in expected) {
                        val tableName = result.getString(2)

                        assertEquals(
                            "CREATE INDEX $indexName ON public.$tableName USING btree (user_id)",
                            result.getString(3)
                        )

                        actual[indexName] = tableName
                    }
                }
            }
        }
    }

    assertEquals(expected, actual)

    println("ALL FIVE USER LOOKUP INDEXES VERIFIED")
}

class FlywayFreshMigrationTest {

    @Test
    fun migrateFreshDatabase() {

        val dbName = "calmed_flyway_fresh_check"

        val password = requireNotNull(
            System.getenv("NONCE_TEST_DB_PASSWORD")
        ) {
            "Missing test database password"
        }

        resetIsolatedFlywaySchema(dbName, password)

        val flyway = Flyway.configure()
            .dataSource(
                isolatedFlywayTestUrl(dbName),
                "nonce_test",
                password
            )
            .locations("classpath:db/migration")
            .defaultSchema("public")
            .baselineOnMigrate(false)
            .cleanDisabled(true)
            .load()

        val pending = flyway.info().pending()

        assertTrue(
            pending.any {
                it.version?.toString() == INDEX_MIGRATION_VERSION
            }
        )

        val expectedLatestVersion =
            pending.mapNotNull { it.version }.maxOrNull()

        val result = flyway.migrate()

        assertEquals(
            pending.size,
            result.migrationsExecuted
        )

        flyway.validate()

        assertEquals(
            expectedLatestVersion,
            flyway.info().current()?.version
        )

        assertEquals(0, flyway.info().pending().size)

        verifyUserLookupIndexes(dbName, password)

        assertEquals(
            0,
            flyway.migrate().migrationsExecuted
        )

        println("ALL FLYWAY MIGRATIONS VERIFIED SUCCESSFULLY")
    }
}