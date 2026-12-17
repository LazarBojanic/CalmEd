package com.calmed.calmedtics.database

import android.content.Context
import android.content.ContextWrapper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

@RunWith(AndroidJUnit4::class)
class AndroidDatabaseSecurityTest {

    @Test
    fun databaseKeyIsPersistedAndCanBeRecovered() =
        isolatedTest { context ->

            val storage = AndroidDatabaseKeyStore(context)

            val firstKey = storage.getOrCreate(
                allowCreate = true
            )

            val recoveredKey = storage.getOrCreate(
                allowCreate = false
            )

            try {
                assertEquals(32, firstKey.size)

                assertArrayEquals(
                    firstKey,
                    recoveredKey
                )

                val protectedFile = File(
                    context.noBackupFilesDir,
                    "calmed_database_key.v1"
                )

                assertTrue(protectedFile.exists())

                assertEquals(
                    61L,
                    protectedFile.length()
                )

                assertFalse(
                    protectedFile.readBytes()
                        .contentEquals(firstKey)
                )

            } finally {
                firstKey.fill(0)
                recoveredKey.fill(0)
            }
        }

    @Test
    fun migrationPreservesDataAndRejectsWrongKey() =
        isolatedTest { context ->

            val source =
                AndroidDatabaseEncryption.legacyFile(context)

            createLegacyDatabase(source, version = 4)

            val key = AndroidDatabaseKeyStore(context)
                .getOrCreate(allowCreate = true)

            val wrongKey = key.copyOf().apply {
                this[0] = (this[0].toInt() xor 1).toByte()
            }

            try {
                AndroidDatabaseEncryption.prepare(
                    context,
                    key
                )

                val encrypted =
                    AndroidDatabaseEncryption.encryptedFile(context)

                assertTrue(encrypted.exists())

                assertTrue(source.exists())

                verifyTestRecords(encrypted, key)

                val before = encrypted.readBytes()

                val wrongKeyResult = runCatching {
                    AndroidDatabaseEncryption.prepare(
                        context,
                        wrongKey
                    )
                }

                assertTrue(wrongKeyResult.isFailure)

                assertTrue(encrypted.exists())

                assertArrayEquals(
                    before,
                    encrypted.readBytes()
                )

                verifyTestRecords(encrypted, key)

                AndroidDatabaseEncryption
                    .removeLegacyDatabase(context)

                assertFalse(source.exists())

                assertTrue(encrypted.exists())

            } finally {
                key.fill(0)
                wrongKey.fill(0)
            }
        }

    @Test
    fun missingKeyDoesNotReplaceEncryptedDatabase() =
        isolatedTest { context ->

            val source =
                AndroidDatabaseEncryption.legacyFile(context)

            createLegacyDatabase(source, version = 4)

            val key = ByteArray(32)

            SecureRandom().nextBytes(key)

            try {
                AndroidDatabaseEncryption.prepare(
                    context,
                    key
                )

                val encrypted =
                    AndroidDatabaseEncryption.encryptedFile(context)

                val before = encrypted.readBytes()

                val result = runCatching {
                    AndroidDatabaseKeyStore(context)
                        .getOrCreate(
                            allowCreate = false
                        )
                }

                assertTrue(result.isFailure)

                assertTrue(encrypted.exists())

                assertArrayEquals(
                    before,
                    encrypted.readBytes()
                )

                assertFalse(
                    File(
                        context.noBackupFilesDir,
                        "calmed_database_key.v1"
                    ).exists()
                )

                verifyTestRecords(encrypted, key)

            } finally {
                key.fill(0)
            }
        }

    @Test
    fun unsupportedSchemaDoesNotDeleteOriginalDatabase() =
        isolatedTest { context ->

            val source =
                AndroidDatabaseEncryption.legacyFile(context)

            createLegacyDatabase(source, version = 99)

            val key = ByteArray(32)

            SecureRandom().nextBytes(key)

            try {
                val result = runCatching {
                    AndroidDatabaseEncryption.prepare(
                        context,
                        key
                    )
                }

                assertTrue(result.isFailure)

                assertTrue(source.exists())

                assertFalse(
                    AndroidDatabaseEncryption
                        .encryptedFile(context)
                        .exists()
                )

                BundledSQLiteDriver()
                    .open(source.absolutePath)
                    .use { connection ->

                        connection.prepare(
                            "SELECT COUNT(*) FROM test_progress"
                        ).use { statement ->
                            assertTrue(statement.step())
                            assertEquals(
                                1L,
                                statement.getLong(0)
                            )
                        }
                    }

            } finally {
                key.fill(0)
            }
        }

    private fun createLegacyDatabase(
        file: File,
        version: Int
    ) {

        BundledSQLiteDriver()
            .open(file.absolutePath)
            .use { connection ->

                connection.execSQL(
                    """
                    CREATE TABLE test_progress (
                        id INTEGER PRIMARY KEY,
                        completed INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                connection.execSQL(
                    """
                    INSERT INTO test_progress (
                        id,
                        completed
                    ) VALUES (1, 1)
                    """.trimIndent()
                )

                connection.execSQL(
                    "PRAGMA user_version = $version"
                )
            }
    }

    private fun verifyTestRecords(
        databaseFile: File,
        key: ByteArray
    ) {

        System.loadLibrary("sqlcipher")

        val errorHandler = DatabaseErrorHandler { _, error ->
            throw error
        }

        SQLiteDatabase.openDatabase(
            databaseFile.absolutePath,
            key,
            null,
            SQLiteDatabase.OPEN_READONLY or
                    SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            errorHandler,
            null
        ).use { database ->

            database.rawQuery(
                "PRAGMA cipher_version",
                emptyArray<String>()
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertFalse(cursor.getString(0).isNullOrBlank())
            }

            database.rawQuery(
                "SELECT completed FROM test_progress WHERE id = 1",
                emptyArray<String>()
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }

            database.rawQuery(
                "PRAGMA integrity_check",
                emptyArray<String>()
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("ok", cursor.getString(0))
            }
        }
    }

    private fun isolatedTest(
        action: (Context) -> Unit
    ) {

        val base =
            InstrumentationRegistry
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
            "calmed-room-security-",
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

            override fun getDatabasePath(name: String): File =
                File(
                    File(directory, "databases").apply {
                        mkdirs()
                    },
                    name
                )
        }

        try {
            action(context)
        } finally {
            directory.deleteRecursively()
        }
    }
}