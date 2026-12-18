package com.calmed.calmedbackend

import com.fasterxml.jackson.databind.ObjectMapper
import io.mailtrap.config.MailtrapConfig
import io.mailtrap.factory.MailtrapClientFactory
import io.mailtrap.http.CustomHttpClient
import io.mailtrap.model.request.emails.Address
import io.mailtrap.model.request.emails.MailtrapMail
import io.mailtrap.model.response.emails.SendResponse
import jakarta.validation.Validation
import jakarta.validation.constraints.Email
import org.hibernate.validator.HibernateValidator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** Offline SDK contract tests. No production configuration or outbound HTTP. */
class MailtrapCompatibilityTest {
    private val mapper = ObjectMapper()
    private val sender = "sender@example.com"
    private val recipient = "recipient@example.com"
    private val requests = mutableListOf<MailtrapMail>()

    private fun message(subject: String, body: String): MailtrapMail =
        MailtrapMail.builder()
            .from(Address(sender))
            .to(listOf(Address(recipient)))
            .subject(subject)
            .text(body)
            .build()

    // Intercept the SDK's generic post(String, V, RequestData, Class<T>).
    // JSON is tested explicitly below because this replaces the default transport.
    private fun client(success: Boolean): io.mailtrap.client.MailtrapClient {
        val type = CustomHttpClient::class.java
        val transport = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "toString" -> "OfflineMailtrapTransport"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                "post" -> {
                    val values = requireNotNull(args)
                    assertEquals(SendResponse::class.java, values[3])
                    requests.add(values[1] as MailtrapMail)
                    mapper.readValue("""{"success":$success}""", SendResponse::class.java)
                }
                else -> throw AssertionError("Unexpected transport method: ${method.name}")
            }
        } as CustomHttpClient

        val config = MailtrapConfig.Builder()
            .token("offline-test-token")
            .sandbox(true)
            .inboxId(12345L)
            .httpClient(transport)
            .build()
        return MailtrapClientFactory.createMailtrapClient(config)
    }

    private fun checkMessage(subject: String, body: String) {
        val response = client(true).send(message(subject, body))
        assertTrue(response.isSuccess())
        assertEquals(1, requests.size)
        val json = mapper.readTree(mapper.writeValueAsBytes(requests.single()))
        assertEquals(sender, json.at("/from/email").asText())
        assertEquals(1, json.path("to").size())
        assertEquals(recipient, json.at("/to/0/email").asText())
        assertEquals(subject, json.path("subject").asText())
        assertEquals(body, json.path("text").asText())
    }

    @Test
    fun verificationMessage() {
        checkMessage("Verify your email address", "Verify: https://example.com/verify?token=fake")
    }

    @Test
    fun passwordResetMessage() {
        checkMessage("Reset your password", "Reset: https://example.com/auth/reset-password?token=fake")
    }

    @Test
    fun unsuccessfulResponseIsVisibleToCaller() {
        val response = client(false).send(message("Test", "Offline check"))
        assertEquals(1, requests.size)
        assertFalse(response.isSuccess())
    }

    private data class Recipient(@field:Email val address: String)

    @Test
    fun hibernateValidatesMailAndRejectsMalformedAddress() {
        val factory = Validation.byProvider(HibernateValidator::class.java)
            .configure().buildValidatorFactory()
        try {
            val validator = factory.validator
            val mail = message("Validation", "Offline check")
            val violations = validator.validate(mail)
            assertTrue(violations.isEmpty(), violations.toString())
            assertTrue(validator.validate(Recipient(recipient)).isEmpty())
            assertTrue(validator.validate(Recipient("not-an-email")).isNotEmpty())
        } finally {
            factory.close()
        }
    }
}
