package com.calmed.calmedtics.ui.component

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.PlayerView
import com.calmed.calmedtics.cast.AndroidCastController
import com.calmed.calmedtics.cast.CastLocalState
import com.calmed.calmedtics.logging.isDevelopment
import com.calmed.calmedtics.service.specification.IVideoDownloadManager
import com.calmed.calmedtics.service.specification.VideoDownloadStatus
import com.calmed.calmedtics.video.VideoQuality
import com.mux.player.MuxPlayer
import com.mux.player.media.MediaItems
import com.mux.player.media.PlaybackResolution
import org.koin.compose.koinInject

@OptIn(UnstableApi::class)
@Composable
actual fun VideoPlayer(
	items: List<VideoItem>,
	startIndex: Int,
	modifier: Modifier,
	quality: VideoQuality,
	muted: Boolean,
	autoPlay: Boolean,
	allowFullscreen: Boolean,
	isFullscreen: Boolean,
	isImmersive: Boolean,
	onFullscreenToggle: (Boolean) -> Unit,
	onIndexChanged: (Int) -> Unit,
	onControlsVisibilityChanged: (Boolean) -> Unit,
	onIsPlayingChanged: (Boolean) -> Unit,
	onPlaybackError: (VideoPlaybackError) -> Unit,
) {
	val context = LocalContext.current
	val activity = LocalActivity.current
	val downloadManager: IVideoDownloadManager = koinInject()
	val castController: AndroidCastController = koinInject()
	val remote by castController.player.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
	val sessionActive by castController.isCasting.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
	val isCasting = sessionActive && remote != null
	val downloadStates by
		downloadManager.states.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
	val currentOnIndexChanged by rememberUpdatedState(onIndexChanged)
	val currentOnFullscreenToggle by rememberUpdatedState(onFullscreenToggle)
	val currentOnControlsVisibilityChanged by rememberUpdatedState(onControlsVisibilityChanged)
	val currentOnIsPlayingChanged by rememberUpdatedState(onIsPlayingChanged)
	val currentOnPlaybackError by rememberUpdatedState(onPlaybackError)
	val latestStartIndex by rememberUpdatedState(startIndex)

	val muxPlayer = remember {
		MuxPlayer.Builder(context = context)
			.enableLogcat(isDevelopment)
			.enableSmartCache(true)
			.applyExoConfig {
				setHandleAudioBecomingNoisy(true)
				// Debug only: API 37 emu64xa can fail after the Goldfish AVC codec starts.
				if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
					Build.VERSION.SDK_INT == 37 && Build.DEVICE == "emu64xa"
				) {
					val selector = MediaCodecSelector { mime, secure, tunneled ->
						val codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneled)
						if (mime == MimeTypes.VIDEO_H264 && !secure && !tunneled) {
							val ranked = codecs.sortedBy { codec ->
								when {
									codec.name == "c2.goldfish.h264.decoder" -> 2
									codec.softwareOnly -> 0
									else -> 1
								}
							}
							Log.d("CalmEdCodec", "AVC candidates: " + ranked.joinToString { it.name })
							ranked
						} else {
							codecs
						}
					}
					setRenderersFactory(DefaultRenderersFactory(context).setMediaCodecSelector(selector))
				}
			}
			.build()
	}

	DisposableEffect(muxPlayer) {
		onDispose { muxPlayer.release() }
	}

	LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
		muxPlayer.pause()
		castController.pauseRemote()
	}

	val windowInfo = LocalWindowInfo.current
	val deviceLandscape = rememberDeviceLandscape()

	LaunchedEffect(
		isFullscreen,
		isImmersive,
		deviceLandscape,
		activity,
		allowFullscreen,
		windowInfo.containerSize,
		windowInfo.isWindowFocused,
	) {
		val window = activity?.window ?: return@LaunchedEffect
		val controller = WindowCompat.getInsetsController(window, window.decorView)

		if (allowFullscreen) {
			val displayLandscape = windowInfo.containerSize.width > windowInfo.containerSize.height
			activity.requestedOrientation = when {
				isFullscreen && !deviceLandscape ->
					ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
				!isFullscreen && (deviceLandscape || displayLandscape) ->
					ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
				else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
			}
		} else {
			activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
		}

		if (isImmersive) {
			WindowCompat.setDecorFitsSystemWindows(window, false)
			controller.systemBarsBehavior =
				WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
			controller.hide(WindowInsetsCompat.Type.systemBars())
			window.decorView.post {
				WindowCompat.getInsetsController(window, window.decorView)
					.hide(WindowInsetsCompat.Type.systemBars())
			}
		} else {
			controller.show(WindowInsetsCompat.Type.systemBars())
			WindowCompat.setDecorFitsSystemWindows(window, true)
		}
	}

	DisposableEffect(activity) {
		onDispose {
			if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
				activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
				activity.window?.let { window ->
					WindowCompat.getInsetsController(window, window.decorView)
						.show(WindowInsetsCompat.Type.systemBars())
					WindowCompat.setDecorFitsSystemWindows(window, true)
				}
			}
		}
	}

	val downloadedPlaybackIds = remember(downloadStates) {
		downloadStates
			.filterValues { it.status == VideoDownloadStatus.Downloaded }
			.keys
			.toSet()
	}

	val mediaItems = remember(items, quality, downloadedPlaybackIds) {
		items.map { item ->
			if (item.playbackId in downloadedPlaybackIds) {
				MediaItems.forMuxDownload(item.playbackId, item.title)
			} else {
				item.toMuxMediaItem(quality)
			}
		}
	}

	LaunchedEffect(castController) { castController.startIfSupported() }

	val castMediaItems = remember(items, quality, remote) {
		if (remote == null) return@remember emptyList<MediaItem>()
		items.map { item -> item.toMuxMediaItem(quality, forCast = true) }
	}

	LaunchedEffect(muxPlayer, mediaItems) {
		if (mediaItems.isEmpty()) return@LaunchedEffect

		val resuming = muxPlayer.mediaItemCount > 0
		val shouldPlay = if (resuming) muxPlayer.playWhenReady else autoPlay
		val index = if (resuming) muxPlayer.currentMediaItemIndex else latestStartIndex
		val position = if (resuming) muxPlayer.currentPosition else 0L

		muxPlayer.setMediaItems(mediaItems, index.coerceIn(0, mediaItems.lastIndex), position)
		muxPlayer.prepare()
		muxPlayer.playWhenReady = shouldPlay && !isCasting
	}

	LaunchedEffect(muxPlayer, muted) {
		muxPlayer.volume = if (muted) 0f else 1f
	}

	DisposableEffect(castMediaItems, muxPlayer) {
		castController.localStateProvider = {
			CastLocalState(
				items = castMediaItems,
				index = if (muxPlayer.mediaItemCount > 0) {
					muxPlayer.currentMediaItemIndex
				} else {
					latestStartIndex
				},
				positionMs = if (muxPlayer.mediaItemCount > 0) {
					muxPlayer.currentPosition.coerceAtLeast(0L)
				} else {
					0L
				},
			)
		}
		onDispose { castController.localStateProvider = null }
	}

	LaunchedEffect(isCasting) {
		if (isCasting) {
			muxPlayer.pause()
		} else {
			val target = castController.consumeResumeTarget()
			if (target != null && muxPlayer.mediaItemCount > 0) {
				muxPlayer.seekTo(
					target.index.coerceIn(0, muxPlayer.mediaItemCount - 1),
					target.positionMs,
				)
				muxPlayer.play()
			}
		}
	}

	val activePlayer: Player = if (isCasting) remote ?: muxPlayer else muxPlayer

	val stream = items.getOrNull(startIndex)?.playbackId
	val streaming = !isCasting && stream != null && stream !in downloadedPlaybackIds
	val recovery = remember(activePlayer, stream, startIndex, streaming) { StreamRecovery() }

	DisposableEffect(activePlayer, recovery) {
		val listener = object : Player.Listener {
			override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
				currentOnIndexChanged(activePlayer.currentMediaItemIndex)
			}

			override fun onIsPlayingChanged(isPlaying: Boolean) {
				currentOnIsPlayingChanged(isPlaying)
			}

			override fun onPlayerError(error: PlaybackException) {
				if (streaming && error.isStreamConnectionFailure() &&
					activePlayer.currentMediaItemIndex == startIndex
				) {
					recovery.failed()
					return
				}
				recovery.reset()
				val isNetworkError = error.errorCode ==
					PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
					error.errorCode ==
					PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
					error.cause is java.io.IOException
				currentOnPlaybackError(
					if (isNetworkError) VideoPlaybackError.Network else VideoPlaybackError.Unknown
				)
			}
		}
		activePlayer.addListener(listener)
		onDispose { activePlayer.removeListener(listener) }
	}

	Box(modifier) {
		AndroidView(
			factory = { ctx ->
				PlayerView(ctx).apply {
					layoutParams = FrameLayout.LayoutParams(
						ViewGroup.LayoutParams.MATCH_PARENT,
						ViewGroup.LayoutParams.MATCH_PARENT
					)
					setBackgroundColor(android.graphics.Color.BLACK)
					setShutterBackgroundColor(android.graphics.Color.BLACK)
					useController = true
					controllerAutoShow = true
					controllerShowTimeoutMs = 3000
					controllerHideOnTouch = true
					setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
					setControllerVisibilityListener(
						PlayerView.ControllerVisibilityListener { visibility ->
							currentOnControlsVisibilityChanged(visibility == View.VISIBLE)
						}
					)
					if (allowFullscreen) {
						setFullscreenButtonClickListener { shouldBeFullscreen ->
							currentOnFullscreenToggle(shouldBeFullscreen)
						}
					} else {
						setFullscreenButtonClickListener(null)
					}
					player = activePlayer
				}
			},
			update = { view ->
				view.player = activePlayer
				view.setFullscreenButtonState(isFullscreen)
			},
			modifier = Modifier.matchParentSize(),
		)
		if (streaming) {
			StreamConnectionNotice(muxPlayer, startIndex, recovery)
		}
	}
}

private fun VideoItem.toMuxMediaItem(
	quality: VideoQuality,
	forCast: Boolean = false,
): MediaItem {
	val token = tokenFor(quality)
	val builder = MediaItems.builderFromMuxPlaybackId(
		playbackId = playbackId,
		maxResolution = if (token.isNullOrBlank()) quality.toPlaybackResolution() else null,
		playbackToken = token,
	)
		.setMediaMetadata(
			MediaMetadata.Builder()
				.setTitle(title)
				.build()
		)

	if (forCast) {
		builder.setMimeType(MimeTypes.APPLICATION_M3U8)
	}

	return builder.build()
}

private fun VideoQuality.toPlaybackResolution(): PlaybackResolution = when (this) {
	VideoQuality.R480 -> PlaybackResolution.LD_480
	VideoQuality.R720 -> PlaybackResolution.HD_720
	VideoQuality.R1080 -> PlaybackResolution.FHD_1080
}

internal actual val playerHandlesNetworkLoss: Boolean = true
