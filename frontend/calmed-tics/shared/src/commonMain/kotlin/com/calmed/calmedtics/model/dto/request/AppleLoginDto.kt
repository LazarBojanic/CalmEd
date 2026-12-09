package com.calmed.calmedtics.model.dto.request

import kotlinx.serialization.Serializable

@Serializable
data class AppleLoginDto(
    val identityToken: String,
    val nonce: String,
    val attemptId: String
)