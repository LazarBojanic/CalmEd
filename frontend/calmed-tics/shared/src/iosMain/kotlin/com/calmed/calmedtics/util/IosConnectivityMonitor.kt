package com.calmed.calmedtics.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Network.nw_interface_type_cellular
import platform.Network.nw_interface_type_loopback
import platform.Network.nw_interface_type_other
import platform.Network.nw_interface_type_wifi
import platform.Network.nw_interface_type_wired
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_t
import platform.Network.nw_path_uses_interface_type
import platform.darwin.dispatch_get_main_queue

@OptIn(ExperimentalForeignApi::class)
class IosConnectivityMonitor : ConnectivityMonitor {

	private val state = MutableStateFlow(NetworkType.None)
	private val initialized = CompletableDeferred<Unit>()
	private val monitor = nw_path_monitor_create()

	override val network: StateFlow<NetworkType> = state.asStateFlow()

	init {
		val pathMonitor = monitor
		if (pathMonitor == null) {
			initialized.complete(Unit)
		} else {
			nw_path_monitor_set_queue(pathMonitor, dispatch_get_main_queue())
			nw_path_monitor_set_update_handler(pathMonitor) { path ->
				state.value = resolveNetworkType(path)
				initialized.complete(Unit)
			}
			nw_path_monitor_start(pathMonitor)
		}
	}

	override suspend fun awaitCurrent(): NetworkType {
		withTimeoutOrNull(1_000L) { initialized.await() }
		return state.value
	}

	private fun resolveNetworkType(path: nw_path_t): NetworkType {
		if (nw_path_get_status(path) != nw_path_status_satisfied) return NetworkType.None

		return when {
			nw_path_uses_interface_type(path, nw_interface_type_wifi) -> NetworkType.Wifi
			nw_path_uses_interface_type(path, nw_interface_type_wired) -> NetworkType.Ethernet
			nw_path_uses_interface_type(path, nw_interface_type_cellular) -> NetworkType.Mobile
			nw_path_uses_interface_type(path, nw_interface_type_loopback) ||
				nw_path_uses_interface_type(path, nw_interface_type_other) -> NetworkType.Other
			else -> NetworkType.None
		}
	}
}
