@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.calmed.calmedtics.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import kotlinx.cinterop.*
import platform.Foundation.*
import platform.posix.*

internal data class IosDatabasePaths(
    val directory: String,
    val legacy: String,
    val encrypted: String,
    val temporary: String
)

internal object IosDatabaseEncryption {

    private val fileManager = NSFileManager.defaultManager
    private val lock = NSLock()

    private val sqliteHeader =
        "SQLite format 3\u0000".encodeToByteArray()

    fun paths(): IosDatabasePaths {

        val documents =
            directoryPath(NSDocumentDirectory)

        val applicationSupport =
            directoryPath(NSApplicationSupportDirectory)

        val directory =
            "$applicationSupport/CalmedDatabase"

        check(
            fileManager.createDirectoryAtPath(
                directory,
                withIntermediateDirectories = true,
                attributes = null,
                error = null
            )
        ) {
            "Unable to create encrypted database directory."
        }

        val paths = IosDatabasePaths(
            directory = directory,
            legacy = "$documents/calmed.db",
            encrypted = "$directory/calmed-encrypted.db",
            temporary = "$directory/calmed-encrypted.db.migrating"
        )

        protectDatabaseFiles(paths)

        IosSqlCipherDriver.requireSqlCipherAvailable()

        return paths
    }

    fun canCreateKey(paths: IosDatabasePaths): Boolean {

        if (databaseFiles(paths.encrypted).any { exists(it) }) {
            return false
        }

        if (exists(paths.legacy)) {
            check(hasPlaintextHeader(paths.legacy)) {
                "Unexpected legacy database format."
            }

            return true
        }

        check(
            databaseFiles(paths.temporary).none { exists(it) } &&
                    databaseFiles(paths.legacy).none { exists(it) }
        ) {
            "Incomplete database files require recovery."
        }

        return true
    }

    fun prepare(
        paths: IosDatabasePaths,
        driver: IosSqlCipherDriver
    ) {
        lock.lock()

        try {
            IosSqlCipherDriver.requireSqlCipherAvailable()

            protectDatabaseFiles(paths)

            if (exists(paths.encrypted)) {

                verifyEncryptedDatabase(
                    paths.encrypted,
                    driver
                )

                return
            }

            check(
                databaseFiles(paths.encrypted).none { exists(it) }
            ) {
                "Encrypted database files are incomplete."
            }

            if (!exists(paths.legacy)) {

                check(
                    databaseFiles(paths.temporary).none { exists(it) } &&
                            databaseFiles(paths.legacy).none { exists(it) }
                ) {
                    "Database recovery is required."
                }

                return
            }

            check(hasPlaintextHeader(paths.legacy)) {
                "Unexpected legacy database format."
            }

            databaseFiles(paths.legacy)
                .filter { exists(it) }
                .forEach { protectStoragePath(it) }

            deleteDatabaseFiles(paths.temporary)

            migrate(
                source = paths.legacy,
                target = paths.temporary,
                driver = driver
            )

            verifyEncryptedDatabase(
                paths.temporary,
                driver
            )

            check(
                databaseFiles(paths.temporary)
                    .drop(1)
                    .none { exists(it) }
            ) {
                "Temporary database has uncommitted sidecar files."
            }

            protectStoragePath(paths.temporary)

            syncPath(paths.temporary)

            check(!exists(paths.encrypted)) {
                "Encrypted database already exists."
            }

            check(
                rename(
                    paths.temporary,
                    paths.encrypted
                ) == 0
            ) {
                "Unable to activate encrypted database."
            }

            syncPath(paths.directory)

            protectStoragePath(paths.encrypted)

            verifyEncryptedDatabase(
                paths.encrypted,
                driver
            )

        } finally {
            lock.unlock()
        }
    }

