@file:OptIn(KoinExperimentalAPI::class)

package com.calmed.calmedtics.navigation

import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.loading
import calmedtics.shared.generated.resources.connection_waiting
import calmedtics.shared.generated.resources.connection_slow_title
import calmedtics.shared.generated.resources.use_offline_mode
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextAlign
import com.calmed.calmedtics.theme.appBackgroundGradient
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.calmed.calmedtics.util.ConnectivityMonitor
import com.calmed.calmedtics.util.NetworkType
import kotlinx.coroutines.delay
import calmedtics.shared.generated.resources.user_info_missing
import com.calmed.calmedtics.auth.getGoogleIdToken
import com.calmed.calmedtics.auth.GoogleSignInHandled
import com.calmed.calmedtics.auth.launchAppleSignIn
import com.calmed.calmedtics.logging.AppLog
import com.calmed.calmedtics.logging.LogTags
import com.calmed.calmedtics.model.dto.request.SupportMessageRequestDto
import com.calmed.calmedtics.service.specification.IAuthService
import com.calmed.calmedtics.settings.AppSettings
import com.calmed.calmedtics.store.ITokenStore
import com.calmed.calmedtics.ui.screen.AgeConfirmScreen
import com.calmed.calmedtics.ui.screen.CourseOverviewScreen
import com.calmed.calmedtics.ui.screen.ForgotPasswordScreen
import com.calmed.calmedtics.ui.screen.HelpSupportScreen
import com.calmed.calmedtics.ui.screen.LoginScreen
import com.calmed.calmedtics.ui.screen.MainScreen
import com.calmed.calmedtics.ui.screen.OfflineModeScreen
import com.calmed.calmedtics.ui.screen.OnboardingScreen
import com.calmed.calmedtics.ui.screen.PaymentScreen
import com.calmed.calmedtics.ui.screen.RegisterScreen
import com.calmed.calmedtics.ui.screen.SplashScreen
import com.calmed.calmedtics.ui.screen.VideoScreen
import com.calmed.calmedtics.ui.screen.WelcomeVideoScreen
import com.calmed.calmedtics.util.ServiceAvailability
import com.calmed.calmedtics.util.ServiceAvailabilityChecker
import com.calmed.calmedtics.viewmodel.AuthViewModel
import com.calmed.calmedtics.viewmodel.ExercisesViewModel
import com.calmed.calmedtics.viewmodel.HomeViewModel
import com.calmed.calmedtics.viewmodel.SessionRouting
import com.calmed.calmedtics.viewmodel.SessionViewModel
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.dsl.module
import org.koin.dsl.navigation3.navigation
import com.calmed.calmedtics.http.IAppApi
import com.calmed.calmedtics.auth.AppleAuthBridge
import kotlinx.coroutines.CancellationException

private val log = AppLog(LogTags.APP)

private fun SessionRouting.toRoute(): AppRoute = when {
	!confirmOverEighteen -> AppRoute.AgeConfirm
	shouldShowWelcomeVideo -> AppRoute.WelcomeVideo
	shouldShowCourseOverview -> AppRoute.CourseOverview
	!isPaid -> AppRoute.Payment
	!isOnboarded -> AppRoute.Onboarding
	else -> AppRoute.Main
}

private suspend fun SessionViewModel.nextRouteOrNull(): AppRoute? =
	resolveRouting()?.toRoute()

