package com.calmed.calmedbackend.http

import com.calmed.calmedbackend.error.exception.BusinessException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.plugins.ratelimit.*
import java.net.InetAddress
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

// Only accept numeric IP literals. Never resolve hostnames from request headers.
private fun canonicalIp(value: String?): String? {
    val ip = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (':' in ip) {
        if (!ip.matches(Regex("[0-9a-fA-F:.]+"))) return null
        return runCatching { InetAddress.getByName(ip).hostAddress }.getOrNull()
    }

    val parts = ip.split('.')
    if (parts.size != 4) return null
    val numbers = parts.map { part ->
        if (!part.matches(Regex("[0-9]{1,3}"))) return null
        part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
    }
    return numbers.joinToString(".")
}

internal fun clientIpRateLimitKey(
    peerAddress: String,
    trustedProxyIp: String?,
    realIpHeaders: List<String>
): String {
    val peer = canonicalIp(peerAddress) ?: peerAddress.trim().lowercase()
    val trusted = canonicalIp(trustedProxyIp)
    val client = if (trusted != null && peer == trusted) {
        canonicalIp(realIpHeaders.singleOrNull()) ?: peer
    } else {
        peer
    }
    return "ip:$client"
}

private fun userRateLimitKey(call: ApplicationCall): String {
    val subject = call.principal<JWTPrincipal>("auth-jwt")?.subject
    val id = subject?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: throw BusinessException(HttpStatusCode.Unauthorized, "Invalid authentication")
    return "user:$id"
}

// peerAddress is a test seam; production always reads the connection peer,
// never X-Forwarded-For or an unverified user-supplied identifier.
internal fun Application.configureRateLimiting(
    trustedProxyIp: String? = System.getenv("TRUSTED_PROXY_IP"),
    peerAddress: (ApplicationCall) -> String = { it.request.local.remoteAddress }
) {
    val configuredProxy = trustedProxyIp?.trim()?.takeIf { it.isNotEmpty() }
    require(configuredProxy == null || canonicalIp(configuredProxy) != null) {
        "TRUSTED_PROXY_IP must be a numeric IP address"
    }

    fun ipKey(call: ApplicationCall): String = clientIpRateLimitKey(
        peerAddress(call),
        configuredProxy,
        call.request.headers.getAll("X-Real-IP").orEmpty()
    )

    install(RateLimit) {
        register(RateLimitName("auth")) {
            rateLimiter(limit = 20, refillPeriod = 60.seconds)
            requestKey { call -> ipKey(call) }
        }
        register(RateLimitName("auth-reset")) {
            rateLimiter(limit = 5, refillPeriod = 60.seconds)
            requestKey { call -> ipKey(call) }
        }
        register(RateLimitName("auth-refresh")) {
            rateLimiter(limit = 30, refillPeriod = 60.seconds)
            requestKey { call -> ipKey(call) }
        }
        register(RateLimitName("auth-logout")) {
            rateLimiter(limit = 20, refillPeriod = 60.seconds)
            requestKey { call -> userRateLimitKey(call) }
        }
        register(RateLimitName("support")) {
            rateLimiter(limit = 5, refillPeriod = 60.seconds)
            requestKey { call -> userRateLimitKey(call) }
        }
        register(RateLimitName("payment-verify")) {
            rateLimiter(limit = 10, refillPeriod = 60.seconds)
            requestKey { call -> userRateLimitKey(call) }
        }
        register(RateLimitName("payment-create")) {
            rateLimiter(limit = 10, refillPeriod = 60.seconds)
            requestKey { call -> userRateLimitKey(call) }
        }
    }
}
