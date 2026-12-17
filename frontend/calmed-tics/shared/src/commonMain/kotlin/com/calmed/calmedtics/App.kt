package com.calmed.calmedtics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.download_completed
import calmedtics.shared.generated.resources.download_completed_title
import calmedtics.shared.generated.resources.download_failed_title
import calmedtics.shared.generated.resources.status_failed
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import coil3.util.DebugLogger
import com.calmed.calmedtics.logging.isDevelopment
import com.calmed.calmedtics.navigation.AppNavigator
import com.calmed.calmedtics.navigation.AppRoute
import com.calmed.calmedtics.navigation.LocalAppViewModelStoreOwner
import com.calmed.calmedtics.navigation.OfflineReason
import com.calmed.calmedtics.navigation.OfflineReturnRoute
import com.calmed.calmedtics.repository.DownloadedVideosRepository
import com.calmed.calmedtics.service.specification.DownloadEventType
import com.calmed.calmedtics.service.specification.IAuthService
import com.calmed.calmedtics.service.specification.IVideoDownloadManager
import com.calmed.calmedtics.store.ITokenStore
import com.calmed.calmedtics.theme.AppTheme
import com.calmed.calmedtics.ui.component.ConnectivityBanner
import com.calmed.calmedtics.ui.component.ToastCenter
import com.calmed.calmedtics.ui.component.ToastKind
import com.calmed.calmedtics.util.ConnectivityMonitor
import com.calmed.calmedtics.util.NetworkType
import com.calmed.calmedtics.util.ServiceAvailability
import com.calmed.calmedtics.util.ServiceAvailabilityChecker
import io.ktor.client.HttpClient
import org.koin.compose.koinInject
import org.koin.compose.navigation3.koinEntryProvider
import org.koin.core.annotation.KoinExperimentalAPI
import com.calmed.calmedtics.service.implementation.ProgressSyncService
import androidx.compose.runtime.LaunchedEffect

@OptIn(ExperimentalCoilApi::class, KoinExperimentalAPI::class)
@Composable
fun App() {
	val httpClient: HttpClient = koinInject()
	setSingletonImageLoaderFactory { context ->
		ImageLoader.Builder(context)
			.components {
				add(KtorNetworkFetcherFactory(httpClient))
			}
			.crossfade(true)
			.apply { if (isDevelopment) logger(DebugLogger()) }
			.build()
	}

	val navigator: AppNavigator = koinInject()
	val videoDownloadManager: IVideoDownloadManager = koinInject()
	val downloadedVideosRepository: DownloadedVideosRepository = koinInject()
	val connectivityMonitor: ConnectivityMonitor = koinInject()
	val serviceChecker: ServiceAvailabilityChecker = koinInject()
	val authService: IAuthService = koinInject()
	val tokenStore: ITokenStore = koinInject()
	val progressSyncService: ProgressSyncService = koinInject()

	LaunchedEffect(progressSyncService) {
		progressSyncService.run()
	}
	val offlineReturnRoute: OfflineReturnRoute = koinInject()

	val hostViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current) {
		"No host ViewModelStoreOwner was provided"
	}

	val backStack = remember { NavBackStack<NavKey>(AppRoute.Splash) }
	navigator.attach(backStack)
	val entryProvider = koinEntryProvider<NavKey>()

	LaunchedEffect(
		connectivityMonitor,
		navigator,
		backStack,
		serviceChecker,
		authService,
		tokenStore,
		offlineReturnRoute,
	) {
		var previous = connectivityMonitor.awaitCurrent()
		connectivityMonitor.network.collect { current ->
			val last = previous
			previous = current

			if (last != NetworkType.None && current == NetworkType.None) {
				when (val route = backStack.lastOrNull()) {
					null,
					is AppRoute.Splash,
					is AppRoute.Login,
					is AppRoute.Register,
					is AppRoute.ForgotPassword,
					is AppRoute.Video -> Unit

					is AppRoute.Offline -> {
						if (route.reason != OfflineReason.NoInternet) {
							navigator.resetTo(AppRoute.Offline(OfflineReason.NoInternet))
						}
					}

					else -> {
						offlineReturnRoute.save(
							backStack.mapNotNull { it as? AppRoute }
						)
						navigator.resetTo(AppRoute.Offline(OfflineReason.NoInternet))
					}
				}
			} else if (last == NetworkType.None && current != NetworkType.None) {
				val route = backStack.lastOrNull()
				if (route is AppRoute.Offline && offlineReturnRoute.peek() != null) {
					when (serviceChecker.check()) {
						ServiceAvailability.Online -> {
							if (backStack.lastOrNull() is AppRoute.Offline) {
								val token = tokenStore.getToken()
								when {
									token?.refresh.isNullOrBlank() -> {
										offlineReturnRoute.clear()
										navigator.resetTo(AppRoute.Login)
									}

									!authService.tryRefresh() -> {
										offlineReturnRoute.clear()
										navigator.resetTo(AppRoute.Login)
									}

									else -> {
										if (backStack.lastOrNull() is AppRoute.Offline) {
											offlineReturnRoute.consume()?.let {
												navigator.restore(it)
											}
										}
									}
								}
							}
						}

						ServiceAvailability.BackendUnavailable -> {
							val currentRoute = backStack.lastOrNull()
							if (currentRoute is AppRoute.Offline &&
								currentRoute.reason != OfflineReason.ServiceUnavailable
							) {
								navigator.resetTo(AppRoute.Offline(OfflineReason.ServiceUnavailable))
							}
						}

						ServiceAvailability.NoInternet -> Unit
					}
				}
			}
		}
	}

	AppTheme {
		LaunchedEffect(Unit) {
			videoDownloadManager.events.collect { event ->
				val title = downloadedVideosRepository
					.exerciseFor(event.playbackId)
					?.title
					?.takeIf { it.isNotBlank() }
				when (event.type) {
					DownloadEventType.Completed ->
						if (title != null) {
							ToastCenter.show(
								Res.string.download_completed_title,
								title,
								kind = ToastKind.Success
							)
						} else {
							ToastCenter.show(
								Res.string.download_completed,
								kind = ToastKind.Success
							)
						}

					DownloadEventType.Failed ->
						if (title != null) {
							ToastCenter.show(
								Res.string.download_failed_title,
								title,
								kind = ToastKind.Error
							)
						} else {
							ToastCenter.show(
								Res.string.status_failed,
								kind = ToastKind.Error
							)
						}

					DownloadEventType.Expired ->
						if (title != null) {
							ToastCenter.show(
								Res.string.download_failed_title,
								title,
								kind = ToastKind.Error
							)
						} else {
							ToastCenter.show(
								Res.string.status_failed,
								kind = ToastKind.Error
							)
						}
				}
			}
		}

		CompositionLocalProvider(LocalAppViewModelStoreOwner provides hostViewModelStoreOwner) {
			Box(modifier = Modifier.fillMaxSize()) {
				NavDisplay(
					backStack = backStack,
					onBack = { navigator.goBack() },
					entryDecorators = listOf(
						rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
						rememberViewModelStoreNavEntryDecorator<NavKey>(hostViewModelStoreOwner)
					),
					entryProvider = entryProvider
				)

				if (backStack.lastOrNull() !is AppRoute.Offline) {
					ConnectivityBanner(
						modifier = Modifier
							.align(Alignment.TopCenter)
							.statusBarsPadding(),
					)
				}
			}
		}
	}
}