// Shared by startup, manual retry and automatic recovery. Only a confirmed
// rejection clears the token in AppHttpClient. A temporary failure stays retryable.
private suspend fun connectionRoute(
	checker: ServiceAvailabilityChecker,
	tokenStore: ITokenStore,
	auth: IAuthService,
	session: SessionViewModel,
	saved: OfflineReturnRoute,
): AppRoute? {
	when (checker.check()) {
		ServiceAvailability.NoInternet -> return AppRoute.Offline(OfflineReason.NoInternet)
		ServiceAvailability.SlowConnection -> return AppRoute.Offline(OfflineReason.SlowConnection)
		ServiceAvailability.BackendUnavailable -> return AppRoute.Offline(OfflineReason.ServiceUnavailable)
		ServiceAvailability.Online -> Unit
	}

	if (tokenStore.getToken()?.refresh.isNullOrBlank()) return AppRoute.Login
	try {
		if (auth.tryRefresh()) {
			// null is reserved for restoring the existing stack after a successful refresh.
			if (!saved.peek().isNullOrEmpty()) return null
			session.nextRouteOrNull()?.let { return it }
		}
	} catch (cancelled: CancellationException) {
		throw cancelled
	} catch (_: Exception) {
		log.error("Session recovery could not complete")
	}
	return if (tokenStore.getToken()?.refresh.isNullOrBlank()) AppRoute.Login
	else AppRoute.Offline(OfflineReason.ServiceUnavailable)
}

private fun AppNavigator.finishRecovery(target: AppRoute?, saved: OfflineReturnRoute) {
	if (target == null) {
		saved.consume()?.let { restore(it) }
	} else {
		if (target == AppRoute.Login) saved.clear()
		resetTo(target)
	}
}

