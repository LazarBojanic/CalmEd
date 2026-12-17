package com.calmed.calmedbackend.routing

import io.ktor.server.plugins.ratelimit.rateLimit

import io.ktor.server.plugins.ratelimit.RateLimitName

import com.auth0.jwt.exceptions.JWTVerificationException
import com.calmed.calmedbackend.auth.apple.AppleTokenApi
import com.calmed.calmedbackend.config.AppleConfig
import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.AppleLoginDto
import com.calmed.calmedbackend.model.dto.request.LoginDto
import com.calmed.calmedbackend.model.dto.request.PasswordResetDto
import com.calmed.calmedbackend.model.dto.request.PasswordResetEmailDto
import com.calmed.calmedbackend.model.dto.request.RefreshDto
import com.calmed.calmedbackend.model.dto.request.RegisterDto
import com.calmed.calmedbackend.model.dto.response.MessageDto
import com.calmed.calmedbackend.model.dto.response.TokenPairDto
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.http.content.resolveResource
import io.ktor.server.request.receive
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.route
import org.koin.ktor.ext.inject
import java.net.URLEncoder
import java.util.UUID
import com.calmed.calmedbackend.model.dto.request.GoogleLoginDto
import com.calmed.calmedbackend.service.specification.IAuthService
import com.calmed.calmedbackend.auth.apple.AppleAuthNonceService
import com.calmed.calmedbackend.util.ProgramTime



