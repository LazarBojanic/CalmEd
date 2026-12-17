package com.calmed.calmedtics.repository

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.calmed.calmedtics.model.raw.ExerciseCompletionEntity
import com.calmed.calmedtics.model.raw.PendingExerciseProgressEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface IExerciseCompletionDao {

    @Query(
        "DELETE FROM exercise_completion " +
                "WHERE userId = :userId"
    )
    suspend fun clearCompletionsForUser(
        userId: String
    )

    @Transaction
    suspend fun clearDeletedAccountProgress(
        userId: String
    ) {

        clearCompletionsForUser(userId)

        deletePendingForUser(userId)
    }

    @Query(
        "SELECT * FROM exercise_completion " +
                "WHERE userId = :userId AND week = :week"
    )
    fun getCompletionForWeek(
        userId: String,
        week: Int
    ): Flow<List<ExerciseCompletionEntity>>

    @Query(
        "SELECT * FROM exercise_completion " +
                "WHERE week = :week AND userId = :userId " +
                "AND day = :day AND session = :session LIMIT 1"
    )
    suspend fun findExisting(
        week: Int,
        userId: String,
        day: Int,
        session: String
    ): ExerciseCompletionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(
        completion: ExerciseCompletionEntity
    )

    @Query(
        "DELETE FROM exercise_completion " +
                "WHERE week = :week AND userId = :userId " +
                "AND day = :day AND session = :session"
    )
    suspend fun delete(
        week: Int,
        userId: String,
        day: Int,
        session: String
    )

    @Query("SELECT * FROM exercise_completion")
    fun getAllCompletions(): Flow<List<ExerciseCompletionEntity>>

    @Query(
        "SELECT * FROM exercise_completion " +
                "WHERE userId = :userId"
    )
    suspend fun getAllForUser(
        userId: String
    ): List<ExerciseCompletionEntity>

    @Query("DELETE FROM exercise_completion")
    suspend fun clearAll()

    // Pending progress synchronization

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueuePending(
        change: PendingExerciseProgressEntity
    ): Long

    @Query(
        "SELECT * FROM pending_exercise_progress " +
                "WHERE userId = :userId ORDER BY id ASC"
    )
    suspend fun getPendingForUser(
        userId: String
    ): List<PendingExerciseProgressEntity>

    @Query(
        "SELECT * FROM pending_exercise_progress " +
                "WHERE userId = :userId AND week = :week " +
                "AND day = :day AND session = :session LIMIT 1"
    )
    suspend fun findPending(
        userId: String,
        week: Int,
        day: Int,
        session: String
    ): PendingExerciseProgressEntity?

    @Query(
        "SELECT COUNT(*) FROM pending_exercise_progress " +
                "WHERE userId = :userId"
    )
    suspend fun getPendingCount(
        userId: String
    ): Int

    @Query(
        "SELECT COUNT(*) FROM pending_exercise_progress " +
                "WHERE userId = :userId"
    )
    fun observePendingCount(
        userId: String
    ): Flow<Int>

    @Query(
        "DELETE FROM pending_exercise_progress " +
                "WHERE id = :id AND userId = :userId"
    )
    suspend fun acknowledgePending(
        id: Long,
        userId: String
    ): Int

    @Query(
        "DELETE FROM pending_exercise_progress " +
                "WHERE userId = :userId"
    )
    suspend fun deletePendingForUser(
        userId: String
    )

    @Transaction
    suspend fun recordLocalChange(
        change: PendingExerciseProgressEntity
    ): Long {

        require(change.id == 0L)

        delete(
            week = change.week,
            userId = change.userId,
            day = change.day,
            session = change.session
        )

        if (change.completed) {

            upsert(
                ExerciseCompletionEntity(
                    week = change.week,
                    day = change.day,
                    userId = change.userId,
                    session = change.session,
                    completed = true,
                    timestamp = change.timestamp
                )
            )
        }

        return enqueuePending(change)
    }

    @Transaction
    suspend fun restorePendingToLocal(
        userId: String
    ) {

        getPendingForUser(userId).forEach { change ->

            delete(
                week = change.week,
                userId = change.userId,
                day = change.day,
                session = change.session
            )

            if (change.completed) {

                upsert(
                    ExerciseCompletionEntity(
                        week = change.week,
                        day = change.day,
                        userId = change.userId,
                        session = change.session,
                        completed = true,
                        timestamp = change.timestamp
                    )
                )
            }
        }
    }
    @Transaction
    suspend fun reconcileRemoteSnapshot(
        userId: String,
        remoteCompletions: List<ExerciseCompletionEntity>
    ) {
        require(remoteCompletions.all {
            it.userId == userId && it.completed
        })

        val desired = remoteCompletions.associateBy {
            Triple(it.week, it.day, it.session)
        }.toMutableMap()

        // Local unsynchronized changes take priority.
        getPendingForUser(userId).forEach { change ->

            val key = Triple(
                change.week,
                change.day,
                change.session
            )

            if (change.completed) {
                desired[key] = ExerciseCompletionEntity(
                    week = change.week,
                    day = change.day,
                    userId = userId,
                    session = change.session,
                    completed = true,
                    timestamp = change.timestamp
                )
            } else {
                desired.remove(key)
            }
        }

        val localByKey = getAllForUser(userId).groupBy {
            Triple(it.week, it.day, it.session)
        }

        localByKey.forEach { (key, existing) ->

            val expected = desired.remove(key)

            if (
                expected != null &&
                existing.size == 1 &&
                existing.single().completed
            ) {
                return@forEach
            }

            delete(
                week = key.first,
                userId = userId,
                day = key.second,
                session = key.third
            )

            if (expected != null) {
                upsert(expected)
            }
        }

        // Insert completions received from other devices.
        desired.values.forEach { completion ->
            upsert(completion)
        }
    }
    @Transaction
    suspend fun mergeRemoteCompletion(
        completion: ExerciseCompletionEntity
    ) {

        val pending = findPending(
            userId = completion.userId,
            week = completion.week,
            day = completion.day,
            session = completion.session
        )

        if (pending != null) {
            return
        }

        val existing = findExisting(
            week = completion.week,
            userId = completion.userId,
            day = completion.day,
            session = completion.session
        )

        if (existing == null) {
            upsert(completion)
        }
    }
}