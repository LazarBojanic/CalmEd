package com.calmed.calmedbackend.routing

import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.service.specification.IHomeService
import com.calmed.calmedbackend.util.ProgramTime
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import org.koin.ktor.ext.inject

private const val BUILD_MARKER = "HOME_ROUTE_BUILD_2026_02_10"

fun Route.homeRoutes() {

    val homeService by inject<IHomeService>()

    authenticate("auth-jwt") {

        get(path = "/home") {

            val principal = call.principal<JWTPrincipal>()!!
            val userId = principal.payload.subject

            val timezone = ProgramTime.parseTimezone(
                call.request.headers[ProgramTime.TIMEZONE_HEADER]
            )

            val year = call.request.queryParameters["year"]?.let {
                it.toIntOrNull() ?: throw BusinessException(
                    HttpStatusCode.BadRequest,
                    "Invalid calendar year."
                )
            }

            val month = call.request.queryParameters["month"]?.let {
                it.toIntOrNull() ?: throw BusinessException(
                    HttpStatusCode.BadRequest,
                    "Invalid calendar month."
                )
            }

            val home = homeService.getHome(
                userId = userId,
                year = year,
                month = month,
                requestedTimezone = timezone
            )

            call.response.headers.append(
                HttpHeaders.CacheControl,
                "no-store"
            )

            call.respond(home)
        }

        get("/home-test") {
            call.respond(mapOf("marker" to BUILD_MARKER))
        }
    }
}