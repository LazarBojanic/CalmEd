package com.calmed.calmedtics.auth

import android.content.Context

object AppleAuthStateStore {

	private const val PREFS_NAME = "apple_auth"
	private const val KEY_EXPECTED_STATE = "expected_state"
	private const val KEY_CREATED_AT = "state_created_at"
	private const val STATE_TTL_MS = 10 * 60 * 1000L

	@Synchronized
	fun save(context: Context, state: String) {
		require(state.isNotBlank())

		val saved = context.getSharedPreferences(
			PREFS_NAME,
			Context.MODE_PRIVATE
		)
			.edit()
			.putString(KEY_EXPECTED_STATE, state)
			.putLong(KEY_CREATED_AT, System.currentTimeMillis())
			.commit()

		check(saved) { "Failed to save Apple Sign-In state" }
	}

	@Synchronized
	fun validateAndConsume(
		context: Context,
		returnedState: String?
	): Boolean {

		val prefs = context.getSharedPreferences(
			PREFS_NAME,
			Context.MODE_PRIVATE
		)

		val expectedState = prefs.getString(
			KEY_EXPECTED_STATE,
			null
		)

		val createdAt = prefs.getLong(
			KEY_CREATED_AT,
			0L
		)

		if (expectedState.isNullOrBlank()) {
			return false
		}

		val age = System.currentTimeMillis() - createdAt

		// Reject and remove expired state
		if (createdAt <= 0L || age < 0L || age >= STATE_TTL_MS) {
			prefs.edit()
				.remove(KEY_EXPECTED_STATE)
				.remove(KEY_CREATED_AT)
				.commit()

			return false
		}

		// Reject invalid state without consuming valid state
		if (returnedState.isNullOrBlank() ||
			returnedState != expectedState
		) {
			return false
		}

		// Consume valid state exactly once
		return prefs.edit()
			.remove(KEY_EXPECTED_STATE)
			.remove(KEY_CREATED_AT)
			.commit()
	}
}