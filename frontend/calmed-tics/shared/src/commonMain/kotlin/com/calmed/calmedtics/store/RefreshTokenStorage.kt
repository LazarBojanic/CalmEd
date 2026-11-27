package com.calmed.calmedtics.store

interface RefreshTokenStorage {
	fun read(): String?
	fun write(refreshToken: String)
	fun clear()
}
