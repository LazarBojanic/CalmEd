package com.calmed.calmedbackend

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.sql.DriverManager

class FlywayBaselineTest {

    @Test
    fun baselineExistingSchema() {

        val dbUrl =
            "jdbc:postgresql://127.0.0.1:55432/calmed_flyway_check"

        val dbUser = "nonce_test"

        val baselineVersion = "20261211160000"

        val password = requireNotNull(
            System.getenv("NONCE_TEST_DB_PASSWORD")
        ) {
            "Missing test database password"
        }

        DriverManager.getConnection(
            dbUrl, dbUser, password
        ).use { connection ->

            connection.createStatement().use { statement ->

                statement.executeQuery(
                    "SELECT current_database()"
                ).use { result ->
                    check(result.next())
                    check(
                        result.getString(1) == "calmed_flyway_check"
                    ) {
                        "Only the isolated Flyway test database is allowed"
                    }
                }
            }
        }

        val flyway = Flyway.configure()
            .dataSource(dbUrl, dbUser, password)
            .locations("classpath:db/migration")
            .baselineVersion(baselineVersion)
            .baselineDescription("Verified existing schema")
            .baselineOnMigrate(false)
            .cleanDisabled(true)
            .load()

        flyway.baseline()

        flyway.validate()

        val result = flyway.migrate()

        assertEquals(0, result.migrationsExecuted)

        assertEquals(
            baselineVersion,
            flyway.info().current()?.version?.toString()
        )

        println("FLYWAY BASELINE VERIFIED SUCCESSFULLY")
    }
}