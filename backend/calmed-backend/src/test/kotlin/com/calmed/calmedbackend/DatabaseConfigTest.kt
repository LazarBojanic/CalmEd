package com.calmed.calmedbackend

import com.calmed.calmedbackend.config.DatabaseConfig
import io.ktor.server.config.MapApplicationConfig
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class DatabaseConfigTest {

    companion object {
        private const val TEST_PASSWORD =
            "synthetic-test-password-not-used-in-production"
    }

    @Test
    fun validExplicitCredentialsAreAccepted() {
        val config = DatabaseConfig.from(
            configuration()
        )

        assertEquals(
            "calmed_app",
            config.databaseUsername
        )

        assertEquals(
            TEST_PASSWORD,
            config.databasePassword
        )

        assertTrue(config.externalMigrations)
        assertTrue(config.useFlyway)
        assertFalse(config.recreate)
    }

    @Test
    fun missingUsernameIsRejected() {
        assertRejected(
            configuration(username = null),
            "DATABASE_USERNAME"
        )
    }

    @Test
    fun missingPasswordIsRejected() {
        assertRejected(
            configuration(password = null),
            "DATABASE_PASSWORD"
        )
    }

    @Test
    fun emptyUsernameIsRejected() {
        assertRejected(
            configuration(username = ""),
            "DATABASE_USERNAME"
        )
    }

    @Test
    fun blankUsernameIsRejected() {
        assertRejected(
            configuration(username = "   "),
            "DATABASE_USERNAME"
        )
    }

    @Test
    fun emptyPasswordIsRejected() {
        assertRejected(
            configuration(password = ""),
            "DATABASE_PASSWORD"
        )
    }

    @Test
    fun blankPasswordIsRejected() {
        assertRejected(
            configuration(password = "   "),
            "DATABASE_PASSWORD"
        )
    }

    @Test
    fun defaultPostgresqlPasswordIsRejected() {
        assertRejected(
            configuration(password = "postgres"),
            "Default PostgreSQL password is forbidden"
        )
    }

    @Test
    fun defaultPasswordWithDifferentCaseIsRejected() {
        assertRejected(
            configuration(password = "POSTGRES"),
            "Default PostgreSQL password is forbidden"
        )
    }

    @Test
    fun unresolvedUsernameIsRejected() {
        assertRejected(
            configuration(
                username = "\${DATABASE_USERNAME}"
            ),
            "DATABASE_USERNAME"
        )
    }

    @Test
    fun unresolvedPasswordIsRejected() {
        assertRejected(
            configuration(
                password = "\${DATABASE_PASSWORD}"
            ),
            "DATABASE_PASSWORD"
        )
    }

    @Test
    fun adminUserIsRejectedInExternalMigrationMode() {
        assertRejected(
            configuration(username = "postgres"),
            "dedicated backend database user"
        )
    }

    @Test
    fun migrationUserIsRejectedInExternalMigrationMode() {
        assertRejected(
            configuration(username = "calmed_migrator"),
            "dedicated backend database user"
        )
    }

    @Test
    fun explicitLocalDevelopmentCredentialsAreAccepted() {
        val config = DatabaseConfig.from(
            configuration(
                username = "local_developer",
                externalMigrations = false
            )
        )

        assertEquals(
            "local_developer",
            config.databaseUsername
        )

        assertFalse(config.externalMigrations)
    }

    @Test
    fun passwordIsRedactedFromConfigurationString() {
        val config = DatabaseConfig.from(
            configuration()
        )

        val output = config.toString()

        assertFalse(
            output.contains(TEST_PASSWORD)
        )

        assertTrue(
            output.contains("[REDACTED]")
        )
    }

    private fun configuration(
        username: String? = "calmed_app",
        password: String? = TEST_PASSWORD,
        externalMigrations: Boolean = true
    ): MapApplicationConfig {

        val properties = mutableListOf(
            "database.name" to "calmed_test",
            "database.ip" to "127.0.0.1",
            "database.port" to "5432",
            "database.dialect" to "postgresql",
            "database.driver" to "org.postgresql.Driver",
            "database.use_flyway" to "true",
            "database.recreate" to "false",
            "database.external_migrations" to
                    externalMigrations.toString()
        )

        username?.let {
            properties.add(
                "database.username" to it
            )
        }

        password?.let {
            properties.add(
                "database.password" to it
            )
        }

        return MapApplicationConfig(
            *properties.toTypedArray()
        )
    }

    private fun assertRejected(
        config: MapApplicationConfig,
        expectedMessage: String
    ) {
        val exception = assertThrows(
            IllegalArgumentException::class.java
        ) {
            DatabaseConfig.from(config)
        }

        assertTrue(
            exception.message.orEmpty()
                .contains(expectedMessage),
            "Unexpected validation error: ${exception.message}"
        )
    }
}