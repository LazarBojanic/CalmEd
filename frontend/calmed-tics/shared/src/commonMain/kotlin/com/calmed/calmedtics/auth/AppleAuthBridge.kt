package com.calmed.calmedtics.auth

object AppleAuthBridge {

    var onAuthCode: ((Result<String>) -> Unit)? = null
    var onIdToken: ((Result<String>) -> Unit)? = null

    class AppleAuthAttempt(
        val nonce: String,
        val attemptId: String
    )

    private var expectedAttempt: AppleAuthAttempt? = null

    fun saveNonce(nonce: String, attemptId: String) {
        require(nonce.isNotBlank())
        require(attemptId.isNotBlank())

        expectedAttempt = AppleAuthAttempt(
            nonce = nonce,
            attemptId = attemptId
        )
    }

    fun consumeNonce(): AppleAuthAttempt? {
        val attempt = expectedAttempt
        expectedAttempt = null
        return attempt
    }

    fun clearNonce() {
        expectedAttempt = null
    }
}