package com.calmed.calmedbackend.routing

import io.ktor.server.plugins.ratelimit.rateLimit

import io.ktor.server.plugins.ratelimit.RateLimitName

import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.CreateCheckoutSessionDto
import com.calmed.calmedbackend.model.dto.request.VerifyAppleReceiptDto
import com.calmed.calmedbackend.model.dto.request.VerifyGoogleReceiptDto
import com.calmed.calmedbackend.service.specification.IPaymentService
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import org.koin.ktor.ext.inject
import org.slf4j.LoggerFactory
import java.util.UUID
import com.calmed.calmedbackend.model.dto.request.CapturePayPalOrderDto
import com.apple.itunes.storekit.model.Environment
import kotlinx.serialization.Serializable


@Serializable
private data class AppleNotificationRequest(
    val signedPayload: String
)
private val paymentLogger = LoggerFactory.getLogger("com.calmed.calmedbackend.routing.PaymentRoutes")

fun Route.paymentRoutes() {
    val paymentService by inject<IPaymentService>()

    route("/payment") {
        post("/webhook") {
            val payload = try {
                call.receiveText()
            } catch (e: Exception) {
                paymentLogger.warn("Failed to read Stripe webhook payload: {}", e.message)
                ""
            }
            val sigHeader = call.request.headers["Stripe-Signature"] ?: ""

            when (val res = paymentService.handleStripeWebhook(payload, sigHeader)) {
                is AppResult.Success -> {
                    call.respond(HttpStatusCode.OK)
                }
                is AppResult.Failure -> {
                    paymentLogger.warn("Stripe webhook processing failed: {}", res.message)
                    throw BusinessException(res.httpStatusCode, res.message)
                }
            }
        }
        post("/google/notifications") {
            val auth = paymentService.authenticateGoogleNotification(
                authorizationHeader = call.request.headers["Authorization"]
            )

            if (auth is AppResult.Failure) {
                call.respond(auth.httpStatusCode)
                return@post
            }

            val payload = call.receiveText()
            when (val result = paymentService.processGoogleNotification(payload)) {
                is AppResult.Success -> call.respond(HttpStatusCode.NoContent)
                is AppResult.Failure -> call.respond(result.httpStatusCode)
            }
        }
        post("/apple/notifications/production") {
            val dto = call.receive<AppleNotificationRequest>()

            if (dto.signedPayload.isBlank()) {
                call.respond(HttpStatusCode.BadRequest)
                return@post
            }

            val processed = paymentService.processAppleNotification(
                signedPayload = dto.signedPayload,
                environment = Environment.PRODUCTION
            )

            if (processed) {
                call.respond(HttpStatusCode.OK)
            } else {
                call.respond(HttpStatusCode.BadRequest)
            }
        }

        post("/apple/notifications/sandbox") {
            val dto = call.receive<AppleNotificationRequest>()

            if (dto.signedPayload.isBlank()) {
                call.respond(HttpStatusCode.BadRequest)
                return@post
            }

            val processed = paymentService.processAppleNotification(
                signedPayload = dto.signedPayload,
                environment = Environment.SANDBOX
            )

            if (processed) {
                call.respond(HttpStatusCode.OK)
            } else {
                call.respond(HttpStatusCode.BadRequest)
            }
        }

        authenticate("auth-jwt") {
            get("/status") {
                val jwt = call.principal<JWTPrincipal>() ?: throw BusinessException(
                    HttpStatusCode.Unauthorized,
                    "Invalid authentication"
                )
                val userId = UUID.fromString(jwt.subject)
                when (val status = paymentService.paymentStatus(userId)) {
                    is AppResult.Success -> call.respond(HttpStatusCode.OK, status.data)
                    is AppResult.Failure -> throw BusinessException(status.httpStatusCode, status.message)
                }
            }

            rateLimit(RateLimitName("payment-create")) {
                post("/checkout-session") {
                    val jwt = call.principal<JWTPrincipal>() ?: throw BusinessException(
                        HttpStatusCode.Unauthorized,
                        "Invalid authentication"
                    )
                    val userId = UUID.fromString(jwt.subject)
                    val dto = call.receive<CreateCheckoutSessionDto>()
                    when (val res = paymentService.createCheckoutSession(userId, dto)) {
                        is AppResult.Success -> call.respond(HttpStatusCode.OK, res.data)
                        is AppResult.Failure -> throw BusinessException(res.httpStatusCode, res.message)
                    }
                }
            }
            rateLimit(RateLimitName("payment-create")) {
                post("/paypal/create-order") {
                    val jwt = call.principal<JWTPrincipal>() ?: throw BusinessException(
                        HttpStatusCode.Unauthorized,
                        "Invalid authentication"
                    )

                    val userId = UUID.fromString(jwt.subject)

                    when (val res = paymentService.createPayPalOrder(userId)) {
                        is AppResult.Success -> call.respond(HttpStatusCode.OK, res.data)
                        is AppResult.Failure -> throw BusinessException(res.httpStatusCode, res.message)
                    }
                }
            }

            rateLimit(RateLimitName("payment-verify")) {
                post("/paypal/capture-order") {
                    val jwt = call.principal<JWTPrincipal>() ?: throw BusinessException(
                        HttpStatusCode.Unauthorized,
                        "Invalid authentication"
                    )

                    val userId = UUID.fromString(jwt.subject)
                    val dto = call.receive<CapturePayPalOrderDto>()

                    when (val res = paymentService.capturePayPalOrder(userId, dto)) {
                        is AppResult.Success -> call.respond(HttpStatusCode.OK, res.data)
                        is AppResult.Failure -> throw BusinessException(res.httpStatusCode, res.message)
                    }
                }
            }

            rateLimit(RateLimitName("payment-verify")) {
                post("/apple/verify") {
                    val jwt = call.principal<JWTPrincipal>() ?: throw BusinessException(
                        HttpStatusCode.Unauthorized,
                        "Invalid authentication"
                    )
                    val userId = UUID.fromString(jwt.subject)
                    val dto = call.receive<VerifyAppleReceiptDto>()
                    when (val res = paymentService.verifyApplePurchase(userId, dto)) {
                        is AppResult.Success -> call.respond(HttpStatusCode.OK, res.data)
                        is AppResult.Failure -> throw BusinessException(res.httpStatusCode, res.message)
                    }
                }
            }

            rateLimit(RateLimitName("payment-verify")) {
                post("/google/verify") {
                    val jwt = call.principal<JWTPrincipal>() ?: throw BusinessException(
                        HttpStatusCode.Unauthorized,
                        "Invalid authentication"
                    )
                    val userId = UUID.fromString(jwt.subject)
                    val dto = call.receive<VerifyGoogleReceiptDto>()
                    when (val res = paymentService.verifyGooglePurchase(userId, dto)) {
                        is AppResult.Success -> call.respond(HttpStatusCode.OK, res.data)
                        is AppResult.Failure -> throw BusinessException(res.httpStatusCode, res.message)
                    }
                }
            }

            rateLimit(RateLimitName("payment-verify")) {
                post("/stripe/verify-session") {
                    val jwt = call.principal<JWTPrincipal>() ?: throw BusinessException(
                        HttpStatusCode.Unauthorized,
                        "Invalid authentication"
                    )
                    val userId = UUID.fromString(jwt.subject)
                    val sessionId = call.request.queryParameters["sessionId"]
                        ?: throw BusinessException(HttpStatusCode.BadRequest, "Missing sessionId")

                    when (val res = paymentService.verifyStripeSession(userId, sessionId)) {
                        is AppResult.Success -> call.respond(HttpStatusCode.OK, res.data)
                        is AppResult.Failure -> throw BusinessException(res.httpStatusCode, res.message)
                    }
                }
            }
        }
    }
}
