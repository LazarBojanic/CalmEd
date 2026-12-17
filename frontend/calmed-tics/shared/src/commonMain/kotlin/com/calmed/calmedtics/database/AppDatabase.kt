package com.calmed.calmedtics.database

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import com.calmed.calmedtics.model.RoomConverters
import com.calmed.calmedtics.model.raw.UserEntity
import com.calmed.calmedtics.model.raw.UserInfoTicsEntity
import com.calmed.calmedtics.model.raw.ExerciseCompletionEntity
import com.calmed.calmedtics.model.raw.ProgramExerciseEntity
import com.calmed.calmedtics.model.raw.ExerciseGroupEntity
import com.calmed.calmedtics.model.raw.PendingExerciseProgressEntity
import com.calmed.calmedtics.repository.IUserDao
import com.calmed.calmedtics.repository.IUserInfoTicsDao
import com.calmed.calmedtics.repository.IExerciseCompletionDao
import com.calmed.calmedtics.repository.IProgramExerciseDao
import com.calmed.calmedtics.repository.IExerciseGroupDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

@Database(
	version = 5,
	exportSchema = true,
	entities = [
		UserEntity::class,
		UserInfoTicsEntity::class,
		ExerciseCompletionEntity::class,
		ProgramExerciseEntity::class,
		ExerciseGroupEntity::class,
		PendingExerciseProgressEntity::class
	]
)
@TypeConverters(RoomConverters::class)
@ConstructedBy(AppDatabaseConstructor::class)
abstract class AppDatabase : RoomDatabase() {

	abstract fun getUserDao(): IUserDao

	abstract fun getUserInfoTicsDao(): IUserInfoTicsDao

	abstract fun getExerciseCompletionDao(): IExerciseCompletionDao

	abstract fun getProgramExerciseDao(): IProgramExerciseDao

	abstract fun getExerciseGroupDao(): IExerciseGroupDao
}

@Suppress("KotlinNoActualForExpect")
expect object AppDatabaseConstructor :
	RoomDatabaseConstructor<AppDatabase> {

	override fun initialize(): AppDatabase
}

fun getAppDatabase(
	builder: RoomDatabase.Builder<AppDatabase>
): AppDatabase {

	return builder
		.setQueryCoroutineContext(Dispatchers.IO)
		.build()
}