package com.calmed.calmedtics.cast

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.media3.common.Player
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class CastLocalState(
	val items: List<MediaItem>,
	val index: Int,
	val positionMs: Long,
)

data class CastResumeTarget(
	val index: Int,
	val positionMs: Long,
)

@UnstableApi
class AndroidCastController(context: Context) {

	private val app = context.applicationContext
	private val _player = MutableStateFlow<RemoteCastPlayer?>(null)
	val player: StateFlow<Player?> = _player
	private val _isCasting = MutableStateFlow(false)
	val isCasting: StateFlow<Boolean> = _isCasting
	private var started = false

	var localStateProvider: (() -> CastLocalState?)? = null
	private var resumeTarget: CastResumeTarget? = null

	// Called by the video screen on the main thread. Local playback never waits for Cast.
	fun startIfSupported() {
		if (started) return
		castOperation(::disable) {
			if (!canLoadCast(Build.VERSION.SDK_INT) {
				GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) ==
					ConnectionResult.SUCCESS
			}) return
			started = true
			loadCast(app, ready = {
				if (started) {
					val remote = RemoteCastPlayer.Builder(app).build()
					_player.value = remote
					remote.setSessionAvailabilityListener(sessionListener)
				}
			}, failed = ::disable)
		}
	}

	private val sessionListener = object : SessionAvailabilityListener {
		override fun onCastSessionAvailable() {
			val remote = _player.value ?: return
			val state = localStateProvider?.invoke() ?: return
			if (state.items.isEmpty()) return
			castOperation(::disable) {
				val index = state.index.coerceIn(0, state.items.lastIndex)
				remote.setMediaItems(state.items, index, state.positionMs)
				remote.prepare()
				remote.playWhenReady = true
				resumeTarget = null
				_isCasting.value = true
			}
		}

		override fun onCastSessionUnavailable() {
			val remote = _player.value ?: return
			if (!_isCasting.value) return
			castOperation(::disable) {
				resumeTarget = CastResumeTarget(
					index = remote.currentMediaItemIndex.coerceAtLeast(0),
					positionMs = remote.currentPosition.coerceAtLeast(0L),
				)
				_isCasting.value = false
			}
		}
	}

	fun consumeResumeTarget(): CastResumeTarget? {
		val target = resumeTarget
		resumeTarget = null
		return target
	}

	fun pauseRemote() {
		castOperation(::disable) { _player.value?.pause() }
	}

	private fun disable(error: Throwable) {
		Log.w("CalmEdCast", "Using local playback (${error.javaClass.simpleName})")
		// Avoid retrying a broken module on every recomposition or screen change.
		started = true
		if (_isCasting.value) {
			localStateProvider?.invoke()?.let { resumeTarget = CastResumeTarget(it.index, it.positionMs) }
		}
		clearRemote()
	}

	private fun clearRemote() {
		val old = _player.value
		_player.value = null
		_isCasting.value = false
		if (old != null) {
			castOperation({ Log.w("CalmEdCast", "Listener cleanup failed") }) {
				old.setSessionAvailabilityListener(null)
			}
			castOperation({ Log.w("CalmEdCast", "Player cleanup failed") }) { old.release() }
		}
	}

	fun release() {
		started = false
		clearRemote()
	}
}
