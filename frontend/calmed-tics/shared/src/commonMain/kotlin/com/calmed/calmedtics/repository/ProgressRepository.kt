package com.calmed.calmedtics.repository

import com.calmed.calmedtics.http.ProgressSyncApi
import com.calmed.calmedtics.model.dto.request.UserExerciseProgressUpdateDto
import com.calmed.calmedtics.model.dto.response.UserExerciseProgressCompactDto
import com.calmed.calmedtics.model.raw.ExerciseCompletionEntity
import com.calmed.calmedtics.model.raw.ExerciseSession
import com.calmed.calmedtics.model.raw.PendingExerciseProgressEntity
import com.calmed.calmedtics.store.ITokenStore
import com.calmed.calmedtics.util.accessTokenSubject
import com.calmed.calmedtics.util.currentTimeMillis
import com.calmed.calmedtics.util.currentUserId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ProgressHomeSnapshot(
	val userId: String,
	val revision: Long
)

class ProgressRepository(
	private val api: ProgressSyncApi,
	private val exerciseCompletionDao: IExerciseCompletionDao,
	private val tokenStore: ITokenStore
) {

	private val stateMutex = Mutex()

	private val syncMutex = Mutex()

	private var revision = 0L

	val completions: Flow<List<ExerciseCompletionEntity>> =
		combine(
			exerciseCompletionDao.getAllCompletions(),
			tokenStore.token
		) { rows, token ->

			val userId = accessTokenSubject(token?.access)

			if (userId == null) {

				emptyList()

			} else {

				rows.filter {
					it.userId == userId
				}
			}
		}

	suspend fun setCompleted(
		week: Int,
		day: Int,
		userId: String,
		session: String,
		completed: Boolean
	) {

		require(week in 1..25) {
			"Invalid exercise week."
		}

		require(day in 1..7) {
			"Invalid exercise day."
		}

		val sessionKey = parseSession(session).name

		stateMutex.withLock {

			check(tokenStore.currentUserId() == userId) {
				"Authenticated user changed."
			}

			exerciseCompletionDao.recordLocalChange(
				PendingExerciseProgressEntity(
					userId = userId,
					week = week,
					day = day,
					session = sessionKey,
					completed = completed,
					timestamp = currentTimeMillis()
				)
			)

			revision++
		}
	}

	internal suspend fun captureHomeSnapshot():
			ProgressHomeSnapshot? = stateMutex.withLock {

		val userId = tokenStore.currentUserId()
			?: return@withLock null

		ProgressHomeSnapshot(
			userId = userId,
			revision = revision
		)
	}
	internal suspend fun isCurrentHomeUser(
		snapshot: ProgressHomeSnapshot
	): Boolean =
		tokenStore.currentUserId() == snapshot.userId
	internal suspend fun syncFromHome(
		snapshot: ProgressHomeSnapshot,
		completions: List<UserExerciseProgressCompactDto>
	) {

		stateMutex.withLock {

			if (
				tokenStore.currentUserId() != snapshot.userId ||
				revision != snapshot.revision
			) {
				return@withLock
			}

			completions.forEach { completion ->

				exerciseCompletionDao.mergeRemoteCompletion(
					ExerciseCompletionEntity(
						week = completion.week,
						day = completion.day,
						userId = snapshot.userId,
						session = completion.session.name,
						completed = true,
						timestamp = currentTimeMillis()
					)
				)
			}
		}
	}

	suspend fun restorePendingForUser(
		userId: String
	) {

		stateMutex.withLock {

			if (tokenStore.currentUserId() != userId) {
				return@withLock
			}

			exerciseCompletionDao.restorePendingToLocal(
				userId
			)

			revision++
		}
	}

	fun observePendingCount(
		userId: String
	): Flow<Int> =
		exerciseCompletionDao.observePendingCount(userId)

	suspend fun getPendingCount(
		userId: String
	): Int =
		exerciseCompletionDao.getPendingCount(userId)

	suspend fun flushPending(
		userId: String
	): Boolean = syncMutex.withLock {

		if (tokenStore.currentUserId() != userId) {
			return@withLock false
		}

		val pending =
			exerciseCompletionDao.getPendingForUser(userId)

		for (change in pending) {

			if (tokenStore.currentUserId() != userId) {
				return@withLock false
			}

			val latest = exerciseCompletionDao.findPending(
				userId = userId,
				week = change.week,
				day = change.day,
				session = change.session
			)

			// A newer change replaced this request.
			if (latest?.id != change.id) {
				continue
			}

			val success = try {

				api.syncExerciseProgress(
					dto = UserExerciseProgressUpdateDto(
						week = change.week,
						day = change.day,
						session = parseSession(change.session),
						completed = change.completed
					),
					expectedUserId = userId
				)

			} catch (e: CancellationException) {

				throw e

			} catch (_: Exception) {

				false
			}

			// Keep unsuccessful requests for another attempt.
			if (!success) {
				continue
			}

			stateMutex.withLock {

				val deleted =
					exerciseCompletionDao.acknowledgePending(
						id = change.id,
						userId = userId
					)

				if (deleted > 0) {
					revision++
				}
			}
		}

		tokenStore.currentUserId() == userId &&
				exerciseCompletionDao.getPendingCount(userId) == 0
	}
	suspend fun clearLocalProgressPreservingPending() {

		stateMutex.withLock {

			exerciseCompletionDao.clearAll()

			revision++
		}
	}

	suspend fun clearDeletedAccountProgress(
		userId: String
	) {

		stateMutex.withLock {

			exerciseCompletionDao.clearDeletedAccountProgress(
				userId
			)

			revision++
		}
	}
	private fun parseSession(
		session: String
	): ExerciseSession =
		ExerciseSession.valueOf(session.uppercase())
}