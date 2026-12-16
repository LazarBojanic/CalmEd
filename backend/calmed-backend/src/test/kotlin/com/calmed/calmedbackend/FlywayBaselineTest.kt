package com.calmed.calmedbackend

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlywayBaselineTest {

    @Test
    fun baselineExistingSchema() {
        val dbName = "calmed_flyway_check"
        val baselineVersion = "20261211160000"

        val password = requireNotNull(
            System.getenv("NONCE_TEST_DB_PASSWORD")
        ) {
            "Missing test database password"
        }

        resetIsolatedFlywaySchema(dbName, password)

        val dbUrl = isolatedFlywayTestUrl(dbName)

        val initialFlyway = Flyway.configure()
            .dataSource(dbUrl, "nonce_test", password)
            .locations("classpath:db/migration")
            .defaultSchema("public")
            .target(baselineVersion)
            .baselineOnMigrate(false)
            .cleanDisabled(true)
            .load()

        initialFlyway.migrate()

        assertEquals(
            baselineVersion,
            initialFlyway.info().current()?.version?.toString()
        )

        // Simulate an existing schema without Flyway history.
        withIsolatedFlywayConnection(
            dbName,
            password
        ) { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "DROP TABLE public.flyway_schema_history"
                )
            }
        }

        val flyway = Flyway.configure()
            .dataSource(dbUrl, "nonce_test", password)
            .locations("classpath:db/migration")
            .defaultSchema("public")
            .baselineVersion(baselineVersion)
            .baselineDescription("Verified existing schema")
            .baselineOnMigrate(false)
            .cleanDisabled(true)
            .load()

        flyway.baseline()

        val pending = flyway.info().pending()

        assertTrue(
            pending.any {
                it.version?.toString() == INDEX_MIGRATION_VERSION
            }
        )

        assertTrue(
            pending.any {
                it.version?.toString() == UNIQUE_MIGRATION_VERSION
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

        println("FLYWAY BASELINE UPGRADE TEST: PASSED")
    }

    @Test
    fun upgradeExistingIndexedSchema() {
        val dbName = "calmed_flyway_check"

        val password = requireNotNull(
            System.getenv("NONCE_TEST_DB_PASSWORD")
        ) {
            "Missing test database password"
        }

        resetIsolatedFlywaySchema(dbName, password)

        val dbUrl = isolatedFlywayTestUrl(dbName)

        val previousFlyway = Flyway.configure()
            .dataSource(dbUrl, "nonce_test", password)
            .locations("classpath:db/migration")
            .defaultSchema("public")
            .target(INDEX_MIGRATION_VERSION)
            .baselineOnMigrate(false)
            .cleanDisabled(true)
            .load()

        previousFlyway.migrate()

        assertEquals(
            INDEX_MIGRATION_VERSION,
            previousFlyway.info().current()?.version?.toString()
        )

        val flyway = Flyway.configure()
            .dataSource(dbUrl, "nonce_test", password)
            .locations("classpath:db/migration")
            .defaultSchema("public")
            .baselineOnMigrate(false)
            .cleanDisabled(true)
            .load()

        val pending = flyway.info().pending()

        assertTrue(
            pending.any {
                it.version?.toString() == UNIQUE_MIGRATION_VERSION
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

        println("EXISTING INDEXED SCHEMA UPGRADE TEST: PASSED")
    }
}