package com.calmed.calmedtics.util

import com.calmed.calmedtics.http.IAppApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

enum class ServiceAvailability {
	Online,
	NoInternet,
	SlowConnection,
	BackendUnavailable,
}

class ServiceAvailabilityChecker(
	private val monitor: ConnectivityMonitor,
	private val appApi: IAppApi,
) {
	suspend fun check(timeoutMillis: Long = 30_000L): ServiceAvailability =
		probeConnection(
			hasRoute = { monitor.awaitCurrent() != NetworkType.None },
			ping = { appApi.ping() },
			budgetMs = timeoutMillis,
		)
}

// Only the read-only health check is retried. Backoff counts against the same deadline.
internal suspend fun probeConnection(
	hasRoute: suspend () -> Boolean,
	ping: suspend () -> Boolean,
	budgetMs: Long = 30_000L,
	pause: suspend (Long) -> Unit = { delay(it) },
): ServiceAvailability {
	return withTimeoutOrNull(budgetMs) {
		if (!hasRoute()) {
			// Allow a default network handover or the first platform callback.
			pause(1_500L)
			if (!hasRoute()) return@withTimeoutOrNull ServiceAvailability.NoInternet
		}

		val backoff = longArrayOf(750L, 1_500L)
		for (attempt in 0..backoff.size) {
			currentCoroutineContext().ensureActive()
			val response = try {
				// Let a slow response finish instead of restarting every few seconds.
				ping()
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (_: Exception) {
				null
			}
			currentCoroutineContext().ensureActive()
			when (response) {
				true -> return@withTimeoutOrNull ServiceAvailability.Online
				// We received an HTTP response. Do not retry an unknown non-200 status.
				false -> return@withTimeoutOrNull ServiceAvailability.BackendUnavailable
				null -> Unit
			}
			if (attempt < backoff.size) {
				pause(backoff[attempt])
				if (!hasRoute()) return@withTimeoutOrNull ServiceAvailability.NoInternet
			}
		}
		if (hasRoute()) ServiceAvailability.SlowConnection else ServiceAvailability.NoInternet
	} ?: if (hasRoute()) ServiceAvailability.SlowConnection else ServiceAvailability.NoInternet
}
