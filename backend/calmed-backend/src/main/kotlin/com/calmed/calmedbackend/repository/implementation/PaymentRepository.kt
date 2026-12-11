package com.calmed.calmedbackend.repository.implementation

import com.calmed.calmedbackend.model.MapMode
import com.calmed.calmedbackend.model.raw.payment.Payment
import com.calmed.calmedbackend.model.raw.payment.PaymentEntity
import com.calmed.calmedbackend.model.raw.payment.PaymentTable
import com.calmed.calmedbackend.model.setFrom
import com.calmed.calmedbackend.model.toRaw
import com.calmed.calmedbackend.repository.specification.IPaymentRepository
import org.jetbrains.exposed.v1.core.eq
import java.util.*
import com.calmed.calmedbackend.model.raw.payment.PaymentProvider
import com.calmed.calmedbackend.model.raw.payment.PaymentStatus
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.core.or

class PaymentRepository : IPaymentRepository {
	override suspend fun findAll(): List<Payment> {
		return PaymentEntity.all().map { it.toRaw() }
	}
	override suspend fun findActiveStorePaymentsForSync(): List<Payment> {
		return PaymentEntity.find {
			(PaymentTable.status eq PaymentStatus.SUCCESSFUL) and
					(
							(
									(PaymentTable.provider eq PaymentProvider.GOOGLE) and
											PaymentTable.refundedAt.isNull()
									) or
									(PaymentTable.provider eq PaymentProvider.APPLE)
							)
		}.map { it.toRaw() }
	}
	override suspend fun findById(id: UUID): Payment? {
		return PaymentEntity.findById(id)?.toRaw()
	}

	override suspend fun findByUserId(userId: UUID): List<Payment> {
		return PaymentEntity.find { PaymentTable.userId eq userId }.map { it.toRaw() }
	}

	override suspend fun findByGoogleOrderId(googleOrderId: String): Payment? {
		return PaymentEntity.find { PaymentTable.googleOrderId eq googleOrderId }.firstOrNull()?.toRaw()
	}

	override suspend fun findByAppleTransactionId(
		appleTransactionId: String,
		environment: String
	): Payment? {
		return PaymentEntity.find {
			(PaymentTable.provider eq PaymentProvider.APPLE) and
					(PaymentTable.appleTransactionId eq appleTransactionId) and
					(PaymentTable.appleEnvironment eq environment)
		}.firstOrNull()?.toRaw()
	}

	override suspend fun findByAppleOriginalTransactionId(
		appleOriginalTransactionId: String,
		environment: String
	): Payment? {
		return PaymentEntity.find {
			(PaymentTable.provider eq PaymentProvider.APPLE) and
					(PaymentTable.appleOriginalTransactionId eq appleOriginalTransactionId) and
					(PaymentTable.appleEnvironment eq environment)
		}.firstOrNull()?.toRaw()
	}

	override suspend fun findByStripeCheckoutSessionId(stripeCheckoutSessionId: String): Payment? {
		return PaymentEntity.find { PaymentTable.stripeCheckoutSessionId eq stripeCheckoutSessionId }.firstOrNull()?.toRaw()
	}

	override suspend fun findByPayPalOrderId(paypalOrderId: String): Payment? {
		return PaymentEntity.find { PaymentTable.paypalOrderId eq paypalOrderId }.firstOrNull()?.toRaw()
	}

	override suspend fun create(payment: Payment): Payment? {
		return PaymentEntity.new(payment.id) {
			setFrom(payment, MapMode.CREATE)
		}.toRaw()
	}
	override suspend fun markGooglePurchaseRefunded(
		purchaseToken: String,
		refundedAt: java.time.Instant
	): Int {
		require(purchaseToken.isNotBlank())

		return PaymentTable.update({
			(PaymentTable.provider eq PaymentProvider.GOOGLE) and
					(PaymentTable.googlePurchaseToken eq purchaseToken) and
					PaymentTable.refundedAt.isNull()
		}) {
			it[PaymentTable.refundedAt] = refundedAt
			it[PaymentTable.updatedAt] = java.time.Instant.now()
		}
	}
	override suspend fun markApplePurchaseRefundReversed(
		originalTransactionId: String,
		environment: String
	): Int {
		require(originalTransactionId.isNotBlank())
		require(environment in setOf("Production", "Sandbox"))

		return PaymentTable.update({
			(PaymentTable.provider eq PaymentProvider.APPLE) and
					(PaymentTable.appleOriginalTransactionId eq
							originalTransactionId) and
					(PaymentTable.appleEnvironment eq environment) and
					(PaymentTable.status eq PaymentStatus.SUCCESSFUL) and
					PaymentTable.refundedAt.isNotNull()
		}) {
			it[PaymentTable.refundedAt] = null
			it[PaymentTable.updatedAt] = java.time.Instant.now()
		}
	}
	override suspend fun markApplePurchaseRefunded(
		originalTransactionId: String,
		environment: String,
		refundedAt: java.time.Instant
	): Int {
		require(originalTransactionId.isNotBlank())
		require(environment in setOf("Production", "Sandbox"))

		return PaymentTable.update({
			(PaymentTable.provider eq PaymentProvider.APPLE) and
					(PaymentTable.appleOriginalTransactionId eq originalTransactionId) and
					(PaymentTable.appleEnvironment eq environment) and
					PaymentTable.refundedAt.isNull()
		}) {
			it[PaymentTable.refundedAt] = refundedAt
			it[PaymentTable.updatedAt] = java.time.Instant.now()
		}
	}
	override suspend fun update(payment: Payment): Payment? {
		val e = PaymentEntity.findById(payment.id) ?: return null
		e.setFrom(payment, MapMode.UPDATE)
		return e.toRaw()
	}

	override suspend fun delete(id: UUID): Boolean {
		val e = PaymentEntity.findById(id) ?: return false
		e.delete()
		return true
	}

	override suspend fun deleteByUserId(userId: UUID): Boolean {
		val entities = PaymentEntity.find { PaymentTable.userId eq userId }
		var deleted = false
		for (e in entities) {
			e.delete()
			deleted = true
		}
		return deleted
	}
}
