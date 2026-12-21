package com.calmed.calmedtics.cast

import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

class CastGateTest {
    @Test fun api24SkipsPlayServicesAndCast() {
        assertFalse(canLoadCast(24) { fail("API 24 must stay local") })
    }

    @Test fun unavailableServicesKeepPlaybackLocal() {
        assertFalse(canLoadCast(29) { false })
    }

    @Test fun newerDeviceWithServicesCanLoadCast() {
        assertTrue(canLoadCast(25) { true })
        assertTrue(canLoadCast(35) { true })
    }

    @Test fun delayedModuleFailureIsCaughtInsideTheWorker() {
        var pending: Runnable? = null
        val errors = mutableListOf<Throwable>()
        val executor = CastLoadExecutor(Executor { pending = it }) { errors.add(it) }
        val crash = IllegalStateException("addListener must be called on main thread")
        executor.execute { throw crash }
        assertTrue(errors.isEmpty())
        checkNotNull(pending).run()
        assertSame(crash, errors.single())
    }

    @Test fun unavailableClassIsContained() {
        val errors = mutableListOf<Throwable>()
        castOperation({ errors.add(it) }) { throw NoClassDefFoundError("Cast") }
        assertTrue(errors.single() is NoClassDefFoundError)
    }

    @Test fun successfulWorkerExecutesOnce() {
        var calls = 0
        CastLoadExecutor(Executor { it.run() }) { fail("Unexpected failure") }
            .execute { calls++ }
        assertEquals(1, calls)
    }
}
