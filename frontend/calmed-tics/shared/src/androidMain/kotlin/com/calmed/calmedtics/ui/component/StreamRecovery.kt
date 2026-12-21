package com.calmed.calmedtics.ui.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal fun PlaybackException.isStreamConnectionFailure(): Boolean {
	val causes = generateSequence(cause) { it.cause }.take(12).toList()
	if (causes.any { it is SSLException }) return false
	return when (errorCode) {
		PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
		PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> true
		PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> causes.any {
			it is UnknownHostException || it is SocketException || it is SocketTimeoutException
		}
		else -> false
	}
}

internal enum class StreamNotice { None, Offline, Reconnecting, Retry }

// One automatic attempt per interruption. A new loss or successful load resets the budget.
internal class StreamRecovery {
	private var interrupted by mutableStateOf(false)
	private var attempted by mutableStateOf(false)
	private var needsRetry by mutableStateOf(false)

	fun lost() {
		interrupted = true
		attempted = false
		needsRetry = false
	}

	fun failed() {
		interrupted = true
		needsRetry = attempted
	}

	fun offerRetry() { needsRetry = true }

	fun retrying() {
		attempted = true
		needsRetry = false
	}

	fun reset() {
		interrupted = false
		attempted = false
		needsRetry = false
	}

	fun notice(offline: Boolean, state: Int, wantsPlay: Boolean): StreamNotice = when {
		state == Player.STATE_ENDED -> StreamNotice.None
		offline -> StreamNotice.Offline
		!interrupted || state == Player.STATE_READY -> StreamNotice.None
		needsRetry || (!wantsPlay && state == Player.STATE_IDLE) -> StreamNotice.Retry
		else -> StreamNotice.Reconnecting
	}

	fun canAutoRetry(state: Int, wantsPlay: Boolean): Boolean =
		interrupted && !needsRetry && !attempted && wantsPlay && state == Player.STATE_IDLE
}
