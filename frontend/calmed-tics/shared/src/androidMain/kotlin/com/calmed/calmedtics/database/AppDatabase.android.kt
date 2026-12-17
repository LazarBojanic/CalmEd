package com.calmed.calmedtics.database

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

fun getDatabaseBuilder(
	context: Context
): RoomDatabase.Builder<AppDatabase> {

	val appContext = context.applicationContext

	val encryptedFile =
		AndroidDatabaseEncryption.encryptedFile(appContext)

	val key = AndroidDatabaseKeyStore(appContext)
		.getOrCreate(
			allowCreate = !encryptedFile.exists() &&
					!File("${encryptedFile.path}-wal").exists() &&
					!File("${encryptedFile.path}-shm").exists() &&
					!File("${encryptedFile.path}-journal").exists()
		)

	AndroidDatabaseEncryption.prepare(
		appContext,
		key
	)

	val factory = protectedOpenHelperFactory(key)

	return Room.databaseBuilder<AppDatabase>(
		context = appContext,
		name = encryptedFile.absolutePath
	)
		.openHelperFactory(factory)
		.addMigrations(
			androidSchemaMigration(1, 4),
			androidSchemaMigration(2, 4),
			androidSchemaMigration(3, 4),
			androidSchemaMigration(4, 5)
		)
		.addCallback(
			object : RoomDatabase.Callback() {

				override fun onOpen(
					db: SupportSQLiteDatabase
				) {
					super.onOpen(db)

					db.query("PRAGMA cipher_version")
						.use { cursor ->
							check(
								cursor.moveToFirst() &&
										!cursor.getString(0).isNullOrBlank()
							) {
								"Room is not using SQLCipher."
							}
						}

					AndroidDatabaseEncryption
						.removeLegacyDatabase(appContext)
				}
			}
		)
}

private fun androidSchemaMigration(
	fromVersion: Int,
	toVersion: Int
): Migration = object : Migration(
	fromVersion,
	toVersion
) {

	override fun migrate(
		db: SupportSQLiteDatabase
	) {

		schemaUpgradeStatements(fromVersion)
			.forEach { statement ->
				db.execSQL(statement)
			}
	}
}

private fun protectedOpenHelperFactory(
	key: ByteArray
): SupportSQLiteOpenHelper.Factory {

	val delegate = SupportOpenHelperFactory(key)

	return object : SupportSQLiteOpenHelper.Factory {

		override fun create(
			configuration: SupportSQLiteOpenHelper.Configuration
		): SupportSQLiteOpenHelper {

			val original = configuration.callback

			val callback =
				object : SupportSQLiteOpenHelper.Callback(
					original.version
				) {

					override fun onConfigure(
						db: SupportSQLiteDatabase
					) {
						original.onConfigure(db)
					}

					override fun onCreate(
						db: SupportSQLiteDatabase
					) {
						original.onCreate(db)
					}

					override fun onUpgrade(
						db: SupportSQLiteDatabase,
						oldVersion: Int,
						newVersion: Int
					) {
						original.onUpgrade(
							db,
							oldVersion,
							newVersion
						)
					}

					override fun onDowngrade(
						db: SupportSQLiteDatabase,
						oldVersion: Int,
						newVersion: Int
					) {
						original.onDowngrade(
							db,
							oldVersion,
							newVersion
						)
					}

					override fun onOpen(
						db: SupportSQLiteDatabase
					) {
						original.onOpen(db)
					}

					override fun onCorruption(
						db: SupportSQLiteDatabase
					) {
						error(
							"Database corruption detected. " +
									"Automatic deletion is disabled."
						)
					}
				}

			val protectedConfiguration =
				SupportSQLiteOpenHelper.Configuration
					.builder(configuration.context)
					.name(configuration.name)
					.callback(callback)
					.build()

			return delegate.create(protectedConfiguration)
		}
	}
}