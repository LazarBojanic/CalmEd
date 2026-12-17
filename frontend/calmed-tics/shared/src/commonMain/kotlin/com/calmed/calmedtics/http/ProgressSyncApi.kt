package com.calmed.calmedtics.http

import com.calmed.calmedtics.model.dto.request.UserExerciseProgressUpdateDto

fun interface ProgressSyncApi {

    suspend fun syncExerciseProgress(
        dto: UserExerciseProgressUpdateDto,
        expectedUserId: String
    ): Boolean
}