    private fun migrate(
        source: String,
        target: String,
        driver: IosSqlCipherDriver
    ) {
        driver.open(target).use { connection ->

            check(
                queryString(
                    connection,
                    "PRAGMA main.journal_mode = DELETE"
                ).equals("delete", ignoreCase = true)
            ) {
                "Unable to configure migration journal."
            }

            connection.execSQL(
                "PRAGMA main.synchronous = FULL"
            )

            connection.prepare(
                "ATTACH DATABASE ? AS legacy KEY ''"
            ).use { statement ->

                statement.bindText(1, source)
                statement.step()
            }

            val version = queryLong(
                connection,
                "PRAGMA legacy.user_version"
            )

            check(version in 1L..4L) {
                "Unsupported legacy Room database version."
            }

            check(
                queryString(
                    connection,
                    "PRAGMA legacy.integrity_check"
                ) == "ok"
            ) {
                "Legacy database integrity check failed."
            }

            connection.prepare(
                "SELECT sqlcipher_export('main', 'legacy')"
            ).use { statement ->

                while (statement.step()) {
                    // Complete SQLCipher export.
                }
            }

            connection.execSQL(
                "PRAGMA main.user_version = $version"
            )

            verifyCopiedData(connection)

            check(
                queryString(
                    connection,
                    "PRAGMA main.integrity_check"
                ) == "ok"
            ) {
                "Encrypted database integrity check failed."
            }

            connection.execSQL(
                "DETACH DATABASE legacy"
            )
        }
    }

    private fun verifyCopiedData(
        connection: SQLiteConnection
    ) {
        val sourceTables =
            tableNames(connection, "legacy")

        val targetTables =
            tableNames(connection, "main")

        check(sourceTables == targetTables) {
            "Database table verification failed."
        }

        check(
            sourceTables.containsAll(
                setOf(
                    "user",
                    "user_info_tics",
                    "exercise_completion"
                )
            )
        ) {
            "Required Room tables are missing."
        }

        for (table in sourceTables) {

            val identifier =
                "\"" + table.replace("\"", "\"\"") + "\""

            val sourceCount = queryLong(
                connection,
                "SELECT COUNT(*) FROM legacy.$identifier"
            )

            val targetCount = queryLong(
                connection,
                "SELECT COUNT(*) FROM main.$identifier"
            )

            check(sourceCount == targetCount) {
                "Database row count verification failed."
            }

            val missing = queryLong(
                connection,
                """
                SELECT COUNT(*) FROM (
                    SELECT * FROM legacy.$identifier
                    EXCEPT
                    SELECT * FROM main.$identifier
                )
                """.trimIndent()
            )

            val unexpected = queryLong(
                connection,
                """
                SELECT COUNT(*) FROM (
                    SELECT * FROM main.$identifier
                    EXCEPT
                    SELECT * FROM legacy.$identifier
                )
                """.trimIndent()
            )

            check(missing == 0L && unexpected == 0L) {
                "Database content verification failed."
            }
        }
    }

    private fun tableNames(
        connection: SQLiteConnection,
        schema: String
    ): Set<String> {

        require(schema == "main" || schema == "legacy")

        val tables = mutableSetOf<String>()

        connection.prepare(
            """
            SELECT name
            FROM $schema.sqlite_master
            WHERE type = 'table'
              AND name NOT LIKE 'sqlite_%'
            """.trimIndent()
        ).use { statement ->

            while (statement.step()) {
                tables.add(statement.getText(0))
            }
        }

        return tables
    }

    private fun verifyEncryptedDatabase(
        path: String,
        driver: IosSqlCipherDriver
    ) {
        check(exists(path)) {
            "Encrypted database file is missing."
        }

        check(!hasPlaintextHeader(path)) {
            "Plaintext SQLite database detected."
        }

        driver.open(path).use { connection ->

            check(
                queryString(
                    connection,
                    "PRAGMA cipher_version"
                ).isNotBlank()
            ) {
                "SQLCipher verification failed."
            }

            check(
                queryLong(
                    connection,
                    "PRAGMA user_version"
                ) in 1L..5L
            ) {
                "Invalid encrypted Room schema version."
            }

            check(
                queryString(
                    connection,
                    "PRAGMA integrity_check"
                ) == "ok"
            ) {
                "Encrypted database integrity check failed."
            }
        }
    }