fun Route.authRoutes() {
	val authService by inject<IAuthService>()


	rateLimit(RateLimitName("auth")) {
		route("/auth/register") {
			post {
				val registerDto = call.receive<RegisterDto>()
				val result = authService.register(
					dto = registerDto,
					timezone = ProgramTime.parseTimezone(
						call.request.headers[ProgramTime.TIMEZONE_HEADER]
					)
				)

				when (result) {
					is AppResult.Success -> {
						call.respond(
							HttpStatusCode.Created,
							MessageDto("Registration successful. Please check your email to verify your account before logging in.")
						)
					}

					is AppResult.Failure -> {
						throw BusinessException(result.httpStatusCode, result.message)
					}
				}
			}
		}
	}

	rateLimit(RateLimitName("auth")) {
		route("/auth/login") {
			post {
				val loginDto = call.receive<LoginDto>()
				val tokenPairDto = authService.login(loginDto)

				when (tokenPairDto) {
					is AppResult.Success -> {
						call.respond(HttpStatusCode.OK, tokenPairDto.data)
					}

					is AppResult.Failure -> {
						throw BusinessException(tokenPairDto.httpStatusCode, tokenPairDto.message)
					}
				}
			}
		}
	}

	rateLimit(RateLimitName("auth")) {
		route("/auth/google") {
			post {
				val dto = call.receive<GoogleLoginDto>()

				val result = authService.loginWithGoogle(
					idToken = dto.idToken,
					timezone = ProgramTime.parseTimezone(
						call.request.headers[ProgramTime.TIMEZONE_HEADER]
					)
				)

				when (result) {
					is AppResult.Success -> call.respond(HttpStatusCode.OK, result.data)
					is AppResult.Failure -> throw BusinessException(result.httpStatusCode, result.message)
				}
			}
		}
	}
	rateLimit(RateLimitName("auth")) {
		route("/auth/apple/nonce") {
			val appleAuthNonceService by inject<AppleAuthNonceService>()

			post {
				val attempt = appleAuthNonceService.generateNonce()

				call.response.headers.append("Cache-Control", "no-store")

				call.respond(
					HttpStatusCode.OK,
					mapOf(
						"attemptId" to attempt.attemptId,
						"nonce" to attempt.nonce
					)
				)
			}
		}
	}
	rateLimit(RateLimitName("auth")) {
		route(path = "/auth/apple") {
			post {
				val dto = call.receive<AppleLoginDto>()

				val result: AppResult<TokenPairDto> =
					authService.loginWithApple(
						identityToken = dto.identityToken,
						nonce = dto.nonce,
						attemptId = dto.attemptId,
						timezone = ProgramTime.parseTimezone(
							call.request.headers[ProgramTime.TIMEZONE_HEADER]
						)
					)

				when (result) {
					is AppResult.Success -> {
						call.respond(HttpStatusCode.OK, result.data)
					}

					is AppResult.Failure -> {
						throw BusinessException(result.httpStatusCode, result.message)
					}
				}

			}
		}
	}

	rateLimit(RateLimitName("auth")) {
		route("/auth/apple/callback") {
			val appleTokenApi by inject<AppleTokenApi>()
			val appleConfig by inject<AppleConfig>()

			get {
				val params = call.request.queryParameters
				handleAppleCallback(call, params, appleTokenApi, appleConfig)
			}
			post {
				val params = call.receiveParameters()
				handleAppleCallback(call, params, appleTokenApi, appleConfig)
			}
		}
	}

	rateLimit(RateLimitName("auth")) {
		route("/auth/apple/callback/web") {
			val appleTokenApi by inject<AppleTokenApi>()
			val appleConfig by inject<AppleConfig>()

			get {
				val params = call.request.queryParameters
				handleAppleWebCallback(call, params, appleTokenApi, appleConfig)
			}
			post {
				val params = call.receiveParameters()
				handleAppleWebCallback(call, params, appleTokenApi, appleConfig)
			}
		}
	}

	rateLimit(RateLimitName("auth-refresh")) {
		route("/auth/refresh") {
			post {
				val refreshDto = call.receive<RefreshDto>()
				val tokenPairDto = authService.refresh(refreshDto)

				when (tokenPairDto) {
					is AppResult.Success -> {
						call.respond(HttpStatusCode.OK, tokenPairDto.data)
					}

					is AppResult.Failure -> {
						throw BusinessException(tokenPairDto.httpStatusCode, tokenPairDto.message)
					}
				}
			}
		}
	}
	rateLimit(RateLimitName("auth")) {
		route("/auth/verify-email") {
			get {
				val token = call.request.queryParameters["token"]
				if (token != null) {
					val result = authService.verifyEmail(token)

					when (result) {
						is AppResult.Success -> {
							call.respondText(
								text = verificationSuccessPage(),
								contentType = ContentType.Text.Html,
								status = HttpStatusCode.OK
							)
						}

						is AppResult.Failure -> {
							call.respondText(
								text = verificationFailurePage(result.message),
								contentType = ContentType.Text.Html,
								status = result.httpStatusCode
							)
						}
					}
				} else {
					throw BusinessException(HttpStatusCode.BadRequest, "Missing token")
				}
			}
		}
	}

	rateLimit(RateLimitName("auth-reset")) {
		route("/auth/forgot-password") {
			post {
				val dto = call.receive<PasswordResetEmailDto>()
				val result = authService.sendPasswordResetEmail(dto.email)

				when (result) {
					is AppResult.Success -> {
						val messageDto = MessageDto("Password reset email sent.")
						call.respond(HttpStatusCode.OK, messageDto)
					}

					is AppResult.Failure -> {
						val messageDto = MessageDto("Password reset email not sent.")
						call.respond(HttpStatusCode.OK, messageDto)
					}
				}
			}
		}
	}

	rateLimit(RateLimitName("auth-reset")) {
		route("/auth/reset-password") {
			get {
				val token = call.request.queryParameters["token"]
				if (token != null) {
					try {
						authService.passwordResetVerifier().verify(token)
					} catch (e: JWTVerificationException) {
						call.respondText(
							text = verificationFailurePage("Invalid or expired reset token."),
							contentType = ContentType.Text.Html,
							status = HttpStatusCode.Unauthorized
						)
						return@get
					}
					val resource = call.resolveResource("static/auth/reset-password.html")
					if (resource != null) {
						call.respond(resource)
					} else {
						throw BusinessException(HttpStatusCode.InternalServerError, "Resource not found")
					}
				} else {
					throw BusinessException(HttpStatusCode.BadRequest, "Missing reset token")
				}
			}
			post {
				val dto = call.receive<PasswordResetDto>()
				val result = authService.resetPassword(dto.passwordResetToken, dto.newPassword)

				when (result) {
					is AppResult.Success -> {
						call.respond(HttpStatusCode.OK, mapOf("message" to "Password has been successfully reset"))
					}

					is AppResult.Failure -> {
						throw BusinessException(result.httpStatusCode, result.message)
					}
				}
			}
		}
	}

	authenticate("auth-jwt") {
		rateLimit(RateLimitName("auth-logout")) {
			route("/auth/logout") {
				post {
					val jwt = call.principal<JWTPrincipal>()
					if (jwt != null) {
						val id = UUID.fromString(jwt.subject)
						val logoutResult = authService.logout(id)

						when (logoutResult) {
							is AppResult.Success -> {
								call.respond(HttpStatusCode.OK, mapOf("message" to "Logged out successfully"))
							}

							is AppResult.Failure -> {
								throw BusinessException(logoutResult.httpStatusCode, logoutResult.message)
							}
						}
					} else {
						throw BusinessException(HttpStatusCode.Unauthorized, "Invalid authentication")
					}
				}
			}
		}
	}
}

