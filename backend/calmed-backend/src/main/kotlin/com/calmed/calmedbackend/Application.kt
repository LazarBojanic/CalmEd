package com.calmed.calmedbackend

import com.calmed.calmedbackend.auth.configureSecurity
import com.calmed.calmedbackend.auth.apple.AppleAuthNonceService
import com.calmed.calmedbackend.database.configureDatabase
import com.calmed.calmedbackend.di.configureFrameworks
import com.calmed.calmedbackend.error.configureStatusPages
import com.calmed.calmedbackend.http.configureHTTP
import com.calmed.calmedbackend.requestvalidation.configureRequestValidation
import com.calmed.calmedbackend.routing.configureRouting
import com.calmed.calmedbackend.routing.configureStaticRouting
import com.calmed.calmedbackend.util.configureMonitoring
import com.calmed.calmedbackend.util.configureSerialization
import io.ktor.server.application.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.ktor.ext.inject
import com.calmed.calmedbackend.service.specification.IPaymentService

fun main(args: Array<String>) {
	io.ktor.server.netty.EngineMain.main(args)
}

suspend fun Application.module() {
	configureFrameworks()
	configureHTTP()
	configureSecurity()
	configureSerialization()
	configureMonitoring()
	configureDatabase()
	configureRequestValidation()
	configureRouting()
	configureStaticRouting()
	configureStatusPages()
	configureAppleNonceCleanup()
	configurePurchaseRefundSync()
}

private fun Application.configureAppleNonceCleanup() {
	val nonceService by inject<AppleAuthNonceService>()

	val logger = log

	launch(Dispatchers.IO) {
		while (isActive) {
			try {
				val deleted = nonceService.cleanupExpired()

				if (deleted > 0) {
					logger.info(
						"Apple nonce cleanup: removed $deleted expired records"
					)
				}

			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				logger.error("Apple nonce cleanup failed", e)
			}

			delay(60 * 60 * 1000L)
		}
	}
}
private fun Application.configurePurchaseRefundSync() {
	val paymentService by inject<IPaymentService>()
	val logger = log

	val enabled = environment.config
		.propertyOrNull("payment.refund_sync_enabled")
		?.getString()
		?.toBooleanStrictOrNull() ?: false

	if (!enabled) {
		logger.info("Store refund synchronization is disabled")
		return
	}

	launch(Dispatchers.IO) {
		while (isActive) {
			try {
				paymentService.syncStoreRefunds()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				logger.error("Store refund synchronization failed", e)
			}

			delay(6 * 60 * 60 * 1000L)
		}
	}
}