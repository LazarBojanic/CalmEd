package com.calmed.calmedtics.database

import android.content.Context
import android.system.Os
import android.system.OsConstants
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.io.FileOutputStream

internal object AndroidDatabaseEncryption {

    private const val LEGACY_NAME = "calmed.db"

    private const val ENCRYPTED_NAME = "calmed-encrypted.db"

    private const val TEMP_NAME = "calmed-encrypted.db.migrating"

    private val SQLITE_HEADER =
        "SQLite format 3\u0000".toByteArray(Charsets.UTF_8)

    private val errorHandler = DatabaseErrorHandler { _, exception ->
        throw exception
    }

    fun legacyFile(context: Context): File =
        context.getDatabasePath(LEGACY_NAME)

    fun encryptedFile(context: Context): File =
        File(context.noBackupFilesDir, ENCRYPTED_NAME)

    @Synchronized
    fun prepare(context: Context, key: ByteArray) {

        System.loadLibrary("sqlcipher")

        val legacy = legacyFile(context)
        val encrypted = encryptedFile(context)

        val temporary = File(
            context.noBackupFilesDir,
            TEMP_NAME
        )

        if (encrypted.exists()) {
            verifyEncryptedDatabase(encrypted, key)
            return
        }

        check(!hasSidecars(encrypted)) {
            "Encrypted database file is missing."
        }

        if (!legacy.exists()) {
            check(
                !hasSidecars(legacy) &&
                        !temporary.exists() &&
                        !hasSidecars(temporary)
            ) {
                "Incomplete database migration detected."
            }

            return
        }

        check(isPlaintextDatabase(legacy)) {
            "Unexpected legacy database format."
        }

        deleteDatabaseFiles(temporary)

        migrate(
            source = legacy,
            destination = temporary,
            key = key
        )

        verifyEncryptedDatabase(temporary, key)

        check(!hasSidecars(temporary)) {
            "Temporary encrypted database has pending sidecar files."
        }

        FileOutputStream(temporary, true).use {
            it.fd.sync()
        }

        Os.rename(
            temporary.absolutePath,
            encrypted.absolutePath
        )

        syncDirectory(context.noBackupFilesDir)

        verifyEncryptedDatabase(encrypted, key)
    }

    private fun migrate(
        source: File,
        destination: File,
        key: ByteArray
    ) {

        openCipher(
            file = destination,
            key = key,
            create = true
        ).use { database ->

            checkCipher(database)

            database.rawQuery(
                "PRAGMA main.journal_mode = DELETE",
                emptyArray<String>()
            ).use { cursor ->
                check(cursor.moveToFirst())
                check(
                    cursor.getString(0)
                        .equals("delete", ignoreCase = true)
                )
            }

            database.execSQL(
                "PRAGMA main.synchronous = FULL"
            )

            database.execSQL(
                "ATTACH DATABASE ? AS legacy KEY ''",
                arrayOf<Any>(source.absolutePath)
            )

            val version = queryLong(
                database,
                "PRAGMA legacy.user_version"
            )

            check(version in 1L..4L) {
                "Unsupported legacy Room database version."
            }

            check(
                queryString(
                    database,
                    "PRAGMA legacy.integrity_check"
                ) == "ok"
            ) {
                "Legacy database integrity check failed."
            }

            database.rawQuery(
                "SELECT sqlcipher_export('main', 'legacy')",
                emptyArray<String>()
            ).use { cursor ->
                check(cursor.moveToFirst()) {
                    "SQLCipher export failed."
                }
            }

            database.execSQL(
                "PRAGMA main.user_version = $version"
            )

            verifyCopiedData(database)

            check(
                queryString(
                    database,
                    "PRAGMA main.integrity_check"
                ) == "ok"
            ) {
                "Encrypted database integrity check failed."
            }

            database.execSQL(
                "DETACH DATABASE legacy"
            )
        }
    }

