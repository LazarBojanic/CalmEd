package com.calmed.calmedtics.ui.component

import androidx.media3.common.Player.STATE_BUFFERING
import androidx.media3.common.Player.STATE_ENDED
import androidx.media3.common.Player.STATE_IDLE
import androidx.media3.common.Player.STATE_READY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamRecoveryTest {
	private val recovery = StreamRecovery()

	@Test fun normalBufferingDoesNotTriggerRecovery() {
		assertEquals(StreamNotice.None, recovery.notice(false, STATE_BUFFERING, true))
		assertFalse(recovery.canAutoRetry(STATE_IDLE, true))
	}

	@Test fun connectionLossIsVisibleWhileBufferedVideoPlays() {
		assertEquals(StreamNotice.Offline, recovery.notice(true, STATE_READY, true))
		recovery.lost()
		assertEquals(StreamNotice.None, recovery.notice(false, STATE_READY, true))
		assertFalse(recovery.canAutoRetry(STATE_READY, true))
	}

	@Test fun networkReturnsDuringBuffering() {
		recovery.lost()
		assertEquals(StreamNotice.Reconnecting, recovery.notice(false, STATE_BUFFERING, true))
		assertFalse(recovery.canAutoRetry(STATE_BUFFERING, true))
		recovery.offerRetry()
		assertEquals(StreamNotice.Retry, recovery.notice(false, STATE_BUFFERING, true))
	}

	@Test fun failedStreamGetsOneAutomaticAttempt() {
		recovery.lost()
		recovery.failed()
		assertEquals(StreamNotice.Offline, recovery.notice(true, STATE_IDLE, true))
		assertTrue(recovery.canAutoRetry(STATE_IDLE, true))
		recovery.retrying()
		recovery.failed()
		assertFalse(recovery.canAutoRetry(STATE_IDLE, true))
		assertEquals(StreamNotice.Retry, recovery.notice(false, STATE_IDLE, true))
	}

	@Test fun pausedStreamDoesNotAutoStart() {
		recovery.failed()
		assertFalse(recovery.canAutoRetry(STATE_IDLE, false))
		assertEquals(StreamNotice.Retry, recovery.notice(false, STATE_IDLE, false))
	}

	@Test fun completedStreamStaysFinished() {
		recovery.lost()
		assertFalse(recovery.canAutoRetry(STATE_ENDED, true))
		assertEquals(StreamNotice.None, recovery.notice(true, STATE_ENDED, true))
	}

	@Test fun successfulRecoveryClearsNoticeAndResetsBudget() {
		recovery.failed()
		recovery.retrying()
		recovery.reset()
		assertEquals(StreamNotice.None, recovery.notice(false, STATE_IDLE, true))
		recovery.failed()
		assertTrue(recovery.canAutoRetry(STATE_IDLE, true))
	}

	@Test fun newOutageResetsPreviousFailure() {
		recovery.failed()
		recovery.retrying()
		recovery.failed()
		recovery.lost()
		assertTrue(recovery.canAutoRetry(STATE_IDLE, true))
	}
}
