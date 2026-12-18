package com.calmed.calmedbackend.routing

import io.ktor.server.plugins.ratelimit.rateLimit

import io.ktor.server.plugins.ratelimit.RateLimitName

import com.calmed.calmedbackend.config.EmailConfig
import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.SupportMessageRequest
import com.calmed.calmedbackend.model.dto.response.SupportMessageResponse
import com.calmed.calmedbackend.service.specification.IAuthService
import com.calmed.calmedbackend.service.specification.IUserService
import io.ktor.http.*
import io.ktor.server.auth.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.koin.ktor.ext.inject

private const val MAX_SUBJECT_LENGTH = 150
private const val MAX_MESSAGE_LENGTH = 5000

fun Route.supportRoutes() {
    val emailConfig by inject<EmailConfig>()
    val authService by inject<IAuthService>()
    val userService by inject<IUserService>()
    authenticate("auth-jwt") {
        rateLimit(RateLimitName("support")) {
            route("/support") {
                post("/message") {
                    val request = call.receive<SupportMessageRequest>()

                    val subject = request.subject.take(MAX_SUBJECT_LENGTH)
                    val message = request.message.take(MAX_MESSAGE_LENGTH)

                    val subjectId = call.requireSubjectId()
                    val user = when (val userResult = userService.getById(subjectId)) {
                        is AppResult.Success -> userResult.data
                        is AppResult.Failure -> throw BusinessException(userResult.httpStatusCode, "User not found.")
                    }

                    val emailResult = authService.sendEmail(
                        from = user.email,
                        to = emailConfig.supportEmail,
                        subject = subject,
                        body = message
                    )

                    when (emailResult) {
                        is AppResult.Success -> {
                            call.respond(
                                HttpStatusCode.OK,
                                SupportMessageResponse(
                                    success = true,
                                    message = "Email sent successfully."
                                )
                            )
                        }

                        is AppResult.Failure -> {
                            call.respond(
                                emailResult.httpStatusCode,
                                SupportMessageResponse(
                                    success = false,
                                    message = "Unable to send your message. Please try again later."
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}
