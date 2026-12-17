package com.calmed.calmedtics.store

import com.calmed.calmedtics.logging.AppLog
import com.calmed.calmedtics.logging.LogTags
import com.calmed.calmedtics.model.dto.TokenDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable

class TokenStore(private val storage: RefreshTokenStorage) : ITokenStore {

	private val log = AppLog(LogTags.AUTH)
	private val mutex = Mutex()
	private val state = MutableStateFlow<TokenDto?>(null)
	private var loaded = false

	override val token: StateFlow<TokenDto?> = state.asStateFlow()

	override suspend fun getToken(): TokenDto? {
		ensureLoaded()
		return state.value
	}

	override suspend fun setToken(tokenDto: TokenDto) {
		ensureLoaded()
		mutex.withLock {
			val refresh = tokenDto.refresh?.takeIf { it.isNotBlank() }
				?: state.value?.refresh
			if (refresh != null) {
				withContext(Dispatchers.IO) { storage.write(refresh) }
			}
			state.value = TokenDto(access = tokenDto.access, refresh = refresh)
			loaded = true
		}
	}

	override suspend fun clear() {
		mutex.withLock {
			withContext(Dispatchers.IO) { storage.clear() }
			state.value = null
			loaded = true
		}
	}
	override suspend fun updateIfUnchanged(
		expected: TokenDto,
		replacement: TokenDto?
	): Boolean {

		ensureLoaded()

		return mutex.withLock {

			val current = state.value
				?: return@withLock false

			if (
				current.access != expected.access ||
				current.refresh != expected.refresh
			) {
				return@withLock false
			}

			withContext(NonCancellable) {

				if (replacement == null) {

					withContext(Dispatchers.IO) {
						storage.clear()
					}

					state.value = null

				} else {

					val refresh = replacement.refresh
						?.takeIf { it.isNotBlank() }
						?: current.refresh

					if (refresh != null) {

						withContext(Dispatchers.IO) {
							storage.write(refresh)
						}
					}

					state.value = TokenDto(
						access = replacement.access,
						refresh = refresh
					)
				}

				loaded = true
			}

			true
		}
	}

	private suspend fun ensureLoaded() {
		mutex.withLock {
			if (loaded) return
			val refresh = withContext(Dispatchers.IO) {
				runCatching { storage.read() }
					.onFailure { log.error("Failed to read refresh token storage", it) }
					.getOrNull()
			}
			state.value = refresh?.let { TokenDto(access = null, refresh = it) }
			loaded = true
		}
	}
}
