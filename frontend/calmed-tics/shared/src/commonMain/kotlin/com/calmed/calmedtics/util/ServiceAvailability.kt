package com.calmed.calmedtics.util

import com.calmed.calmedtics.http.IAppApi
import kotlinx.coroutines.withTimeoutOrNull

enum class ServiceAvailability {
	Online,
	NoInternet,
	BackendUnavailable,
}

class ServiceAvailabilityChecker(
	private val monitor: ConnectivityMonitor,
	private val appApi: IAppApi,
) {
	suspend fun check(timeoutMillis: Long = 3_500L): ServiceAvailability {
		val network = monitor.awaitCurrent()
		if (network == NetworkType.None) return ServiceAvailability.NoInternet

		val reachable = withTimeoutOrNull(timeoutMillis) {
			runCatching { appApi.ping() }.getOrDefault(false)
		} ?: false

		if (!reachable && monitor.awaitCurrent() == NetworkType.None) {
			return ServiceAvailability.NoInternet
		}

		return if (reachable) {
			ServiceAvailability.Online
		} else {
			ServiceAvailability.BackendUnavailable
		}
	}
}
