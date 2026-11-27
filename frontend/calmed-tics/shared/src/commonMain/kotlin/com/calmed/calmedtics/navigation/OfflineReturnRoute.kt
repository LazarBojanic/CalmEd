package com.calmed.calmedtics.navigation

class OfflineReturnRoute {
	private var routes: List<AppRoute>? = null

	fun save(routes: List<AppRoute>) {
		this.routes = routes.toList()
	}

	fun peek(): List<AppRoute>? = routes

	fun consume(): List<AppRoute>? {
		val saved = routes
		routes = null
		return saved
	}

	fun clear() {
		routes = null
	}
}
