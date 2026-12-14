package com.calmed.calmedbackend

import com.calmed.calmedbackend.service.implementation.PaymentService
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StripeRedirectPolicyTest {

    @Test
    fun allowsNewWebsiteDomains() {
        assertTrue(
            PaymentService.isAllowedRedirectUrl(
                "https://calmed-tics.com/payment/success"
            )
        )
        assertTrue(
            PaymentService.isAllowedRedirectUrl(
                "https://www.calmed-tics.com/payment/cancel"
            )
        )
    }

    @Test
    fun preservesExistingWebsiteIntegration() {
        assertTrue(
            PaymentService.isAllowedRedirectUrl(
                "https://mediumseagreen-goat-237667.hostingersite.com/payment/success"
            )
        )
        assertTrue(
            PaymentService.isAllowedRedirectUrl(
                "https://calm-ed.com/payment/success"
            )
        )
    }

    @Test
    fun rejectsUntrustedDomains() {
        val urls = listOf(
            "https://other.hostingersite.com/payment",
            "https://calm-ed.org/payment",
            "https://calm-ed.net/payment",
            "https://calm-ed.edu/payment",
            "https://calmed-tics.com.example.org/payment",
            "https://other.calmed-tics.com/payment"
        )

        urls.forEach {
            assertFalse(
                PaymentService.isAllowedRedirectUrl(it),
                it
            )
        }
    }

    @Test
    fun rejectsInvalidOrUnsafeUrls() {
        val urls = listOf(
            "",
            "not-a-url",
            "http://calmed-tics.com/payment",
            "https://localhost/payment",
            "https://calmed-tics.com:8080/payment",
            "https://user@calmed-tics.com/payment",
            "calmed://apple"
        )

        urls.forEach {
            assertFalse(
                PaymentService.isAllowedRedirectUrl(it),
                it
            )
        }
    }
}