private suspend fun handleAppleCallback(
	call: ApplicationCall,
	params: Parameters,
	appleTokenApi: AppleTokenApi,
	appleConfig: AppleConfig
) {
	val error = params["error"]
	val code = params["code"]
	val idTokenRaw = params["id_token"]
	val stateParam = params["state"]
		?.takeIf { it.isNotBlank() }
		?.let { "&state=${URLEncoder.encode(it, "UTF-8")}" }
		.orEmpty()

	val redirectUrl = when {
		!error.isNullOrBlank() -> {
			"calmed://apple?status=error&error=${URLEncoder.encode(error, "UTF-8")}$stateParam"
		}
		!idTokenRaw.isNullOrBlank() -> {
			"calmed://apple?status=success&id_token=${URLEncoder.encode(idTokenRaw, "UTF-8")}$stateParam"
		}
		!code.isNullOrBlank() -> {
			val tokenResponse = appleTokenApi.exchangeCode(code, appleConfig.redirectURI)
			val resolvedIdToken = tokenResponse.id_token
			if (!resolvedIdToken.isNullOrBlank()) {
				"calmed://apple?status=success&id_token=${URLEncoder.encode(resolvedIdToken, "UTF-8")}$stateParam"
			} else {
				val err = tokenResponse.error ?: "token_exchange_failed"
				"calmed://apple?status=error&error=${URLEncoder.encode(err, "UTF-8")}$stateParam"
			}
		}
		else -> "calmed://apple?status=error&error=missing_params$stateParam"
	}

	call.respondText(
		"""
			<!DOCTYPE html>
			<html>
			<head>
			<meta charset="utf-8"/>
			<title>Apple Sign In Redirect</title>
			</head>
			<body>
			<script>
				window.location.href = "$redirectUrl";
			</script>
			<p>Redirecting…</p>
			</body>
			</html>
		""".trimIndent(),
		ContentType.Text.Html
	)
}

private suspend fun handleAppleWebCallback(
	call: ApplicationCall,
	params: Parameters,
	appleTokenApi: AppleTokenApi,
	appleConfig: AppleConfig
) {
	val error = params["error"]
	val code = params["code"]
	val idTokenRaw = params["id_token"]

	val redirectUrl = when {
		!error.isNullOrBlank() -> {
			"/login?status=error&error=${URLEncoder.encode(error, "UTF-8")}"
		}
		!idTokenRaw.isNullOrBlank() -> {
			"/payment?status=success&id_token=${URLEncoder.encode(idTokenRaw, "UTF-8")}"
		}
		!code.isNullOrBlank() -> {
			val tokenResponse = appleTokenApi.exchangeCode(code, "https://api.calm-ed.com/auth/apple/callback/web")
			val resolvedIdToken = tokenResponse.id_token
			if (!resolvedIdToken.isNullOrBlank()) {
				"/payment?status=success&id_token=${URLEncoder.encode(resolvedIdToken, "UTF-8")}"
			} else {
				val err = tokenResponse.error ?: "token_exchange_failed"
				"/login?status=error&error=${URLEncoder.encode(err, "UTF-8")}"
			}
		}
		else -> "/login?status=error&error=missing_params"
	}

	call.respondText(
		"""
			<!DOCTYPE html>
			<html>
			<head>
			<meta charset="utf-8"/>
			<title>Apple Sign In Web Redirect</title>
			</head>
			<body>
			<script>
				window.location.href = "$redirectUrl";
			</script>
			<p>Redirecting…</p>
			</body>
			</html>
		""".trimIndent(),
		ContentType.Text.Html
	)
}

