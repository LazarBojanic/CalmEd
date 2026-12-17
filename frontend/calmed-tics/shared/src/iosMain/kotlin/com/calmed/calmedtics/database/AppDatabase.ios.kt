package com.calmed.calmedtics.database

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection


fun getDatabaseBuilder(): RoomDatabase.Builder<AppDatabase> {

	val paths = IosDatabaseEncryption.paths()

	val databaseKey = IosDatabaseKeyStore().getOrCreate(
		allowCreate = IosDatabaseEncryption.canCreateKey(paths)
	)

	val driver = try {
		IosSqlCipherDriver(databaseKey)
	} finally {
		databaseKey.fill(0)
	}

	return encryptedDatabaseBuilder(
		paths = paths,
		driver = driver
	)
}

internal fun encryptedDatabaseBuilder(
	paths: IosDatabasePaths,
	driver: IosSqlCipherDriver
): RoomDatabase.Builder<AppDatabase> {

	IosDatabaseEncryption.prepare(
		paths = paths,
		driver = driver
	)

	return Room.databaseBuilder<AppDatabase>(
		name = paths.encrypted
	)
		.setDriver(driver)
		.addMigrations(*roomSchemaMigrations())
		.addCallback(
			object : RoomDatabase.Callback() {

				override fun onOpen(
					connection: SQLiteConnection
				) {
					IosDatabaseEncryption.removeLegacyDatabase(
						paths = paths,
						connection = connection
					)
				}
			}
		)
}