val appNavigationModule = module {
	single { AppNavigator() }
	single { OfflineReturnRoute() }

	navigation<AppRoute.Splash> {
		val serviceChecker = get<ServiceAvailabilityChecker>()
		val tokenStore = get<ITokenStore>()
		val authService = get<IAuthService>()
		val session = koinAppViewModel<SessionViewModel>()
		val navigator = get<AppNavigator>()

		val saved = get<OfflineReturnRoute>()
		var waiting by remember { mutableStateOf(false) }

		if (waiting) {
			Box(
				modifier = Modifier.fillMaxSize().background(appBackgroundGradient())
					.safeDrawingPadding().padding(20.dp),
				contentAlignment = Alignment.Center,
			) {
				Card(
					modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
					shape = RoundedCornerShape(24.dp),
					colors = CardDefaults.cardColors(
						containerColor = MaterialTheme.colorScheme.surface,
						contentColor = MaterialTheme.colorScheme.onSurface,
					),
					elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
				) {
					Column(
						modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
						horizontalAlignment = Alignment.CenterHorizontally,
						verticalArrangement = Arrangement.spacedBy(16.dp),
					) {
						CircularProgressIndicator(
							modifier = Modifier.size(36.dp),
							color = MaterialTheme.colorScheme.primary,
						)
						Text(
							text = stringResource(Res.string.connection_slow_title),
							style = MaterialTheme.typography.titleLarge,
							textAlign = TextAlign.Center,
							color = MaterialTheme.colorScheme.onSurface,
						)
						Text(
							text = stringResource(Res.string.connection_waiting),
							style = MaterialTheme.typography.bodyMedium,
							textAlign = TextAlign.Center,
							color = MaterialTheme.colorScheme.onSurface,
						)
						Button(
							modifier = Modifier.fillMaxWidth(),
							onClick = { navigator.resetTo(AppRoute.Offline(OfflineReason.UserSelected)) },
						) { Text(stringResource(Res.string.use_offline_mode)) }
					}
				}
			}
		} else {
			SplashScreen()
		}

		LaunchedEffect(Unit) {
			// Clean up pre-upgrade reminders even if the device starts offline.
			tokenStore.getToken()
			val notice = launch {
				delay(4_000L)
				waiting = true
			}
			try {
				val target = connectionRoute(serviceChecker, tokenStore, authService, session, saved)
				if (navigator.isCurrent(AppRoute.Splash)) navigator.finishRecovery(target, saved)
			} finally {
				notice.cancel()
			}
		}
	}

	navigation<AppRoute.Login> {
		val reminders = get<com.calmed.calmedtics.reminders.ReminderSession>()
		LaunchedEffect(reminders) {
			runCatching { reminders.signedOut() }.onFailure {
				log.error("Could not clear reminders on return to login")
			}
		}
		val navigator = get<AppNavigator>()
		val offlineReturnRoute = get<OfflineReturnRoute>()
		val session = koinAppViewModel<SessionViewModel>()
		val authViewModel: AuthViewModel = koinViewModel()
		val scope = rememberCoroutineScope()
		val appApi = get<IAppApi>()

		LoginScreen(
			onNavigateRegister = { navigator.goTo(AppRoute.Register) },
			onNavigateForgotPassword = { navigator.goTo(AppRoute.ForgotPassword) },
			onNavigateOffline = {
				offlineReturnRoute.clear()
				navigator.resetTo(AppRoute.Offline(OfflineReason.UserSelected))
			},
			onLoginSuccess = {
				scope.launch {
					navigator.resetTo(session.nextRouteOrNull() ?: AppRoute.Login)
				}
			},
			onAppleSignIn = {
				scope.launch {
					try {
						val attempt = appApi.getAppleNonce()

						val nonce = attempt["nonce"]
							?: throw IllegalStateException("Missing Apple nonce")

						val attemptId = attempt["attemptId"]
							?: throw IllegalStateException("Missing Apple attempt ID")

						AppleAuthBridge.saveNonce(nonce, attemptId)

						launchAppleSignIn(nonce)
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						log.error("Failed to initialize Apple Sign-In")
						AppleAuthBridge.onIdToken?.invoke(
							Result.failure(e)
						)
					}
				}
			},
			onGoogleSignIn = {
				scope.launch {
					try {
						val googleToken = getGoogleIdToken()
						val ok = authViewModel.loginWithGoogle(googleToken)
						if (ok) {
							navigator.resetTo(session.nextRouteOrNull() ?: AppRoute.Login)
						}
					} catch (_: GoogleSignInHandled) {
						return@launch
					} catch (t: Throwable) {
						log.error("GoogleSignIn failed", t)
					}
				}
			}
		)
	}

	navigation<AppRoute.Register> {
		val navigator = get<AppNavigator>()
		val session = koinAppViewModel<SessionViewModel>()
		val authViewModel: AuthViewModel = koinViewModel()
		val scope = rememberCoroutineScope()
		val appApi = get<IAppApi>()

		RegisterScreen(
			onNavigateLogin = { navigator.resetTo(AppRoute.Login) },
			onRegisterSuccess = { navigator.resetTo(AppRoute.Login) },
			onAppleLoginSuccess = {
				scope.launch {
					navigator.resetTo(
						session.nextRouteOrNull() ?: AppRoute.Login
					)
				}
			},
			onGoogleSignIn = {
				scope.launch {
					try {
						val googleToken = getGoogleIdToken()
						val ok = authViewModel.loginWithGoogle(googleToken)
						if (ok) {
							navigator.resetTo(session.nextRouteOrNull() ?: AppRoute.Login)
						}
					} catch (_: GoogleSignInHandled) {
						return@launch
					} catch (t: Throwable) {
						log.error("GoogleSignIn Register failed", t)
					}
				}
			},
			onAppleSignIn = {
				scope.launch {
					try {
						val attempt = appApi.getAppleNonce()

						val nonce = attempt["nonce"]
							?: throw IllegalStateException("Missing Apple nonce")

						val attemptId = attempt["attemptId"]
							?: throw IllegalStateException("Missing Apple attempt ID")

						AppleAuthBridge.saveNonce(nonce, attemptId)

						launchAppleSignIn(nonce)
					} catch (e: CancellationException) {
						throw e
					} catch (e: Exception) {
						log.error("Failed to initialize Apple Sign-In")
						AppleAuthBridge.onIdToken?.invoke(
							Result.failure(e)
						)
					}
				}
			},
		)
	}

	navigation<AppRoute.ForgotPassword> {
		val navigator = get<AppNavigator>()
		ForgotPasswordScreen(onNavigateBack = { navigator.goBack() })
	}

	navigation<AppRoute.AgeConfirm> {
		val session = koinAppViewModel<SessionViewModel>()
		val navigator = get<AppNavigator>()
		val scope = rememberCoroutineScope()
		val loading by session.loading.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
		val error by session.error.collectAsStateWithLifecycle(LocalLifecycleOwner.current)

		AgeConfirmScreen(
			loading = loading,
			error = error,
			onConfirm = {
				scope.launch {
					if (session.confirmOverEighteen()) {
						navigator.resetTo(session.nextRouteOrNull() ?: AppRoute.Login)
					}
				}
			},
			onDecline = {
				scope.launch {
					session.logout()
					navigator.resetTo(AppRoute.Login)
				}
			}
		)
	}

	navigation<AppRoute.Offline> { route ->
		val serviceChecker = get<ServiceAvailabilityChecker>()
		val tokenStore = get<ITokenStore>()
		val authService = get<IAuthService>()
		val offlineReturnRoute = get<OfflineReturnRoute>()
		val session = koinAppViewModel<SessionViewModel>()
		val navigator = get<AppNavigator>()
		val scope = rememberCoroutineScope()
		val monitor = get<ConnectivityMonitor>()
		var reason by remember(route.reason) { mutableStateOf(route.reason) }
		var checking by remember { mutableStateOf(false) }

		fun retry() {
			if (checking || !navigator.isCurrent(route)) return
			checking = true
			scope.launch {
				try {
					val target = connectionRoute(serviceChecker, tokenStore, authService, session, offlineReturnRoute)
					if (!navigator.isCurrent(route)) return@launch
					if (target is AppRoute.Offline) {
						reason = target.reason
					} else {
						navigator.finishRecovery(target, offlineReturnRoute)
					}
				} finally {
					checking = false
				}
			}
		}

		// The screen owns all retries, so a manual tap cannot race automatic recovery.
		LaunchedEffect(route, monitor) {
			var last: NetworkType? = null
			monitor.network.collect { current ->
				val previous = last
				last = current
				if (reason != OfflineReason.UserSelected && navigator.isCurrent(route)) {
					if (current == NetworkType.None) {
						reason = OfflineReason.NoInternet
					} else if (previous != null || reason == OfflineReason.NoInternet) {
						retry()
					}
				}
			}
		}

		OfflineModeScreen(
			reason = reason,
			checking = checking,
			onTryOnline = { retry() },
			onOpenDownload = { exercise ->
				navigator.goTo(
					AppRoute.Video(listOf(exercise), 0, exercise.weekNumber)
				)
			}
		)
	}

	navigation<AppRoute.WelcomeVideo> {
		val settings = get<AppSettings>()
		val session = koinAppViewModel<SessionViewModel>()
		val navigator = get<AppNavigator>()

		WelcomeVideoScreen(
			onSkip = {
				session.onWelcomeHandled(session.user.value?.id)
				navigator.resetTo(AppRoute.CourseOverview)
			},
			onContinue = { dontShowAgain ->
				session.onWelcomeHandled(session.user.value?.id)
				if (dontShowAgain) {
					settings.setShowWelcomeVideo(session.user.value?.id, false)
				}
				navigator.resetTo(AppRoute.CourseOverview)
			}
		)
	}

	navigation<AppRoute.CourseOverview> {
		val settings = get<AppSettings>()
		val session = koinAppViewModel<SessionViewModel>()
		val navigator = get<AppNavigator>()
		val scope = rememberCoroutineScope()

		CourseOverviewScreen(
			onSkip = {
				session.onCourseOverviewHandled(session.user.value?.id)
				scope.launch {
					navigator.resetTo(session.nextRouteOrNull() ?: AppRoute.Payment)
				}
			},
			onContinue = { dontShowAgain ->
				session.onCourseOverviewHandled(session.user.value?.id)
				if (dontShowAgain) {
					settings.setShowCourseOverview(session.user.value?.id, false)
				}
				scope.launch {
					navigator.resetTo(session.nextRouteOrNull() ?: AppRoute.Payment)
				}
			}
		)
	}

	navigation<AppRoute.Onboarding> {
		val session = koinAppViewModel<SessionViewModel>()
		val navigator = get<AppNavigator>()
		val scope = rememberCoroutineScope()
		val user by session.user.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
		val userInfo by session.userInfo.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
		val loading by session.loading.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
		val error by session.error.collectAsStateWithLifecycle(LocalLifecycleOwner.current)

		val currentUser = user
		if (currentUser == null) {
			LaunchedEffect(Unit) {
				if (!loading && error == null) {
					session.loadSession()
				}
			}
			Text(error ?: stringResource(Res.string.loading))
			return@navigation
		}

		val info = userInfo
		if (info == null) {
			Text(stringResource(Res.string.user_info_missing))
			return@navigation
		}

		OnboardingScreen(
			user = currentUser,
			userInfo = info,
			onSkip = {
				scope.launch {
					if (session.skipOnboarding()) navigator.resetTo(AppRoute.Main)
				}
			},
			onFinished = { dto ->
				scope.launch {
					if (session.completeOnboarding(dto)) navigator.resetTo(AppRoute.Main)
				}
			}
		)
	}

	navigation<AppRoute.Payment> {
		val session = koinAppViewModel<SessionViewModel>()
		val navigator = get<AppNavigator>()
		val scope = rememberCoroutineScope()

		PaymentScreen(
			sessionViewModel = session,
                     onAccountDeleted = {
                             scope.launch {
                                     navigator.resetTo(AppRoute.Login)
                             }
                     },
                     onPaid = {
				scope.launch {
					navigator.resetTo(session.nextRouteOrNull() ?: AppRoute.Login)
				}
			},
			onLogout = {
				scope.launch {
					session.logout()
					navigator.resetTo(AppRoute.Login)
				}
			}
		)
	}

	navigation<AppRoute.Video> { route ->
		val navigator = get<AppNavigator>()
		val exercises = route.exercises

		if (exercises.isEmpty()) {
			LaunchedEffect(Unit) { navigator.goBack() }
			return@navigation
		}

		VideoScreen(
			exercises = exercises,
			startIndex = route.startIndex,
			currentWeek = route.currentWeek,
			onBack = { navigator.goBack() },
			onOpenOffline = {
				navigator.resetTo(AppRoute.Offline(OfflineReason.UserSelected))
			},
		)
	}

	navigation<AppRoute.HelpSupport> {
		val navigator = get<AppNavigator>()
		val authService = get<IAuthService>()

		HelpSupportScreen(
			onBack = { navigator.goBack() },
			onSendMessage = { subject, message ->
				try {
					authService.sendSupportMessage(
						SupportMessageRequestDto(subject = subject, message = message)
					)
				} catch (t: Throwable) {
					false
				}
			}
		)
	}

	navigation<AppRoute.Main> {
		val navigator = get<AppNavigator>()
		val offlineReturnRoute = get<OfflineReturnRoute>()
		val session = koinAppViewModel<SessionViewModel>()
		val homeViewModel: HomeViewModel = koinViewModel()
		val exercisesViewModel: ExercisesViewModel = koinViewModel()

		MainScreen(
			sessionViewModel = session,
			homeViewModel = homeViewModel,
			exercisesViewModel = exercisesViewModel,
			onLogoutToLogin = {
				offlineReturnRoute.clear()
				session.resetRoutingFlags()
				navigator.resetTo(AppRoute.Login)
			},
			onAccountDeleted = {
				offlineReturnRoute.clear()
				session.resetRoutingFlags()
				navigator.resetTo(AppRoute.Login)
			},
			onOpenVideoFromList = { exercises, startIndex ->
				navigator.goTo(
					AppRoute.Video(
						exercises = exercises,
						startIndex = startIndex,
						currentWeek = homeViewModel.home.value?.currentWeek ?: 1
					)
				)
			},
			onOpenHelpSupport = {
				navigator.goTo(AppRoute.HelpSupport)
			}
		)
	}
}
