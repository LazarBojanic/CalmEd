package com.calmed.calmedbackend

import com.calmed.calmedbackend.http.configureRateLimiting

import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.routing.paymentRoutes
import com.calmed.calmedbackend.service.specification.IPaymentService
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import org.junit.jupiter.api.Test

class GoogleRefundNotificationRouteTest {

    @Test
    fun `missing Google token stops refund processing`() = testApplication {
        val paymentService = mockk<IPaymentService>()
        coEvery {
            paymentService.authenticateGoogleNotification(null)
        } returns AppResult.Failure(
            HttpStatusCode.Unauthorized,
            "Invalid Google notification credentials"
        )

        application {
            install(Koin) {
                modules(module {
                    single<IPaymentService> { paymentService }
                })
            }

            // Ostale rute u paymentRoutes koriste ovaj imenovani provider.
            install(Authentication) {
                bearer("auth-jwt") {
                    authenticate { null }
                }
            }

            configureRateLimiting(null)
            routing { paymentRoutes() }
        }

        val response = client.post("/payment/google/notifications") {
            setBody("invalid-json")
        }

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        coVerify(exactly = 1) {
            paymentService.authenticateGoogleNotification(null)
        }
        coVerify(exactly = 0) {
            paymentService.processGoogleNotification(any())
        }
    }
}
