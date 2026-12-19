package com.calmed.calmedtics.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.retry
import calmedtics.shared.generated.resources.video_connection_failed
import calmedtics.shared.generated.resources.video_connection_lost
import calmedtics.shared.generated.resources.video_reconnecting
import com.calmed.calmedtics.util.ConnectivityMonitor
import com.calmed.calmedtics.util.NetworkType
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
internal fun BoxScope.StreamConnectionNotice(player: Player, index: Int, recovery: StreamRecovery) {
	val monitor: ConnectivityMonitor = koinInject()
	val owner = LocalLifecycleOwner.current
	val network by monitor.network.collectAsStateWithLifecycle(owner)
	val offline = network == NetworkType.None
	var state by remember(recovery) { mutableStateOf(player.playbackState) }
	var wantsPlay by remember(recovery) { mutableStateOf(player.playWhenReady) }

	DisposableEffect(recovery) {
		val listener = object : Player.Listener {
			override fun onPlaybackStateChanged(playbackState: Int) {
				state = playbackState
				if (state == Player.STATE_READY || state == Player.STATE_ENDED) recovery.reset()
			}

			override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
				wantsPlay = playWhenReady
			}
		}
		player.addListener(listener)
		onDispose { player.removeListener(listener) }
	}

	fun retry() {
		if (player.currentMediaItemIndex != index || index !in 0 until player.mediaItemCount ||
			monitor.network.value == NetworkType.None ||
			!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
		) return
		val position = player.currentPosition.coerceAtLeast(0L)
		if (player.playbackState == Player.STATE_BUFFERING) player.stop()
		if (player.playbackState != Player.STATE_IDLE) return
		recovery.retrying()
		player.seekTo(index, position)
		// prepare preserves playWhenReady, including an explicit pause or ON_STOP.
		player.prepare()
	}

	val notice = recovery.notice(offline, state, wantsPlay)
	LaunchedEffect(recovery, offline, state, wantsPlay, notice) {
		when {
			state == Player.STATE_ENDED -> recovery.reset()
			offline -> recovery.lost()
			state == Player.STATE_READY -> recovery.reset()
			notice == StreamNotice.Reconnecting -> {
				if (recovery.canAutoRetry(state, wantsPlay)) {
					delay(1500)
					if (player.playWhenReady && player.playbackState == Player.STATE_IDLE) retry()
				}
				// Let Media3 finish an in-flight load without discarding its buffer.
				delay(10000)
				if (player.playbackState == Player.STATE_BUFFERING ||
					player.playbackState == Player.STATE_IDLE
				) recovery.offerRetry()
			}
		}
	}

	if (notice == StreamNotice.None) return
	val manual = notice == StreamNotice.Retry
	Column(
		modifier = Modifier
			.align(if (manual) Alignment.Center else Alignment.TopCenter)
			.padding(horizontal = 54.dp, vertical = 12.dp)
			.background(Color.Black.copy(alpha = 0.86f), RoundedCornerShape(12.dp))
			.padding(horizontal = 12.dp, vertical = 8.dp)
			.semantics { liveRegion = LiveRegionMode.Polite },
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		val message = when (notice) {
			StreamNotice.Offline -> Res.string.video_connection_lost
			StreamNotice.Reconnecting -> Res.string.video_reconnecting
			else -> Res.string.video_connection_failed
		}
		Text(stringResource(message), color = Color.White)
		if (manual) Button(onClick = { retry() }) { Text(stringResource(Res.string.retry)) }
	}
}
