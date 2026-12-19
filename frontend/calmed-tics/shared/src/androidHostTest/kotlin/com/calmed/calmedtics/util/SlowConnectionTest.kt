package com.calmed.calmedtics.util

import com.calmed.calmedtics.shouldOpenOffline
import com.calmed.calmedtics.navigation.AppRoute
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

class SlowConnectionTest {
    @Test fun mainWithoutNetworkNeedsNoPreviousOnlineEvent() {
        assertTrue(shouldOpenOffline(AppRoute.Main, NetworkType.None))
    }

    @Test fun lossDuringSplashIsReevaluatedOnMain() {
        assertFalse(shouldOpenOffline(AppRoute.Splash, NetworkType.None))
        assertTrue(shouldOpenOffline(AppRoute.Main, NetworkType.None))
    }

    @Test fun offlineAndVideoDoNotRedirectAgain() {
        assertFalse(shouldOpenOffline(AppRoute.Offline(), NetworkType.None))
        assertFalse(shouldOpenOffline(AppRoute.Video(emptyList(), 0, 1), NetworkType.None))
    }

    @Test fun slowMobileRouteRemainsOnline() {
        assertFalse(shouldOpenOffline(AppRoute.Main, NetworkType.Mobile))
    }

    @Test fun slowMobilePingCanOutliveTheOldDeadline() {
        val result = runBlocking {
            probeConnection({ true }, { delay(3_800L); true })
        }
        assertEquals(ServiceAvailability.Online, result)
    }

    @Test fun noRouteDoesNotContactServer() {
        val pauses = mutableListOf<Long>()
        val result = runBlocking {
            probeConnection({ false }, { fail("Unexpected request") }, pause = { pauses.add(it) })
        }
        assertEquals(listOf(1_500L), pauses)
        assertEquals(ServiceAvailability.NoInternet, result)
    }

    @Test fun transientLossDuringHandoverCanRecover() {
        var connected = false
        val result = runBlocking {
            probeConnection({ connected }, { true }, pause = { connected = true })
        }
        assertEquals(ServiceAvailability.Online, result)
    }

    @Test fun recoversOnThirdAttemptWithBackoff() {
        var calls = 0
        val pauses = mutableListOf<Long>()
        val result = runBlocking {
            probeConnection({ true }, {
                if (++calls < 3) throw IOException()
                true
            }, pause = { pauses.add(it) })
        }
        assertEquals(3, calls)
        assertEquals(listOf(750L, 1_500L), pauses)
        assertEquals(ServiceAvailability.Online, result)
    }

    @Test fun consecutiveFailuresAreBounded() {
        var calls = 0
        val result = runBlocking {
            probeConnection({ true }, { calls++; throw IOException() }, pause = {})
        }
        assertEquals(3, calls)
        assertEquals(ServiceAvailability.SlowConnection, result)
    }

    @Test fun httpFailureIsNotReportedAsMissingInternet() {
        val result = runBlocking {
            probeConnection({ true }, { false }, pause = { fail("Unexpected retry") })
        }
        assertEquals(ServiceAvailability.BackendUnavailable, result)
    }

    @Test fun lossDuringBackoffStopsRetry() {
        var connected = true
        var calls = 0
        val result = runBlocking {
            probeConnection({ connected }, { calls++; throw IOException() }, pause = { connected = false })
        }
        assertEquals(1, calls)
        assertEquals(ServiceAvailability.NoInternet, result)
    }

    @Test fun blockedPingHasOneOverallDeadline() {
        val result = runBlocking {
            probeConnection({ true }, { awaitCancellation() }, budgetMs = 100L)
        }
        assertEquals(ServiceAvailability.SlowConnection, result)
    }

    @Test fun cancellationDoesNotStartAnotherRequest() {
        assertFailsWith<CancellationException> {
            runBlocking {
                probeConnection({ true }, { throw CancellationException("Leaving screen") },
                    pause = { fail("Unexpected retry") })
            }
        }
    }

    @Test fun manualRetryGetsANewChance() {
        runBlocking {
            assertEquals(ServiceAvailability.NoInternet, probeConnection({ false }, { true }, pause = {}))
            assertEquals(ServiceAvailability.Online, probeConnection({ true }, { true }))
        }
    }
}
