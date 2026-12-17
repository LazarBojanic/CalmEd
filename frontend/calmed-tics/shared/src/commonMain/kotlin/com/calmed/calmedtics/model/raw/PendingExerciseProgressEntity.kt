package com.calmed.calmedtics.model.raw

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pending_exercise_progress",
    indices = [
        Index(
            value = ["userId", "week", "day", "session"],
            unique = true
        )
    ]
)
data class PendingExerciseProgressEntity(

    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "userId")
    val userId: String,

    @ColumnInfo(name = "week")
    val week: Int,

    @ColumnInfo(name = "day")
    val day: Int,

    @ColumnInfo(name = "session")
    val session: String,

    @ColumnInfo(name = "completed")
    val completed: Boolean,

    @ColumnInfo(name = "timestamp")
    val timestamp: Long
)