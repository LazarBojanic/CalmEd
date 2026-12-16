package com.calmed.calmedbackend.database

import org.flywaydb.core.Flyway

fun main() {
    val jdbcUrl = requiredMigrationEnv("MIGRATION_JDBC_URL")
    val username = requiredMigrationEnv("MIGRATION_DB_USERNAME")
    val password = requiredMigrationEnv("MIGRATION_DB_PASSWORD")

    require(username == "calmed_migrator") {
        "Flyway must run using the dedicated migration user."
    }

    require(jdbcUrl.startsWith("jdbc:postgresql://")) {
        "Invalid PostgreSQL migration URL."
    }

    val flyway = Flyway.configure()
        .dataSource(jdbcUrl, username, password)
        .locations("classpath:db/migration")
        .defaultSchema("public")
        .baselineOnMigrate(false)
        .cleanDisabled(true)
        .validateOnMigrate(true)
        .load()

    val result = flyway.migrate()

    flyway.validate()

    println("Flyway migrations executed: ${result.migrationsExecuted}")
    println("CALMED FLYWAY MIGRATION SUCCESSFUL")
}

private fun requiredMigrationEnv(name: String): String {
    return System.getenv(name)
        ?.takeIf { it.isNotBlank() }
        ?: error("Missing required migration variable: $name")
}