    fun removeLegacyDatabase(
        paths: IosDatabasePaths,
        connection: SQLiteConnection
    ) {
        lock.lock()

        try {
            protectDatabaseFiles(paths)
            if (databaseFiles(paths.legacy).none { exists(it) }) {
                return
            }

            check(exists(paths.encrypted))

            check(!hasPlaintextHeader(paths.encrypted))

            check(
                queryString(
                    connection,
                    "PRAGMA cipher_version"
                ).isNotBlank()
            )

            check(
                queryLong(
                    connection,
                    "PRAGMA user_version"
                ) == 5L
            ) {
                "Room schema migration is not complete."
            }

            check(
                queryString(
                    connection,
                    "PRAGMA integrity_check"
                ) == "ok"
            )

            syncPath(paths.directory)

            deleteDatabaseFiles(paths.legacy)

        } finally {
            lock.unlock()
        }
    }

    private fun queryLong(
        connection: SQLiteConnection,
        sql: String
    ): Long {

        connection.prepare(sql).use { statement ->

            check(statement.step()) {
                "Database verification query returned no result."
            }

            return statement.getLong(0)
        }
    }

    private fun queryString(
        connection: SQLiteConnection,
        sql: String
    ): String {

        connection.prepare(sql).use { statement ->

            check(statement.step()) {
                "Database verification query returned no result."
            }

            return statement.getText(0)
        }
    }

    private fun directoryPath(
        directory: NSSearchPathDirectory
    ): String {

        val url = fileManager.URLForDirectory(
            directory = directory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = true,
            error = null
        )

        return requireNotNull(url?.path) {
            "Unable to resolve database directory."
        }
    }

    private fun protectStoragePath(path: String) {

        check(
            fileManager.setAttributes(
                mapOf<Any?, Any?>(
                    NSFileProtectionKey to
                            NSFileProtectionCompleteUntilFirstUserAuthentication
                ),
                ofItemAtPath = path,
                error = null
            )
        ) {
            "Unable to apply database file protection."
        }

        val url = NSURL.fileURLWithPath(path)

        check(
            url.setResourceValue(
                true,
                forKey = NSURLIsExcludedFromBackupKey,
                error = null
            )
        ) {
            "Unable to exclude database from backup."
        }
    }
    internal fun protectDatabaseFiles(
        paths: IosDatabasePaths
    ) {

        protectStoragePath(paths.directory)

        listOf(
            paths.legacy,
            paths.encrypted,
            paths.temporary
        )
            .flatMap { databaseFiles(it) }
            .distinct()
            .filter { exists(it) }
            .forEach { protectStoragePath(it) }
    }

    private fun exists(path: String): Boolean =
        fileManager.fileExistsAtPath(path)

    private fun databaseFiles(path: String): List<String> =
        listOf(
            path,
            "$path-wal",
            "$path-shm",
            "$path-journal"
        )

    private fun deleteDatabaseFiles(path: String) {

        databaseFiles(path).forEach { file ->

            if (exists(file)) {

                check(
                    fileManager.removeItemAtPath(
                        file,
                        error = null
                    )
                ) {
                    "Database file cleanup failed."
                }
            }
        }
    }

    private fun hasPlaintextHeader(path: String): Boolean {

        val header = ByteArray(16)

        val stream = fopen(path, "rb")
            ?: error("Unable to read database header.")

        try {
            val bytesRead = header.usePinned { pinned ->

                fread(
                    pinned.addressOf(0),
                    1uL,
                    header.size.toULong(),
                    stream
                )
            }

            check(bytesRead.toInt() == header.size) {
                "Incomplete database header."
            }

        } finally {
            fclose(stream)
        }

        return header.contentEquals(sqliteHeader)
    }

    private fun syncPath(path: String) {

        val descriptor = open(path, O_RDONLY)

        check(descriptor >= 0) {
            "Unable to synchronize database storage."
        }

        try {
            check(fsync(descriptor) == 0) {
                "Database storage synchronization failed."
            }
        } finally {
            close(descriptor)
        }
    }
}