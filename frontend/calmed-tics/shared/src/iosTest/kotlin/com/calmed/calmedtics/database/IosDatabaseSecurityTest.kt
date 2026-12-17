@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.calmed.calmedtics.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.NativeSQLiteDriver
import androidx.sqlite.execSQL
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFails

class IosDatabaseSecurityTest {

    private val fileManager = NSFileManager.defaultManager

    // Synthetic keys used exclusively by isolated tests.
    private fun testKey(): ByteArray =
        ByteArray(32) { (it + 1).toByte() }

    private fun wrongKey(): ByteArray =
        ByteArray(32) { (it + 65).toByte() }

    @Test
    fun migrationPreservesDataAndRejectsWrongKey() {

        withIsolatedDatabase { paths ->

            createLegacyDatabase(paths.legacy, 3)

            val driver = IosSqlCipherDriver(testKey())

            assertTrue(
                IosDatabaseEncryption.canCreateKey(paths)
            )

            IosDatabaseEncryption.prepare(paths, driver)

            assertTrue(
                fileManager.fileExistsAtPath(paths.encrypted)
            )

            assertTrue(
                fileManager.fileExistsAtPath(paths.legacy)
            )

            driver.open(paths.encrypted).use { connection ->

                verifyUserData(connection)

                assertEquals(
                    3L,
                    queryLong(
                        connection,
                        "PRAGMA user_version"
                    )
                )

                assertEquals(
                    "ok",
                    queryString(
                        connection,
                        "PRAGMA integrity_check"
                    )
                )

                assertTrue(
                    queryString(
                        connection,
                        "PRAGMA cipher_version"
                    ).isNotBlank()
                )
            }

            // Opening encrypted data with a wrong key must fail.
            assertFails {
                IosSqlCipherDriver(wrongKey())
                    .open(paths.encrypted)
                    .use { connection ->

                        queryLong(
                            connection,
                            "SELECT COUNT(*) FROM sqlite_master"
                        )
                    }
            }

            // Opening encrypted data without a key must fail.
            assertFails {
                NativeSQLiteDriver()
                    .open(paths.encrypted)
                    .use { connection ->

                        queryLong(
                            connection,
                            "SELECT COUNT(*) FROM sqlite_master"
                        )
                    }
            }

            // Failed access must not damage the database.
            driver.open(paths.encrypted).use { connection ->
                verifyUserData(connection)
            }
        }
    }

    @Test
    fun existingEncryptedDatabaseDisallowsNewKey() {

        withIsolatedDatabase { paths ->

            createLegacyDatabase(paths.legacy, 3)

            val driver = IosSqlCipherDriver(testKey())

            IosDatabaseEncryption.prepare(paths, driver)

            assertFalse(
                IosDatabaseEncryption.canCreateKey(paths)
            )

            assertFails {
                IosDatabaseEncryption.prepare(
                    paths,
                    IosSqlCipherDriver(wrongKey())
                )
            }

            assertTrue(
                fileManager.fileExistsAtPath(paths.encrypted)
            )

            driver.open(paths.encrypted).use { connection ->
                verifyUserData(connection)
            }
        }
    }

    @Test
    fun unsupportedSchemaDoesNotDeleteOriginalDatabase() {

        withIsolatedDatabase { paths ->

            createLegacyDatabase(paths.legacy, 99)

            assertFails {
                IosDatabaseEncryption.prepare(
                    paths,
                    IosSqlCipherDriver(testKey())
                )
            }

            assertTrue(
                fileManager.fileExistsAtPath(paths.legacy)
            )

            assertFalse(
                fileManager.fileExistsAtPath(paths.encrypted)
            )

            NativeSQLiteDriver()
                .open(paths.legacy)
                .use { connection ->

                    assertEquals(
                        99L,
                        queryLong(
                            connection,
                            "PRAGMA user_version"
                        )
                    )

                    verifyUserData(connection)
                }
        }
    }

    @Test
    fun legacyDatabaseIsPreservedUntilRoomMigrationCompletes() {

        withIsolatedDatabase { paths ->

            createLegacyDatabase(paths.legacy, 3)

            val driver = IosSqlCipherDriver(testKey())

            IosDatabaseEncryption.prepare(paths, driver)

            driver.open(paths.encrypted).use { connection ->

                assertFails {
                    IosDatabaseEncryption.removeLegacyDatabase(
                        paths,
                        connection
                    )
                }

                assertTrue(
                    fileManager.fileExistsAtPath(paths.legacy)
                )

                verifyUserData(connection)
            }
        }
    }

    @Test
    fun freshDatabaseUsesEncryption() {

        withIsolatedDatabase { paths ->

            assertTrue(
                IosDatabaseEncryption.canCreateKey(paths)
            )

            val driver = IosSqlCipherDriver(testKey())

            IosDatabaseEncryption.prepare(paths, driver)

            assertFalse(
                fileManager.fileExistsAtPath(paths.legacy)
            )

            driver.open(paths.encrypted).use { connection ->

                connection.execSQL(
                    """
                    CREATE TABLE security_test (
                        id INTEGER PRIMARY KEY,
                        value TEXT NOT NULL
                    )
                    """.trimIndent()
                )

                connection.execSQL(
                    """
                    INSERT INTO security_test VALUES (
                        1,
                        'synthetic-test-data'
                    )
                    """.trimIndent()
                )

                connection.execSQL(
                    "PRAGMA user_version = 4"
                )
            }

            assertFalse(
                IosDatabaseEncryption.canCreateKey(paths)
            )

            driver.open(paths.encrypted).use { connection ->

                assertEquals(
                    "synthetic-test-data",
                    queryString(
                        connection,
                        "SELECT value FROM security_test"
                    )
                )
            }

            assertFails {
                NativeSQLiteDriver()
                    .open(paths.encrypted)
                    .use { connection ->

                        queryLong(
                            connection,
                            "SELECT COUNT(*) FROM sqlite_master"
                        )
                    }
            }
        }
    }

    private fun createLegacyDatabase(
        path: String,
        version: Int
    ) {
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
                    tic_type TEXT,
                    tic_frequency TEXT,
                    tic_duration TEXT,
                    goal TEXT,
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
                    '3ca693e8a23c181d64676c328d8e8fd3'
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
                INSERT INTO user_info_tics VALUES (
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

            connection.execSQL(
                "PRAGMA user_version = $version"
            )
        }
    }

    private fun verifyUserData(
        connection: SQLiteConnection
    ) {

        assertEquals(
            "test@example.invalid",
            queryString(
                connection,
                """SELECT email FROM "user""""
            )
        )

        assertEquals(
            "Synthetic test goal",
            queryString(
                connection,
                "SELECT goal FROM user_info_tics"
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

    private fun queryString(
        connection: SQLiteConnection,
        sql: String
    ): String {

        connection.prepare(sql).use { statement ->

            assertTrue(statement.step())

            return statement.getText(0)
        }
    }

    private fun queryLong(
        connection: SQLiteConnection,
        sql: String
    ): Long {

        connection.prepare(sql).use { statement ->

            assertTrue(statement.step())

            return statement.getLong(0)
        }
    }

    private fun withIsolatedDatabase(
        action: (IosDatabasePaths) -> Unit
    ) {
        IosSqlCipherDriver.requireSqlCipherAvailable()

        val directory =
            "${NSTemporaryDirectory()}/calmed-test-${NSUUID().UUIDString}"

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