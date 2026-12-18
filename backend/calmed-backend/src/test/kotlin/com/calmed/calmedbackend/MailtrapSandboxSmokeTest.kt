package com.calmed.calmedbackend

import com.calmed.calmedbackend.config.EmailConfig
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.service.implementation.AuthService
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.util.UUID

/** Explicit opt-in. Sends one synthetic message to Mailtrap Sandbox. */
@EnabledIfEnvironmentVariable(named = "CALMED_SANDBOX_RUN", matches = "yes")
class MailtrapSandboxSmokeTest {
    @Test
    fun sandboxAcceptsOneSyntheticEmail() {
        fun required(key: String): String =
            System.getenv(key)?.trim()?.takeIf { it.isNotEmpty() }
                ?: error("Missing test setting: $key")

        val token = required("CALMED_SANDBOX_TOKEN")
        val inbox = required("CALMED_SANDBOX_INBOX").toLongOrNull()
            ?.takeIf { it > 0 } ?: error("Invalid sandbox inbox ID")
        val sender = required("CALMED_SANDBOX_FROM")
        val marker = UUID.randomUUID().toString().take(8)
        val config = mockk<EmailConfig> {
            every { mailtrapApiToken } returns token
            every { mailtrapInboxId } returns inbox
            every { appEmail } returns sender
        }
        val service = AuthService(
            mockk(), mockk(), mockk(), mockk(), mockk(), mockk(),
            mockk(), config, mockk(), mockk(), mockk(), mockk()
        )
        val subject = "CalmEd sandbox check $marker"
        val result = runBlocking {
            service.sendEmail(
                from = sender,
                to = "calmed-test@example.com",
                subject = subject,
                body = "Synthetic test message. No action required. Reference: $marker"
            )
        }
        when (result) {
            is AppResult.Failure -> throw AssertionError(
                "Mailtrap send failed. Internal status: ${result.httpStatusCode.value}"
            )
            is AppResult.Success -> println("Check Mailtrap Sandbox for: $subject")
        }
    }
}
