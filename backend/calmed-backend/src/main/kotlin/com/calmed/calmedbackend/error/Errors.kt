package com.calmed.calmedbackend.error

import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.model.AppResult
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.CannotTransformContentToTypeException
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.plugins.UnsupportedMediaTypeException
import io.ktor.server.plugins.requestvalidation.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import io.ktor.server.request.contentType

private val logger = LoggerFactory.getLogger("com.calmed.calmedbackend.error.Errors")

private suspend fun ApplicationCall.respondFailure(status: HttpStatusCode, message: String) {
    respond(status, AppResult.Failure(status, message))
}

fun Application.configureStatusPages() {
    install(StatusPages) {
        exception<RequestValidationException> { call, cause ->
            // Validation reasons are defined in the server-side DTO validators.
            // Never log the exception or its body (may contain credentials).
            logger.debug("Request validation failed")
            call.respondFailure(HttpStatusCode.BadRequest, cause.reasons.joinToString(" "))
        }

        exception<BadRequestException> { call, cause ->
            // Deserialization errors can include excerpts of the submitted JSON.
            logger.debug("Invalid API request ({})", cause.javaClass.simpleName)
            call.respondFailure(HttpStatusCode.BadRequest, "Invalid request body or parameters.")
        }

        exception<CannotTransformContentToTypeException> { call, cause ->
            logger.debug(
                "Cannot receive API request ({})",
                cause.javaClass.simpleName
            )

            val contentType = call.request.contentType()

            val isJson =
                contentType.match(ContentType.Application.Json) ||
                        (
                                contentType.contentType.equals("application", ignoreCase = true) &&
                                        contentType.contentSubtype.endsWith("+json", ignoreCase = true)
                                )

            if (isJson) {
                call.respondFailure(
                    HttpStatusCode.BadRequest,
                    "Invalid request body."
                )
            } else {
                call.respondFailure(
                    HttpStatusCode.UnsupportedMediaType,
                    "Unsupported request content type."
                )
            }
        }

        exception<UnsupportedMediaTypeException> { call, _ ->
            call.respondFailure(HttpStatusCode.UnsupportedMediaType, "Unsupported request content type.")
        }

        exception<PayloadTooLargeException> { call, _ ->
            call.respondFailure(HttpStatusCode.PayloadTooLarge, "Request body is too large.")
        }

        exception<NotFoundException> { call, _ ->
            call.respondFailure(HttpStatusCode.NotFound, "Resource not found.")
        }

        exception<BusinessException> { call, cause ->
            if (cause.statusCode.value >= 500) {
                logger.error("Business exception (HTTP {})", cause.statusCode.value, cause)
            } else {
                logger.debug("Business exception (HTTP {})", cause.statusCode.value)
            }
            // Retain intentional application error statuses and existing messages.
            call.respondFailure(cause.statusCode, cause.message)
        }

        exception<Throwable> { call, cause ->
            if (cause is CancellationException) throw cause

            logger.error("Unexpected error occurred", cause)
            call.respondFailure(HttpStatusCode.InternalServerError, "Unexpected error occurred")
        }
    }
}
