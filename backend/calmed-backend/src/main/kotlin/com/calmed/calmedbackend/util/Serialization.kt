package com.calmed.calmedbackend.util

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import kotlinx.serialization.json.Json

fun Application.configureSerialization() {
    install(ContentNegotiation) {
        // Keep the existing response format and unknown-field compatibility.
        // Strict parsing applies only to the HTTP JSON converter, not the
        // shared Json helper used by other integrations.
        json(Json(Util.jsonFormat()) {
            isLenient = false
        })
    }
}
