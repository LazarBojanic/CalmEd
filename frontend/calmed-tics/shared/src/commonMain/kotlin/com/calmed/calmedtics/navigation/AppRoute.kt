package com.calmed.calmedtics.navigation

import androidx.navigation3.runtime.NavKey
import com.calmed.calmedtics.model.dto.response.ProgramExerciseDto
import kotlinx.serialization.Serializable

@Serializable
enum class OfflineReason {
	NoInternet,
	ServiceUnavailable,
	SlowConnection,
	UserSelected,
}

@Serializable
sealed interface AppRoute : NavKey {
	@Serializable
	data object Splash : AppRoute

	@Serializable
	data object Login : AppRoute

	@Serializable
	data object Register : AppRoute

	@Serializable
	data object ForgotPassword : AppRoute

	@Serializable
	data object WelcomeVideo : AppRoute

	@Serializable
	data object CourseOverview : AppRoute

	@Serializable
	data class Video(
		val exercises: List<ProgramExerciseDto>,
		val startIndex: Int,
		val currentWeek: Int,
	) : AppRoute

	@Serializable
	data object Main : AppRoute

	@Serializable
	data object Onboarding : AppRoute

	@Serializable
	data object AgeConfirm : AppRoute

	@Serializable
	data object Payment : AppRoute

	@Serializable
	data class Offline(val reason: OfflineReason = OfflineReason.NoInternet) : AppRoute

	@Serializable
	data object HelpSupport : AppRoute
}