private fun verificationSuccessPage(): String {
	return """
	<!DOCTYPE html>
	<html>
	<head>
		<meta charset="UTF-8">
		<title>Email Verified</title>
		<style>
			body { font-family: Arial, sans-serif; text-align: center; padding: 40px; }
			h1 { color: #4CAF50; }
		</style>
	</head>
	<body>
		<h1>✅ Email Verified</h1>
		<p>Your email address has been successfully verified.</p>
		<p>You can now return to the app and log in.</p>
	</body>
	</html>
	""".trimIndent()
}

private fun verificationFailurePage(message: String): String {
	return """
	<!DOCTYPE html>
	<html>
	<head>
		<meta charset="UTF-8">
		<title>Verification Failed</title>
		<style>
			body { font-family: Arial, sans-serif; text-align: center; padding: 40px; }
			h1 { color: #F44336; }
		</style>
	</head>
	<body>
		<h1>❌ Verification Failed</h1>
		<p>$message</p>
	</body>
	</html>
	""".trimIndent()
}

private fun passwordResetPage(token: String): String {
	return """
    <!DOCTYPE html>
    <html>
    <head>
        <meta charset="UTF-8">
        <title>Reset Your Password</title>
        <style>
            body { font-family: Arial, sans-serif; display: flex; justify-content: center; padding-top: 50px; background-color: #f4f4f9; }
            .container { background: white; padding: 30px; border-radius: 8px; box-shadow: 0 4px 6px rgba(0,0,0,0.1); width: 300px; }
            h2 { color: #333; text-align: center; }
            input { width: 100%; padding: 10px; margin: 10px 0; border: 1px solid #ccc; border-radius: 4px; box-sizing: border-box; }
            button { width: 100%; padding: 10px; background-color: #4CAF50; color: white; border: none; border-radius: 4px; cursor: pointer; }
            button:hover { background-color: #45a049; }
            #message { margin-top: 15px; text-align: center; font-size: 14px; }
        </style>
    </head>
    <body>
        <div class="container">
            <h2>Reset Password</h2>
            <input type="password" id="newPassword" placeholder="Enter new password" required>
            <input type="password" id="confirmPassword" placeholder="Confirm new password" required>
            <button onclick="submitReset()">Update Password</button>
            <div id="message"></div>
        </div>

        <script>
            async function submitReset() {
                const password = document.getElementById('newPassword').value;
                const confirm = document.getElementById('confirmPassword').value;
                const messageDiv = document.getElementById('message');

                if (password !== confirm) {
                    messageDiv.style.color = 'red';
                    messageDiv.innerText = 'Passwords do not match';
                    return;
                }

                try {
                    const response = await fetch('/auth/reset-password', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({
                            passwordResetToken: '$token',
                            newPassword: password
                        })
                    });

                    const result = await response.json();
                    if (response.ok) {
                        messageDiv.style.color = 'green';
                        messageDiv.innerText = '✅ ' + result.message;
                        // Optional: hide form after success
                        document.querySelector('button').disabled = true;
                    } else {
                        messageDiv.style.color = 'red';
                        messageDiv.innerText = '❌ ' + (result.message || 'Error resetting password');
                    }
                } catch (err) {
                    messageDiv.style.color = 'red';
                    messageDiv.innerText = '❌ Network error';
                }
            }
        </script>
    </body>
    </html>
    """.trimIndent()
}
