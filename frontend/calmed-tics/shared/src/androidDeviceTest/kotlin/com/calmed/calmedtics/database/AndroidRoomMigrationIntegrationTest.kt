package com.calmed.calmedtics.database

import android.content.Context
import android.content.ContextWrapper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.calmed.calmedtics.model.raw.ExerciseCompletionEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AndroidRoomMigrationIntegrationTest {

    private val expectedProgress = listOf(
        ExerciseCompletionEntity(
            id = 101,
            week = 8,
            day = 2,
            userId = "migration-test-user",
            session = "MORNING",
            completed = true,
            timestamp = 1760000000000L
        ),
        ExerciseCompletionEntity(
            id = 102,
            week = 8,
            day = 2,
            userId = "migration-test-user",
            session = "EVENING",
            completed = true,
            timestamp = 1760000100000L
        )
    )

    @Test
    fun migrationFromVersion1PreservesLocalProgress() =
        runBlocking {
            verifyMigration(1)
        }

    @Test
    fun migrationFromVersion2PreservesLocalProgress() =
        runBlocking {
            verifyMigration(2)
        }

    @Test
    fun migrationFromVersion3PreservesLocalProgress() =
        runBlocking {
            verifyMigration(3)
        }
    @Test
    fun migrationFromVersion4PreservesLocalProgress() =
        runBlocking {

            verifyMigration(4)
        }

    @Test
    fun existingEncryptedVersion4MigratesToVersion5() =
        runBlocking {

            isolatedTest { context ->

                val legacyFile =
                    AndroidDatabaseEncryption.legacyFile(context)

                val encryptedFile =
                    AndroidDatabaseEncryption.encryptedFile(context)

                createLegacyDatabase(
                    legacyFile,
                    version = 4
                )

                // Prepare an encrypted version 4 fixture.
                // Room has not opened or upgraded it yet.
                getDatabaseBuilder(context)

                assertTrue(encryptedFile.exists())

                // Remove only the isolated test fixture.
                AndroidDatabaseEncryption.removeLegacyDatabase(
                    context
                )

                assertFalse(legacyFile.exists())

                val database = getAppDatabase(
                    getDatabaseBuilder(context)
                )

                try {

                    verifyProgress(database)

                    verifyDatabaseSchema(database)

                    assertEquals(
                        0,
                        database.getExerciseCompletionDao()
                            .getPendingCount("migration-test-user")
                    )

                } finally {

                    database.close()
                }
            }
        }

    private suspend fun verifyMigration(version: Int) {

        isolatedTest { context ->

            val legacyFile =
                AndroidDatabaseEncryption.legacyFile(context)

            val encryptedFile =
                AndroidDatabaseEncryption.encryptedFile(context)

            createLegacyDatabase(
                legacyFile,
                version
            )

            assertTrue(legacyFile.exists())
            assertFalse(encryptedFile.exists())

            val builder = getDatabaseBuilder(context)

            // The original database must remain until Room opens.
            assertTrue(legacyFile.exists())
            assertTrue(encryptedFile.exists())

            val database = getAppDatabase(builder)

            try {
                verifyProgress(database)
                verifyDatabaseSchema(database)

                assertFalse(
                    "Legacy database must be removed only after successful Room migration.",
                    legacyFile.exists()
                )

            } finally {
                database.close()
            }

            // Simulate application restart.
            val reopened = getAppDatabase(
                getDatabaseBuilder(context)
            )

            try {
                verifyProgress(reopened)
                verifyDatabaseSchema(reopened)

            } finally {
                reopened.close()
            }
        }
    }

    private suspend fun verifyProgress(
        database: AppDatabase
    ) {
        val actual = database
            .getExerciseCompletionDao()
            .getAllForUser("migration-test-user")
            .sortedBy { it.id }

        assertEquals(
            expectedProgress,
            actual
        )
    }

    private fun verifyDatabaseSchema(
        database: AppDatabase
    ) {
        val sqlite =
            database.openHelper.writableDatabase

        sqlite.query(
            "PRAGMA user_version"
        ).use { cursor ->

            assertTrue(cursor.moveToFirst())
            assertEquals(5, cursor.getInt(0))
        }

        sqlite.query(
            "PRAGMA cipher_version"
        ).use { cursor ->

            assertTrue(cursor.moveToFirst())
            assertFalse(
                cursor.getString(0).isNullOrBlank()
            )
        }

        sqlite.query(
            "PRAGMA integrity_check"
        ).use { cursor ->

            assertTrue(cursor.moveToFirst())
            assertEquals("ok", cursor.getString(0))
        }

        sqlite.query(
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
        ).use { cursor ->

            assertTrue(cursor.moveToFirst())
            assertEquals(6, cursor.getInt(0))
        }
    }

    private fun createLegacyDatabase(
        file: File,
        version: Int
    ) {
        require(version in 1..4)

        val ticTypeColumn =
            if (version == 2) "tick_type"
            else "tic_type"

        val ticFrequencyColumn =
            if (version == 2) "tick_frequency"
            else "tic_frequency"

        val followProgressColumn =
            if (version == 2) "follow_progress INTEGER,"
            else ""

        val identityHash = when (version) {
            1 -> "8a5e05c17665e0ded0c52bc8cca5ec3e"
            2 -> "8ee0a68d7faa690afcb3e0650ca9fff7"
            3 -> "3ca693e8a23c181d64676c328d8e8fd3"
            4 -> "8a5e05c17665e0ded0c52bc8cca5ec3e"
            else -> error("Unsupported test schema")
        }

        BundledSQLiteDriver()
            .open(file.absolutePath)
            .use { connection ->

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
                        'migration-test-user',
                        'test@example.invalid',
                        'Migration Test',
                        NULL,
                        1,
                        1,
                        1,
                        '2026-01-01',
                        '2026-01-01'
                    )
                    """.trimIndent()
                )

                // Local progress written without contacting the backend.
                expectedProgress.forEach { progress ->

                    connection.prepare(
                        """
                        INSERT INTO exercise_completion (
                            id,
                            week,
                            day,
                            userId,
                            session,
                            completed,
                            timestamp
                        ) VALUES (?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent()
                    ).use { statement ->

                        statement.bindLong(
                            1,
                            progress.id
                        )

                        statement.bindLong(
                            2,
                            progress.week.toLong()
                        )

                        statement.bindLong(
                            3,
                            progress.day.toLong()
                        )

                        statement.bindText(
                            4,
                            progress.userId
                        )

                        statement.bindText(
                            5,
                            progress.session
                        )

                        statement.bindLong(
                            6,
                            if (progress.completed) 1L else 0L
                        )

                        statement.bindLong(
                            7,
                            progress.timestamp
                        )

                        statement.step()
                    }
                }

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
                }

                connection.execSQL(
                    "PRAGMA user_version = $version"
                )
            }
    }

    private suspend fun isolatedTest(
        action: suspend (Context) -> Unit
    ) {

        val base = InstrumentationRegistry
            .getInstrumentation()
            .targetContext

        check(
            base.packageName.startsWith(
                "com.calmed.calmedtics.shared"
            )
        ) {
            "Only the isolated shared test application is allowed."
        }

        val directory = File.createTempFile(
            "calmed-room-migration-",
            ".tmp",
            base.cacheDir
        )

        check(directory.delete())
        check(directory.mkdirs())

        val context = object : ContextWrapper(base) {

            override fun getApplicationContext(): Context =
                this

            override fun getNoBackupFilesDir(): File =
                File(directory, "no_backup").apply {
                    mkdirs()
                }

            override fun getDatabasePath(name: String): File {

                val requested = File(name)

                val file = if (requested.isAbsolute) {
                    requested
                } else {
                    File(
                        File(directory, "databases"),
                        name
                    )
                }

                val resolved = file.canonicalFile

                check(
                    resolved.path.startsWith(
                        directory.canonicalPath + File.separator
                    )
                ) {
                    "Database path is outside isolated test directory."
                }

                resolved.parentFile?.mkdirs()

                return resolved
            }
        }
    }
}