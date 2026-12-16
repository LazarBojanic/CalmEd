package com.calmed.calmedbackend

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.sql.DriverManager

class FlywayFreshMigrationTest {

    @Test
    fun migrateFreshDatabase() {

        val dbUrl =
            "jdbc:postgresql://127.0.0.1:55432/calmed_flyway_fresh_check"

        val dbUser = "nonce_test"

        val password = requireNotNull(
            System.getenv("NONCE_TEST_DB_PASSWORD")
        ) {
            "Missing test database password"
        }

        DriverManager.getConnection(
            dbUrl, dbUser, password
        ).use { connection ->

            connection.autoCommit = false

            try {
                connection.createStatement().use { statement ->

                    statement.executeQuery(
                        "SELECT current_database(), current_user"
                    ).use { result ->

                        check(result.next())

                        check(
                            result.getString(1) ==
                                    "calmed_flyway_fresh_check" &&
                                    result.getString(2) == "nonce_test"
                        ) {
                            "Only the isolated fresh test database is allowed"
                        }
                    }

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

        val flyway = Flyway.configure()
            .dataSource(dbUrl, dbUser, password)
            .locations("classpath:db/migration")
            .defaultSchema("public")
            .baselineOnMigrate(false)
            .cleanDisabled(true)
            .load()

        val result = flyway.migrate()

        assertEquals(8, result.migrationsExecuted)

        flyway.validate()

        assertEquals(
            "20261211160000",
            flyway.info().current()?.version?.toString()
        )

        assertEquals(
            0,
            flyway.info().pending().size
        )

        val repeatedResult = flyway.migrate()

        assertEquals(
            0,
            repeatedResult.migrationsExecuted
        )

        println("ALL FLYWAY MIGRATIONS VERIFIED SUCCESSFULLY")
        println("REPEATED MIGRATION TEST: PASSED")
    }
}