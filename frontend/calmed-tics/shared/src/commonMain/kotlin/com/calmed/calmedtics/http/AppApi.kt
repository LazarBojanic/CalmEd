package com.calmed.calmedtics.http

import com.calmed.calmedtics.model.dto.TokenDto
import com.calmed.calmedtics.model.dto.request.AppleLoginDto
import com.calmed.calmedtics.model.dto.request.ForgotPasswordDto
import com.calmed.calmedtics.model.dto.request.GoogleLoginDto
import com.calmed.calmedtics.model.dto.request.LoginUserDto
import com.calmed.calmedtics.model.dto.request.RegisterUserDto
import com.calmed.calmedtics.model.dto.request.SetIsOnboardedDto
import com.calmed.calmedtics.model.dto.request.SetConfirmOverEighteenDto
import com.calmed.calmedtics.model.dto.request.SupportMessageRequestDto
import com.calmed.calmedtics.model.dto.request.UserExerciseProgressUpdateDto
import com.calmed.calmedtics.model.dto.request.UserInfoTicsUpdateDto
import com.calmed.calmedtics.model.dto.request.VerifyAppleReceiptDto
import com.calmed.calmedtics.model.dto.request.VerifyGoogleReceiptDto
import com.calmed.calmedtics.model.dto.response.HomeDto
import com.calmed.calmedtics.model.dto.response.MessageDto
import com.calmed.calmedtics.model.dto.response.PaymentStatusDto
import com.calmed.calmedtics.model.dto.response.UserDto
import com.calmed.calmedtics.model.dto.response.UserInfoTicsDto
import com.calmed.calmedtics.model.dto.response.ProgramExerciseDto
import com.calmed.calmedtics.model.dto.response.ExerciseGroupDto
import com.calmed.calmedtics.model.dto.response.SupportMessageResponseDto
import io.ktor.client.call.body
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.get
import io.ktor.client.request.delete
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.client.plugins.expectSuccess
import com.calmed.calmedtics.util.currentTimezoneId

class AppApi(private val appHttpClient: AppHttpClient) : IAppApi {
	private val client get() = appHttpClient.client

	override suspend fun register(dto: RegisterUserDto): Boolean {
		val resp: HttpResponse = client.post("/auth/register") {
			headers.append("X-User-Timezone", currentTimezoneId())
			setBody(dto)
		}

		return resp.status == HttpStatusCode.Created ||
				resp.status == HttpStatusCode.OK
	}

	override suspend fun login(dto: LoginUserDto): TokenDto? {
		val resp: HttpResponse = client.post("/auth/login") { setBody(dto) }
		return when (resp.status) {
			HttpStatusCode.OK, HttpStatusCode.Created -> resp.body<TokenDto>()
			else -> null
		}
	}

	override suspend fun loginWithGoogle(dto: GoogleLoginDto): TokenDto? {
		try {
			val resp = client.post("/auth/google") {
				headers.append("X-User-Timezone", currentTimezoneId())
				setBody(dto)
			}

			return when (resp.status) {
				HttpStatusCode.OK, HttpStatusCode.Created -> resp.body<TokenDto>()
				else -> null
			}
		} catch (_: Exception) {
			return null
		}
	}
	override suspend fun getAppleNonce(): Map<String, String> {
		val response = client.post("/auth/apple/nonce")

		if (response.status != HttpStatusCode.OK) {
			throw IllegalStateException("Failed to obtain Apple authentication challenge")
		}

		val result = response.body<Map<String, String>>()

		if (result["nonce"].isNullOrBlank() ||
			result["attemptId"].isNullOrBlank()
		) {
			throw IllegalStateException("Invalid Apple authentication challenge")
		}

		return result
	}
	override suspend fun loginWithApple(dto: AppleLoginDto): TokenDto? {
		val resp = client.post("/auth/apple") {
			headers.append("X-User-Timezone", currentTimezoneId())
			setBody(dto)
		}

		return when (resp.status) {
			HttpStatusCode.OK,
			HttpStatusCode.Created -> resp.body<TokenDto>()
			else -> null
		}
	}
	override suspend fun forgotPassword(dto: ForgotPasswordDto): MessageDto? {
		val resp: HttpResponse = client.post("/auth/forgot-password") { setBody(dto) }
		return when (resp.status) {
			HttpStatusCode.OK -> resp.body<MessageDto>()
			else -> null
		}
	}

	override suspend fun logout(): MessageDto? {
		return try {
			val resp: HttpResponse = client.post("/auth/logout")
			when (resp.status) {
				HttpStatusCode.OK -> resp.body<MessageDto>()
				else -> null
			}
		}
		catch (_: ClientRequestException) {
			null
		}
		catch (_: Throwable) {
			null
		}
	}

	override suspend fun ping(): Boolean {
		val resp = client.get("/ping")
		return resp.status == HttpStatusCode.OK
	}

	override suspend fun getUser(id: String): UserDto? {
		val resp: HttpResponse = client.get("/user/$id")
		return when (resp.status) {
			HttpStatusCode.OK -> resp.body<UserDto>()
			else -> null
		}
	}
	override suspend fun uploadProfileImage(
		imageBytes: ByteArray,
		fileName: String
	): UserDto {
		return client.post("/user/profile-image") {
			setBody(
				MultiPartFormDataContent(
					formData {
						append(
							key = "file",
							value = imageBytes,
							headers = Headers.build {
								append(
									HttpHeaders.ContentType,
									ContentType.Image.JPEG.toString()
								)
								append(
									HttpHeaders.ContentDisposition,
									"filename=\"$fileName\""
								)
							}
						)
					}
				)
			)
		}.body()
	}

