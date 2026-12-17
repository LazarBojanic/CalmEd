package com.calmed.calmedtics.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.NativeSQLiteDriver
import androidx.sqlite.execSQL

internal class IosSqlCipherDriver(
    databaseKey: ByteArray
) : SQLiteDriver {

    private val driver = NativeSQLiteDriver()

    private val key = databaseKey.copyOf()

    init {
        require(key.size == 32) {
            "Invalid SQLCipher database key length."
        }
    }

    override fun open(
        fileName: String
    ): SQLiteConnection {

        val connection = driver.open(fileName)

        try {
            verifyCipherAvailable(connection)

            val hexKey = key.joinToString("") { byte ->
                (byte.toInt() and 0xFF)
                    .toString(16)
                    .padStart(2, '0')
            }

            try {
                connection.execSQL(
                    "PRAGMA key = \"x'$hexKey'\""
                )
            } catch (_: Exception) {
                error("Unable to apply database encryption key.")
            }

            connection.execSQL(
                "PRAGMA temp_store = MEMORY"
            )

            connection.prepare(
                "SELECT COUNT(*) FROM sqlite_master"
            ).use { statement ->
                check(statement.step()) {
                    "Encrypted database could not be opened."
                }
            }

            return connection

        } catch (e: Throwable) {
            connection.close()
            throw e
        }
    }

    companion object {

        fun requireSqlCipherAvailable() {

            val connection =
                NativeSQLiteDriver().open(":memory:")

            try {
                verifyCipherAvailable(connection)
            } finally {
                connection.close()
            }
        }

        private fun verifyCipherAvailable(
            connection: SQLiteConnection
        ) {

            connection.prepare(
                "PRAGMA cipher_version"
            ).use { statement ->

                check(statement.step()) {
                    "SQLCipher is not linked to the iOS application."
                }

                check(statement.getText(0).isNotBlank()) {
                    "SQLCipher version could not be verified."
                }
            }
        }
    }
}