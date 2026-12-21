package com.calmed.calmedtics.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AndroidConnectivityMonitor(context: Context) : ConnectivityMonitor {

	private val connectivityManager =
		context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

	private val state = MutableStateFlow(resolveNetworkType())

	override val network: StateFlow<NetworkType> = state.asStateFlow()

	// Read the default network after the callback, not synchronously inside it.
	// During a Wi-Fi/mobile handover keep the last transport until loss is confirmed.
	private val main = Handler(Looper.getMainLooper())
	private var lossPending = false
	private val confirmLoss = Runnable {
		lossPending = false
		state.value = resolveNetworkType()
	}

	private fun updateNetwork() {
		main.post {
			val current = resolveNetworkType()
			if (current == NetworkType.None && state.value != NetworkType.None) {
				if (!lossPending) {
					lossPending = true
					main.postDelayed(confirmLoss, 1_500L)
				}
			} else {
				main.removeCallbacks(confirmLoss)
				lossPending = false
				state.value = current
			}
		}
	}

	private val callback = object : ConnectivityManager.NetworkCallback() {
		override fun onAvailable(network: Network) {
			updateNetwork()
		}

		override fun onLost(network: Network) {
			updateNetwork()
		}

		override fun onCapabilitiesChanged(
			network: Network,
			networkCapabilities: NetworkCapabilities,
		) {
			updateNetwork()
		}

		override fun onUnavailable() {
			updateNetwork()
		}
	}

	init {
		runCatching { connectivityManager?.registerDefaultNetworkCallback(callback) }
			.onFailure { android.util.Log.w("CalmEdNetwork", "Default network callback unavailable") }
	}

	override suspend fun awaitCurrent(): NetworkType {
		val current = resolveNetworkType()
		if (current != state.value) updateNetwork()
		return current
	}

	// Local ConnectivityManager reads only. No DNS or HTTP traffic.
	override suspend fun reconcileWhileVisible() {
		while (true) {
			awaitCurrent()
			delay(3_000L)
		}
	}

	private fun resolveNetworkType(): NetworkType {
		val manager = connectivityManager ?: return NetworkType.None
		val activeNetwork = manager.activeNetwork ?: return NetworkType.None
		val capabilities =
			manager.getNetworkCapabilities(activeNetwork) ?: return NetworkType.None

		if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
			return NetworkType.None
		}
		// INTERNET is a candidate route. CalmEd checks reachability with its own /ping.
		// Android validation can lag behind a usable connection on EDGE or UMTS.

		return when {
			capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.Wifi
			capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkType.Ethernet
			capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.Mobile
			else -> NetworkType.Other
		}
	}
}