	override suspend fun setOnboarded(id: String, dto: SetIsOnboardedDto): UserDto? {
		val resp: HttpResponse = client.post("/user/$id/onboarded") { setBody(dto) }
		return when (resp.status) {
			HttpStatusCode.OK -> resp.body<UserDto>()
			else -> null
		}
	}

	override suspend fun confirmOverEighteen(id: String, dto: SetConfirmOverEighteenDto): UserDto? {
		val resp: HttpResponse = client.post("/user/$id/confirm-age") { setBody(dto) }
		return when (resp.status) {
			HttpStatusCode.OK -> resp.body<UserDto>()
			else -> null
		}
	}

	override suspend fun deleteAccount(id: String): Boolean {
		val resp: HttpResponse = client.delete("/user/$id")
		return resp.status == HttpStatusCode.OK
	}

	override suspend fun syncExerciseProgress(
		dto: UserExerciseProgressUpdateDto,
		expectedUserId: String
	): Boolean {

		val response: HttpResponse = client.post(
			"/user-exercise-progress/sync"
		) {

			attributes.put(
				ExpectedAuthenticatedUserId,
				expectedUserId
			)

			expectSuccess = false

			setBody(dto)
		}

		return response.status == HttpStatusCode.OK
	}

	override suspend fun getUserInfoTicsByUserId(userId: String): UserInfoTicsDto? {
		val resp: HttpResponse = client.get("/user-info-tics/user/$userId")
		return when (resp.status) {
			HttpStatusCode.OK -> resp.body<UserInfoTicsDto>()
			else -> null
		}
	}

	override suspend fun updateUserInfoTics(id: String, dto: UserInfoTicsUpdateDto
	): UserInfoTicsDto? {
		val resp: HttpResponse = client.put("/user-info-tics/$id") { setBody(dto) }
		return when (resp.status) {
			HttpStatusCode.OK -> resp.body<UserInfoTicsDto>()
			else -> null
		}
	}



	override suspend fun getHome(
		year: Int,
		month: Int,
		expectedUserId: String
	): HomeDto? {

		val response: HttpResponse = client.get("/home") {

			attributes.put(
				ExpectedAuthenticatedUserId,
				expectedUserId
			)

			headers.append("X-User-Timezone", currentTimezoneId())

			parameter("year", year)
			parameter("month", month)
		}

		return if (response.status == HttpStatusCode.OK) {
			response.body()
		} else {
			null
		}
	}

	override suspend fun getAllProgramExercises(): List<ProgramExerciseDto>? {
		val resp: HttpResponse = client.get(urlString = "/program-exercises")
		return if (resp.status == HttpStatusCode.OK) resp.body() else null
	}

	override suspend fun getAllExerciseGroups(): List<ExerciseGroupDto>? {
		val resp: HttpResponse = client.get(urlString = "/exercise-groups")
		return if (resp.status == HttpStatusCode.OK) resp.body() else null
	}

	override suspend fun getWelcomeVideo(): ProgramExerciseDto? {
		val resp: HttpResponse = client.get(urlString = "/program-exercises/welcome-video")
		return if (resp.status == HttpStatusCode.OK) resp.body() else null
	}

	override suspend fun getCourseOverviewVideo(): ProgramExerciseDto? {
		val resp: HttpResponse = client.get(urlString = "/program-exercises/course-overview-video")
		return if (resp.status == HttpStatusCode.OK) resp.body() else null
	}

	override suspend fun getPaymentStatus(): PaymentStatusDto? {
		val resp: HttpResponse = client.get("/payment/status")
		return if (resp.status == HttpStatusCode.OK) resp.body() else null
	}


	override suspend fun verifyApplePurchase(
		dto: VerifyAppleReceiptDto,
		expectedUserId: String
	): PaymentStatusDto {

		val response = client.post("/payment/apple/verify") {
			attributes.put(
				ExpectedAuthenticatedUserId,
				expectedUserId
			)

			expectSuccess = false
			setBody(dto)
		}

		if (response.status == HttpStatusCode.OK) {
			return response.body()
		}

		throw PaymentVerificationHttpException(
			response.status.value
		)
	}

	override suspend fun verifyGooglePurchase(
		dto: VerifyGoogleReceiptDto,
		expectedUserId: String
	): PaymentStatusDto {

		val response = client.post("/payment/google/verify") {
			attributes.put(
				ExpectedAuthenticatedUserId,
				expectedUserId
			)

			expectSuccess = false
			setBody(dto)
		}

		if (response.status == HttpStatusCode.OK) {
			return response.body()
		}

		throw PaymentVerificationHttpException(
			response.status.value
		)
	}
	override suspend fun sendSupportMessage(
		request: SupportMessageRequestDto
	): SupportMessageResponseDto? {
		val resp: HttpResponse = client.post("/support/message") {
			setBody(request)
		}

		return if (resp.status == HttpStatusCode.OK) resp.body() else null
	}
}

class GooglePurchaseAccountConflictException : Exception()
class PaymentVerificationHttpException(
	val statusCode: Int
) : Exception("Payment verification HTTP $statusCode") {

	val retryable: Boolean
		get() = statusCode == 408 ||
				statusCode == 429 ||
				statusCode in 500..599

	val accountConflict: Boolean
		get() = statusCode == 409
}