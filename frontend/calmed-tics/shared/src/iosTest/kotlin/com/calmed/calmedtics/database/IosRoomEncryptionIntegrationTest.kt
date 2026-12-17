@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.calmed.calmedtics.database

import androidx.room.PooledConnection
import androidx.room.useWriterConnection
import androidx.sqlite.driver.NativeSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class IosRoomEncryptionIntegrationTest {

    private val fileManager = NSFileManager.defaultManager

    private fun testKey(): ByteArray =
        ByteArray(32) { (it + 1).toByte() }

    @Test
    fun migrateLegacyVersion1ToEncryptedVersion5() = runBlocking {
        verifyMigration(1)
    }

    @Test
    fun migrateLegacyVersion2ToEncryptedVersion5() = runBlocking {
        verifyMigration(2)
    }

    @Test
    fun migrateLegacyVersion3ToEncryptedVersion5() = runBlocking {
        verifyMigration(3)
    }

    @Test
    fun freshRoomDatabaseUsesEncryptedVersion5() = runBlocking {

        withIsolatedDatabase { paths ->

            val database = getAppDatabase(
                encryptedDatabaseBuilder(
                    paths,
                    IosSqlCipherDriver(testKey())
                )
            )

            try {
                database.useWriterConnection { connection ->

                    verifySchema(connection)

                    assertEquals(
                        0L,
                        queryLong(
                            connection,
                            """SELECT COUNT(*) FROM "user""""
                        )
                    )
                }

                assertTrue(
                    fileManager.fileExistsAtPath(paths.encrypted)
                )

                assertFalse(
                    fileManager.fileExistsAtPath(paths.legacy)
                )

            } finally {
                database.close()
            }
        }
    }
    @Test
    fun migrateLegacyVersion4ToEncryptedVersion5() =
        runBlocking {

            verifyMigration(4)
        }

    @Test
    fun existingEncryptedVersion4MigratesToVersion5() =
        runBlocking {

            withIsolatedDatabase { paths ->

                createLegacyDatabase(
                    paths.legacy,
                    version = 4
                )

                IosDatabaseEncryption.prepare(
                    paths,
                    IosSqlCipherDriver(testKey())
                )

                assertTrue(
                    fileManager.fileExistsAtPath(
                        paths.encrypted
                    )
                )

                // Remove only the isolated test fixture.
                assertTrue(
                    fileManager.removeItemAtPath(
                        paths.legacy,
                        error = null
                    )
                )

                val database = getAppDatabase(
                    encryptedDatabaseBuilder(
                        paths,
                        IosSqlCipherDriver(testKey())
                    )
                )

                try {

                    database.useWriterConnection { connection ->

                        verifySchema(connection)

                        verifyUserData(connection)
                    }

                    assertEquals(
                        0,
                        database.getExerciseCompletionDao()
                            .getPendingCount("test-user-id")
                    )

                } finally {

                    database.close()
                }
            }
        }

    private suspend fun verifyMigration(version: Int) {

        withIsolatedDatabase { paths ->

            createLegacyDatabase(paths.legacy, version)

            val builder = encryptedDatabaseBuilder(
                paths,
                IosSqlCipherDriver(testKey())
            )

            // The original database must still exist before Room opens.
            assertTrue(
                fileManager.fileExistsAtPath(paths.legacy)
            )

            val database = getAppDatabase(builder)

            try {
                database.useWriterConnection { connection ->

                    verifySchema(connection)
                    verifyUserData(connection)

                    if (version == 1 || version == 4) {

                        assertEquals(
                            "Test exercise",
                            queryString(
                                connection,
                                "SELECT title FROM program_exercise"
                            )
                        )

                        assertEquals(
                            "Test group",
                            queryString(
                                connection,
                                "SELECT name FROM exercise_group"
                            )
                        )
                    }
                }

                assertTrue(
                    fileManager.fileExistsAtPath(paths.encrypted)
                )

                assertFalse(
                    fileManager.fileExistsAtPath(paths.legacy),
                    "Legacy database was not removed after Room migration."
                )

            } finally {
                database.close()
            }

            // Verify that the encrypted Room database survives reopening.
            val reopened = getAppDatabase(
                encryptedDatabaseBuilder(
                    paths,
                    IosSqlCipherDriver(testKey())
                )
            )

            try {
                reopened.useWriterConnection { connection ->

                    verifySchema(connection)
                    verifyUserData(connection)
                }

            } finally {
                reopened.close()
            }
        }
    }

    private suspend fun verifySchema(
        connection: PooledConnection
    ) {

        assertEquals(
            5L,
            queryLong(
                connection,
                "PRAGMA user_version"
            )
        )

        assertTrue(
            queryString(
                connection,
                "PRAGMA cipher_version"
            ).isNotBlank()
        )

        assertEquals(
            "ok",
            queryString(
                connection,
                "PRAGMA integrity_check"
            )
        )

        assertEquals(
            6L,
            queryLong(
                connection,
                """
            SELECT COUNT(*)
            FROM sqlite_master
            WHERE type = 'table'
              AND name IN (
                'user',
                'user_info_tics',
                'exercise_completion',
                'program_exercise',
                'exercise_group',
                'pending_exercise_progress'
              )
            """.trimIndent()
            )
        )
    }

    private suspend fun verifyUserData(
        connection: PooledConnection
    ) {

        assertEquals(
            "test@example.invalid",
            queryString(
                connection,
                "SELECT email FROM \"user\""
            )
        )

        assertEquals(
            "Test User",
            queryString(
                connection,
                "SELECT username FROM \"user\""
            )
        )

        assertEquals(
            "MOTOR",
            queryString(
                connection,
                "SELECT tic_type FROM user_info_tics"
            )
        )

        assertEquals(
            "DAILY",
            queryString(
                connection,
                "SELECT tic_frequency FROM user_info_tics"
            )
        )

        assertEquals(
            5L,
            queryLong(
                connection,
                "SELECT stress_level FROM user_info_tics"
            )
        )

        assertEquals(
            8L,
            queryLong(
                connection,
                "SELECT week FROM exercise_completion"
            )
        )

        assertEquals(
            1L,
            queryLong(
                connection,
                "SELECT completed FROM exercise_completion"
            )
        )
    }

    private fun createLegacyDatabase(
        path: String,
        version: Int
    ) {

        require(version in 1..4)

        val ticTypeColumn =
            if (version == 2) "tick_type" else "tic_type"

        val ticFrequencyColumn =
            if (version == 2) "tick_frequency" else "tic_frequency"

        val followProgressColumn =
            if (version == 2) "follow_progress INTEGER," else ""

        val identityHash = when (version) {
            1 -> "8a5e05c17665e0ded0c52bc8cca5ec3e"
            2 -> "8ee0a68d7faa690afcb3e0650ca9fff7"
            3 -> "3ca693e8a23c181d64676c328d8e8fd3"
            4 -> "8a5e05c17665e0ded0c52bc8cca5ec3e"
            else -> error("Unsupported test schema")
        }

        NativeSQLiteDriver().open(path).use { connection ->

            connection.execSQL(
                """
                CREATE TABLE "user" (
                    id TEXT NOT NULL PRIMARY KEY,
                    email TEXT NOT NULL,
                    username TEXT NOT NULL,
                    profileImageUrl TEXT,
                    is_email_verified INTEGER NOT NULL,
                    is_onboarded INTEGER NOT NULL,
                    confirm_over_eighteen INTEGER NOT NULL,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
                """.trimIndent()
            )

            connection.execSQL(
                """
                CREATE TABLE user_info_tics (
                    id TEXT NOT NULL PRIMARY KEY,
                    userId TEXT NOT NULL,
                    preferred_name TEXT,
                    age INTEGER,
                    stress_level INTEGER,
                    $ticTypeColumn TEXT,
                    $ticFrequencyColumn TEXT,
                    tic_duration TEXT,
                    goal TEXT,
                    $followProgressColumn
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
                """.trimIndent()
            )

            connection.execSQL(
                """
                CREATE TABLE exercise_completion (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    week INTEGER NOT NULL,
                    day INTEGER NOT NULL,
                    userId TEXT NOT NULL,
                    session TEXT NOT NULL,
                    completed INTEGER NOT NULL,
                    timestamp INTEGER NOT NULL
                )
                """.trimIndent()
            )

            connection.execSQL(
                """
                CREATE TABLE room_master_table (
                    id INTEGER PRIMARY KEY,
                    identity_hash TEXT
                )
                """.trimIndent()
            )

            connection.execSQL(
                """
                INSERT INTO room_master_table VALUES (
                    42,
                    '$identityHash'
                )
                """.trimIndent()
            )

            connection.execSQL(
                """
                INSERT INTO "user" VALUES (
                    'test-user-id',
                    'test@example.invalid',
                    'Test User',
                    NULL,
                    1,
                    1,
                    1,
                    '2026-01-01',
                    '2026-01-01'
                )
                """.trimIndent()
            )

            connection.execSQL(
                """
                INSERT INTO user_info_tics (
                    id,
                    userId,
                    preferred_name,
                    age,
                    stress_level,
                    $ticTypeColumn,
                    $ticFrequencyColumn,
                    tic_duration,
                    goal,
                    created_at,
                    updated_at
                ) VALUES (
                    'test-info-id',
                    'test-user-id',
                    'Test',
                    30,
                    5,
                    'MOTOR',
                    'DAILY',
                    'TEST',
                    'Synthetic test goal',
                    '2026-01-01',
                    '2026-01-01'
                )
                """.trimIndent()
            )

            connection.execSQL(
                """
                INSERT INTO exercise_completion (
                    week,
                    day,
                    userId,
                    session,
                    completed,
                    timestamp
                ) VALUES (
                    8,
                    2,
                    'test-user-id',
                    'MORNING',
                    1,
                    123456789
                )
                """.trimIndent()
            )

            if (version == 1 || version == 4) {

                connection.execSQL(
                    """
                    CREATE TABLE program_exercise (
                        id TEXT NOT NULL PRIMARY KEY,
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
                        updated_at TEXT NOT NULL
                    )
                    """.trimIndent()
                )

                connection.execSQL(
                    """
                    CREATE TABLE exercise_group (
                        id INTEGER NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        description TEXT
                    )
                    """.trimIndent()
                )

                connection.execSQL(
                    """
                    INSERT INTO exercise_group VALUES (
                        1,
                        'Test group',
                        NULL
                    )
                    """.trimIndent()
                )

                connection.execSQL(
                    """
                    INSERT INTO program_exercise VALUES (
                        'test-exercise-id',
                        8,
                        1,
                        'Test exercise',
                        NULL,
                        'token',
                        'token',
                        'token',
                        'token',
                        'token',
                        'token',
                        'playback',
                        'preview',
                        'thumbnail',
                        'preview-thumbnail',
                        60,
                        'TEST',
                        '2026-01-01',
                        '2026-01-01'
                    )
                    """.trimIndent()
                )
            }

            connection.execSQL(
                "PRAGMA user_version = $version"
            )
        }
    }

    private suspend fun queryLong(
        connection: PooledConnection,
        sql: String
    ): Long =
        connection.usePrepared(sql) { statement ->

            assertTrue(statement.step())

            statement.getLong(0)
        }

    private suspend fun queryString(
        connection: PooledConnection,
        sql: String
    ): String =
        connection.usePrepared(sql) { statement ->

            assertTrue(statement.step())

            statement.getText(0)
        }

    private suspend fun withIsolatedDatabase(
        action: suspend (IosDatabasePaths) -> Unit
    ) {
        IosSqlCipherDriver.requireSqlCipherAvailable()

        val directory =
            "${NSTemporaryDirectory()}/calmed-room-test-${NSUUID().UUIDString}"

        assertTrue(
            fileManager.createDirectoryAtPath(
                directory,
                withIntermediateDirectories = true,
                attributes = null,
                error = null
            )
        )

        val paths = IosDatabasePaths(
            directory = directory,
            legacy = "$directory/calmed.db",
            encrypted = "$directory/calmed-encrypted.db",
            temporary = "$directory/calmed-encrypted.db.migrating"
        )

        try {
            action(paths)
        } finally {
            assertTrue(
                fileManager.removeItemAtPath(
                    directory,
                    error = null
                )
            )
        }
    }
}