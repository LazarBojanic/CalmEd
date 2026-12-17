package com.calmed.calmedtics.database

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

internal fun schemaUpgradeStatements(
    fromVersion: Int
): List<String> = when (fromVersion) {
    1 -> emptyList()

    2 -> listOf(
        """
        CREATE TABLE user_info_tics_new (
            id TEXT NOT NULL,
            userId TEXT NOT NULL,
            preferred_name TEXT,
            age INTEGER,
            stress_level INTEGER,
            tic_type TEXT,
            tic_frequency TEXT,
            tic_duration TEXT,
            goal TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            PRIMARY KEY(id)
        )
        """.trimIndent(),

        """
        INSERT INTO user_info_tics_new (
            id,
            userId,
            preferred_name,
            age,
            stress_level,
            tic_type,
            tic_frequency,
            tic_duration,
            goal,
            created_at,
            updated_at
        )
        SELECT
            id,
            userId,
            preferred_name,
            age,
            stress_level,
            tick_type,
            tick_frequency,
            tic_duration,
            goal,
            created_at,
            updated_at
        FROM user_info_tics
        """.trimIndent(),

        "DROP TABLE user_info_tics",

        """
        ALTER TABLE user_info_tics_new
        RENAME TO user_info_tics
        """.trimIndent(),

        CREATE_PROGRAM_EXERCISE_TABLE,
        CREATE_EXERCISE_GROUP_TABLE
    )

    3 -> listOf(
        CREATE_PROGRAM_EXERCISE_TABLE,
        CREATE_EXERCISE_GROUP_TABLE
    )

    else -> error(
        "Unsupported Room schema version: $fromVersion"
    )
}

internal fun roomSchemaMigrations(): Array<Migration> =
    arrayOf(
        migrationTo4(1),
        migrationTo4(2),
        migrationTo4(3)
    )

private fun migrationTo4(
    fromVersion: Int
): Migration = object : Migration(fromVersion, 4) {

    override fun migrate(connection: SQLiteConnection) {
        schemaUpgradeStatements(fromVersion)
            .forEach { statement ->
                connection.execSQL(statement)
            }
    }
}

private val CREATE_PROGRAM_EXERCISE_TABLE = """
    CREATE TABLE IF NOT EXISTS program_exercise (
        id TEXT NOT NULL,
        week_number INTEGER NOT NULL,
        group_id INTEGER,
        title TEXT NOT NULL,
        description TEXT,
        token_480 TEXT NOT NULL,
        token_720 TEXT NOT NULL,
        token_1080 TEXT NOT NULL,
        preview_token TEXT NOT NULL,
        thumbnail_token TEXT NOT NULL,
        preview_thumbnail_token TEXT NOT NULL,
        playback_id TEXT NOT NULL,
        preview_playback_id TEXT NOT NULL,
        thumbnail_url TEXT NOT NULL,
        preview_thumbnail_url TEXT NOT NULL,
        duration_seconds INTEGER,
        visibility TEXT NOT NULL,
        created_at TEXT NOT NULL,
        updated_at TEXT NOT NULL,
        PRIMARY KEY(id)
    )
""".trimIndent()

private val CREATE_EXERCISE_GROUP_TABLE = """
    CREATE TABLE IF NOT EXISTS exercise_group (
        id INTEGER NOT NULL,
        name TEXT NOT NULL,
        description TEXT,
        PRIMARY KEY(id)
    )
""".trimIndent()