    private fun verifyCopiedData(
        database: SQLiteDatabase
    ) {
        val sourceTables = tableNames(
            database,
            "legacy"
        )

        val destinationTables = tableNames(
            database,
            "main"
        )

        check(sourceTables == destinationTables) {
            "Migrated database tables do not match."
        }

        for (table in sourceTables) {

            val identifier =
                "\"" + table.replace("\"", "\"\"") + "\""

            val sourceCount = queryLong(
                database,
                "SELECT COUNT(*) FROM legacy.$identifier"
            )

            val destinationCount = queryLong(
                database,
                "SELECT COUNT(*) FROM main.$identifier"
            )

            check(sourceCount == destinationCount) {
                "Migrated database row count mismatch."
            }

            database.rawQuery(
                """
                SELECT * FROM legacy.$identifier
                EXCEPT
                SELECT * FROM main.$identifier
                LIMIT 1
                """.trimIndent(),
                emptyArray<String>()
            ).use { cursor ->
                check(!cursor.moveToFirst()) {
                    "Migrated database content mismatch."
                }
            }

            database.rawQuery(
                """
                SELECT * FROM main.$identifier
                EXCEPT
                SELECT * FROM legacy.$identifier
                LIMIT 1
                """.trimIndent(),
                emptyArray<String>()
            ).use { cursor ->
                check(!cursor.moveToFirst()) {
                    "Unexpected migrated database content."
                }
            }
        }
    }

    private fun tableNames(
        database: SQLiteDatabase,
        schema: String
    ): Set<String> {

        require(schema == "main" || schema == "legacy")

        val tables = mutableSetOf<String>()

        database.rawQuery(
            """
            SELECT name
            FROM $schema.sqlite_master
            WHERE type = 'table'
              AND name NOT LIKE 'sqlite_%'
            """.trimIndent(),
            emptyArray<String>()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                tables.add(cursor.getString(0))
            }
        }

        return tables
    }

    private fun verifyEncryptedDatabase(
        file: File,
        key: ByteArray
    ) {

        check(file.isFile && file.length() > 16) {
            "Encrypted database file is invalid."
        }

        check(!isPlaintextDatabase(file)) {
            "Database is not encrypted."
        }

        openCipher(
            file = file,
            key = key,
            create = false
        ).use { database ->

            checkCipher(database)

            queryLong(
                database,
                "SELECT COUNT(*) FROM sqlite_master"
            )

            check(
                queryLong(
                    database,
                    "PRAGMA user_version"
                ) > 0
            ) {
                "Encrypted database schema is invalid."
            }
        }
    }

    private fun openCipher(
        file: File,
        key: ByteArray,
        create: Boolean
    ): SQLiteDatabase {

        var flags =
            SQLiteDatabase.OPEN_READWRITE or
                    SQLiteDatabase.NO_LOCALIZED_COLLATORS

        if (create) {
            flags = flags or
                    SQLiteDatabase.CREATE_IF_NECESSARY
        }

        return SQLiteDatabase.openDatabase(
            file.absolutePath,
            key,
            null,
            flags,
            errorHandler,
            null
        )
    }

    private fun checkCipher(database: SQLiteDatabase) {
        check(
            queryString(
                database,
                "PRAGMA cipher_version"
            ).isNotBlank()
        ) {
            "SQLCipher is unavailable."
        }
    }

    private fun queryLong(
        database: SQLiteDatabase,
        sql: String
    ): Long =
        database.rawQuery(
            sql,
            emptyArray<String>()
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun queryString(
        database: SQLiteDatabase,
        sql: String
    ): String =
        database.rawQuery(
            sql,
            emptyArray<String>()
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getString(0)
        }

    private fun isPlaintextDatabase(
        file: File
    ): Boolean {

        if (!file.isFile || file.length() < 16) {
            return false
        }

        return file.inputStream().use { input ->
            val header = ByteArray(16)

            var offset = 0

            while (offset < header.size) {
                val read = input.read(
                    header,
                    offset,
                    header.size - offset
                )

                if (read < 0) {
                    return@use false
                }

                offset += read
            }

            header.contentEquals(SQLITE_HEADER)
        }
    }

    private fun databaseFiles(file: File): List<File> =
        listOf(
            file,
            File("${file.path}-wal"),
            File("${file.path}-shm"),
            File("${file.path}-journal")
        )

    private fun hasSidecars(file: File): Boolean =
        databaseFiles(file)
            .drop(1)
            .any { it.exists() }

    private fun deleteDatabaseFiles(file: File) {
        databaseFiles(file).forEach {
            if (it.exists()) {
                check(it.delete()) {
                    "Database file cleanup failed."
                }
            }
        }
    }

    fun removeLegacyDatabase(context: Context) {
        deleteDatabaseFiles(legacyFile(context))
    }

    private fun syncDirectory(directory: File) {
        check(directory.isDirectory)

        val descriptor = Os.open(
            directory.absolutePath,
            OsConstants.O_RDONLY,
            0
        )

        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }}