package com.calmed.calmedtics.http

import com.calmed.calmedtics.model.dto.TokenDto
import com.calmed.calmedtics.model.dto.request.RefreshDto
import com.calmed.calmedtics.store.ITokenStore
import com.calmed.calmedtics.util.accessTokenSubject
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.accept
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodedPath
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

internal val ExpectedAuthenticatedUserId =
	AttributeKey<String>("CalmEdExpectedAuthenticatedUserId")

private class RefreshTokenConfig {

	var tokenProvider: () -> String? = { null }

	var refresh: suspend (staleAccessToken: String?) -> String? =
		{ null }
}

private val RefreshTokenPlugin = createClientPlugin(
	"RefreshTokenPlugin",
	::RefreshTokenConfig
) {

	on(Send) { request ->

		if (request.url.encodedPath == "/ping") return@on proceed(request)

		val expectedUserId = request.attributes.getOrNull(
			ExpectedAuthenticatedUserId
		)

		val token = pluginConfig.tokenProvider()

		val originalUserId = accessTokenSubject(token)

		if (
			expectedUserId != null &&
			originalUserId != expectedUserId
		) {
			throw IllegalStateException(
				"Authenticated user changed before sending request."
			)
		}

		val hadToken = !token.isNullOrBlank()

		if (hadToken) {

			request.headers.remove(
				HttpHeaders.Authorization
			)

			request.headers.append(
				HttpHeaders.Authorization,
				"Bearer $token"
			)
		}

		var call = proceed(request)

		if (
			hadToken &&
			call.response.status == HttpStatusCode.Unauthorized
		) {

			val newToken = pluginConfig.refresh(token)

			val refreshedUserId = accessTokenSubject(newToken)

			if (
				!newToken.isNullOrBlank() &&
				originalUserId != null &&
				refreshedUserId == originalUserId &&
				(
						expectedUserId == null ||
								refreshedUserId == expectedUserId
						)
			) {

				val retry = HttpRequestBuilder()
					.takeFrom(request)

				retry.headers.remove(
					HttpHeaders.Authorization
				)

				retry.headers.append(
					HttpHeaders.Authorization,
					"Bearer $newToken"
				)

				call = proceed(retry)
			}
		}

		call
	}
}

class AppHttpClient(
	val baseUrl: String,
	val platformEngine: HttpClientEngineFactory<*>,
	private val tokenStore: ITokenStore,
	enableLogging: Boolean = false
) {

	private val json = Json {

		ignoreUnknownKeys = true

		isLenient = true

		explicitNulls = false
	}

	private val refreshMutex = Mutex()

	private val refreshClient = HttpClient(platformEngine) {

		install(ContentNegotiation) {
			json(json)
		}

		install(HttpTimeout) {

			requestTimeoutMillis = 30_000

			connectTimeoutMillis = 30_000

			socketTimeoutMillis = 30_000
		}

		expectSuccess = false
	}

	suspend fun refreshTokens(
		staleAccessToken: String? = null
	): TokenDto? = refreshMutex.withLock {

		val current = tokenStore.getToken()
			?: return@withLock null

		if (
			staleAccessToken != null &&
			current.access != staleAccessToken
		) {

			val staleUserId =
				accessTokenSubject(staleAccessToken)

			val currentUserId =
				accessTokenSubject(current.access)

			return@withLock current.takeIf {
				staleUserId != null &&
						currentUserId == staleUserId
			}
		}

		val refresh = current.refresh
			?.takeIf { it.isNotBlank() }
			?: return@withLock null

		try {

			val response = refreshClient.post(
				"$baseUrl/auth/refresh"
			) {

				contentType(ContentType.Application.Json)

				setBody(
					RefreshDto(refresh = refresh)
				)
			}

			if (
				response.status == HttpStatusCode.Unauthorized ||
				response.status == HttpStatusCode.Forbidden
			) {

				tokenStore.updateIfUnchanged(
					expected = current,
					replacement = null
				)

				return@withLock null
			}

			if (response.status != HttpStatusCode.OK) {

				return@withLock null
			}

			val refreshedToken: TokenDto = response.body()

			val previousUserId =
				accessTokenSubject(current.access)

			val refreshedUserId =
				accessTokenSubject(refreshedToken.access)
					?: return@withLock null

			if (
				previousUserId != null &&
				previousUserId != refreshedUserId
			) {
				return@withLock null
			}

			val updated = tokenStore.updateIfUnchanged(
				expected = current,
				replacement = refreshedToken
			)

			if (!updated) {
				return@withLock null
			}

			refreshedToken

		} catch (e: CancellationException) {

			throw e

		} catch (_: Exception) {

			null
		}
	}

	val client: HttpClient = HttpClient(platformEngine) {

		install(ContentNegotiation) {
			json(json)
		}

		if (enableLogging) {

			install(Logging) {

				level = LogLevel.HEADERS

				sanitizeHeader(
					HttpHeaders.Authorization
				) {
					true
				}
			}
		}

		install(HttpTimeout) {

			requestTimeoutMillis = 30_000

			connectTimeoutMillis = 30_000

			socketTimeoutMillis = 30_000
		}

		install(DefaultRequest) {

			url {
				takeFrom(baseUrl)
			}

			headers.append(
				"User-Agent",
				"CalmEd"
			)

			contentType(ContentType.Application.Json)

			accept(ContentType.Application.Json)
		}

		install(RefreshTokenPlugin) {

			tokenProvider = {
				tokenStore.token.value?.access
			}

			refresh = { staleAccessToken ->

				refreshTokens(
					staleAccessToken = staleAccessToken
				)?.access
			}
		}
	}
}