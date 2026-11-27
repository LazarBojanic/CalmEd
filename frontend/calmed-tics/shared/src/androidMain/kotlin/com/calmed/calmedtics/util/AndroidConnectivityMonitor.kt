package com.calmed.calmedtics.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AndroidConnectivityMonitor(context: Context) : ConnectivityMonitor {

	private val connectivityManager =
		context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

	private val state = MutableStateFlow(resolveNetworkType())

	override val network: StateFlow<NetworkType> = state.asStateFlow()

	private val callback = object : ConnectivityManager.NetworkCallback() {
		override fun onAvailable(network: Network) {
			state.value = resolveNetworkType()
		}

		override fun onLost(network: Network) {
			state.value = resolveNetworkType()
		}

		override fun onCapabilitiesChanged(
			network: Network,
			networkCapabilities: NetworkCapabilities,
		) {
			state.value = resolveNetworkType()
		}

		override fun onUnavailable() {
			state.value = NetworkType.None
		}
	}

	init {
		runCatching { connectivityManager?.registerDefaultNetworkCallback(callback) }
	}

	override suspend fun awaitCurrent(): NetworkType = state.value

	private fun resolveNetworkType(): NetworkType {
		val manager = connectivityManager ?: return NetworkType.None
		val activeNetwork = manager.activeNetwork ?: return NetworkType.None
		val capabilities =
			manager.getNetworkCapabilities(activeNetwork) ?: return NetworkType.None

		if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
			return NetworkType.None
		}
		if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
			return NetworkType.None
		}

		return when {
			capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.Wifi
			capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkType.Ethernet
			capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.Mobile
			else -> NetworkType.Other
		}
	}
}
