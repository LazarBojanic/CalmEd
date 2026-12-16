package com.calmed.calmedbackend.config

import io.ktor.server.config.ApplicationConfig

data class DatabaseConfig(
	val databaseName: String,
	val databaseUsername: String,
	val databasePassword: String,
	val databaseIP: String,
	val databasePort: Int,
	val databaseDialect: String,
	val databaseDriver: String,
	val databaseUrl: String,
	val useFlyway: Boolean,
	val recreate: Boolean,
	val externalMigrations: Boolean = false,
) {

	override fun toString(): String {
		return "DatabaseConfig(" +
				"databaseName=$databaseName, " +
				"databaseUsername=$databaseUsername, " +
				"databasePassword=[REDACTED], " +
				"databaseIP=$databaseIP, " +
				"databasePort=$databasePort, " +
				"databaseDialect=$databaseDialect, " +
				"databaseDriver=$databaseDriver, " +
				"useFlyway=$useFlyway, " +
				"recreate=$recreate, " +
				"externalMigrations=$externalMigrations)"
	}

	companion object {

		private fun requiredCredential(
			config: ApplicationConfig,
			propertyName: String,
			environmentVariable: String
		): String {

			val value = config
				.propertyOrNull(propertyName)
				?.getString()

			require(!value.isNullOrBlank()) {
				"$environmentVariable must be explicitly configured and non-blank."
			}

			require(
				value != "\${$environmentVariable}" &&
						value != "\$$environmentVariable"
			) {
				"$environmentVariable must be resolved."
			}

			return value
		}

		fun from(config: ApplicationConfig): DatabaseConfig {

			val databaseName =
				config.property("database.name").getString()

			val databaseIP =
				config.property("database.ip").getString()

			val databaseDialect =
				config.property("database.dialect").getString()

			val databaseUsername = requiredCredential(
				config,
				"database.username",
				"DATABASE_USERNAME"
			)

			val databasePassword = requiredCredential(
				config,
				"database.password",
				"DATABASE_PASSWORD"
			)

			require(
				!databasePassword.trim().equals(
					"postgres",
					ignoreCase = true
				)
			) {
				"Default PostgreSQL password is forbidden."
			}

			val databasePort =
				config.property("database.port").getString().toInt()

			val externalMigrations = config
				.propertyOrNull("database.external_migrations")
				?.getString()
				?.toBooleanStrict()
				?: false

			if (externalMigrations) {
				require(databaseUsername == "calmed_app") {
					"External migration mode requires the dedicated backend database user."
				}
			}

			return DatabaseConfig(
				databaseName = databaseName,
				databaseUsername = databaseUsername,
				databasePassword = databasePassword,
				databaseIP = databaseIP,
				databasePort = databasePort,
				databaseDialect = databaseDialect,
				databaseDriver = config
					.property("database.driver")
					.getString(),
				databaseUrl =
					"jdbc:$databaseDialect://$databaseIP:$databasePort/$databaseName",
				useFlyway = config
					.property("database.use_flyway")
					.getString()
					.toBoolean(),
				recreate = config
					.property("database.recreate")
					.getString()
					.toBoolean(),
				externalMigrations = externalMigrations
			)
		}
	}
}