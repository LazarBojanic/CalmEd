package com.calmed.calmedtics.service.implementation

import com.calmed.calmedtics.http.AppHttpClient
import com.calmed.calmedtics.http.IAppApi
import com.calmed.calmedtics.model.dto.TokenDto
import com.calmed.calmedtics.model.dto.request.AppleLoginDto
import com.calmed.calmedtics.model.dto.request.ForgotPasswordDto
import com.calmed.calmedtics.model.dto.request.GoogleLoginDto
import com.calmed.calmedtics.model.dto.request.LoginUserDto
import com.calmed.calmedtics.model.dto.request.RegisterUserDto
import com.calmed.calmedtics.model.dto.request.SupportMessageRequestDto
import com.calmed.calmedtics.service.specification.IAuthService
import com.calmed.calmedtics.store.ITokenStore
import com.calmed.calmedtics.auth.AppleAuthBridge

class AuthService(
    private val api: IAppApi,
    private val tokenStore: ITokenStore,
    private val appHttpClient: AppHttpClient,
) : IAuthService {

    override suspend fun login(email: String, password: String): Boolean {
        val trimmedEmail = email.trim()
        val loginDto = LoginUserDto(email = trimmedEmail, password = password)
        val token = api.login(loginDto)
        return storeTokenIfValid(token)
    }

    override suspend fun register(
        email: String,
        username: String,
        password: String,
        confirmPassword: String
    ): Boolean {
        val trimmedEmail = email.trim()
        val trimmedUsername = username.trim()
        val registerDto = RegisterUserDto(
            email = trimmedEmail,
            username = trimmedUsername,
            password = password,
            confirmPassword = confirmPassword
        )
        return api.register(registerDto)
    }

    override suspend fun forgotPassword(email: String): String? {
        val trimmedEmail = email.trim()
        val forgotPasswordDto = ForgotPasswordDto(email = trimmedEmail)
        val response = api.forgotPassword(forgotPasswordDto)
        if (response != null) {
            return response.message
        } else {
            return null
        }
    }

    override suspend fun logout() {
        try {
            api.logout()
        } catch (e: Throwable) {
        } finally {
            tokenStore.clear()
        }
    }

    override suspend fun tryRefresh(): Boolean {
        val staleAccessToken = tokenStore.getToken()?.access
        // Refresh can rotate credentials. Do not replay a POST after an ambiguous timeout.
        return appHttpClient.refreshTokens(staleAccessToken) != null
    }

    private suspend fun storeTokenIfValid(token: TokenDto?): Boolean {
        if (token != null) {
            val access = token.access
            val refresh = token.refresh
            if (access != null && access.isNotBlank() && refresh != null && refresh.isNotBlank()) {
                val tokenDto = TokenDto(access = access, refresh = refresh)
                tokenStore.setToken(tokenDto)
                return true
            } else {
                return false
            }
        } else {
            return false
        }
    }

    override suspend fun loginWithGoogle(idToken: String): Boolean {
        val token = api.loginWithGoogle(GoogleLoginDto(idToken = idToken))
        return storeTokenIfValid(token)
    }

    override suspend fun loginWithApple(identityToken: String): Boolean {
        val attempt = AppleAuthBridge.consumeNonce() ?: return false

        return try {
            val token = api.loginWithApple(
                dto = AppleLoginDto(
                    identityToken = identityToken,
                    nonce = attempt.nonce,
                    attemptId = attempt.attemptId
                )
            )

            storeTokenIfValid(token)

        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun sendSupportMessage(
        request: SupportMessageRequestDto
    ): Boolean {
        return api.sendSupportMessage(request) != null
    }
}
