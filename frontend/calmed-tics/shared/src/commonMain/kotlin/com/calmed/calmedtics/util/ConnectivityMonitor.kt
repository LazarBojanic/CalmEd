package com.calmed.calmedtics.util

import kotlinx.coroutines.flow.StateFlow

enum class NetworkType {
	Wifi,
	Ethernet,
	Mobile,
	Other,
	None,
}

interface ConnectivityMonitor {
	val network: StateFlow<NetworkType>
	suspend fun awaitCurrent(): NetworkType

	// Platforms may reconcile missed callbacks while the application is visible.
	suspend fun reconcileWhileVisible() {}
}
