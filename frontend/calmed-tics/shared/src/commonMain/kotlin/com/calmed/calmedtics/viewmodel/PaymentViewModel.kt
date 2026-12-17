package com.calmed.calmedtics.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.billing_purchase_cancelled
import calmedtics.shared.generated.resources.billing_purchase_pending
import calmedtics.shared.generated.resources.billing_restore_failed
import calmedtics.shared.generated.resources.billing_verification_retry
import calmedtics.shared.generated.resources.billing_already_owned
import calmedtics.shared.generated.resources.billing_purchase_failed
import calmedtics.shared.generated.resources.billing_verification_rejected
import calmedtics.shared.generated.resources.nothing_to_restore
import calmedtics.shared.generated.resources.purchase_linked_to_other_account
import com.calmed.calmedtics.billing.BillingProducts
import com.calmed.calmedtics.billing.BillingService
import com.calmed.calmedtics.billing.PurchaseResult
import com.calmed.calmedtics.billing.obfuscateAccountId
import com.calmed.calmedtics.http.IAppApi
import com.calmed.calmedtics.http.PaymentVerificationHttpException
import com.calmed.calmedtics.model.dto.request.VerifyAppleReceiptDto
import com.calmed.calmedtics.model.dto.request.VerifyGoogleReceiptDto
import com.calmed.calmedtics.model.raw.PaymentProvider
import com.calmed.calmedtics.repository.SessionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.getString
import calmedtics.shared.generated.resources.billing_purchase_uncertain

class PaymentViewModel(
	private val api: IAppApi,
	private val billingService: BillingService,
	private val sessionRepository: SessionRepository
) : ViewModel() {

	private val _loading = MutableStateFlow(false)
	val loading: StateFlow<Boolean> = _loading.asStateFlow()

	private val _error = MutableStateFlow<String?>(null)
	val error: StateFlow<String?> = _error.asStateFlow()

	private val _info = MutableStateFlow<String?>(null)
	val info: StateFlow<String?> = _info.asStateFlow()

	private val _priceLabel = MutableStateFlow<String?>(null)
	val priceLabel: StateFlow<String?> = _priceLabel.asStateFlow()

	private val _paid = MutableStateFlow(false)
	val paid: StateFlow<Boolean> = _paid.asStateFlow()

	private val _purchaseBlocked = MutableStateFlow(false)
	val purchaseBlocked: StateFlow<Boolean> =
		_purchaseBlocked.asStateFlow()

	private val operationMutex = Mutex()

	private enum class PurchaseOrigin {
		NEW_PURCHASE,
		AUTO_RESTORE,
		MANUAL_RESTORE
	}

	private data class VerificationKey(
		val userId: String,
		val provider: PaymentProvider,
		val token: String
	)

	private data class RetryItem(
		val result: PurchaseResult.Success,
		val origin: PurchaseOrigin
	)

	private val pendingVerifications =
		mutableMapOf<VerificationKey, RetryItem>()

	private val rejectedVerifications =
		mutableSetOf<VerificationKey>()

	private val completedVerifications =
		mutableSetOf<VerificationKey>()

	private var storePending = false
	private var restoreFailed = true
	private var boundUserId: String? = null

	init {
		viewModelScope.launch {

			billingService.purchaseResults.collect { result ->

				operationMutex.withLock {

					executeOperation(
						PurchaseOrigin.AUTO_RESTORE
					) { userId, _ ->

						processResults(
							results = listOf(result),
							userId = userId,
							origin = PurchaseOrigin.AUTO_RESTORE
						)
					}
				}
			}
		}

		refreshPurchases()
	}

	fun startNativePayment() {

		if (_purchaseBlocked.value || _paid.value) {
			return
		}

		launchOperation(PurchaseOrigin.NEW_PURCHASE) { userId, email ->

			if (_purchaseBlocked.value || _paid.value) {
				return@launchOperation false
			}

			val accountId = email
				?.takeIf { it.isNotBlank() }
				?.let { obfuscateAccountId(it) }

			val results = billingService.purchase(
				productId = BillingProducts.APP_ACCESS,
				obfuscatedAccountId = accountId,
				appAccountId = userId
			)

			if (results.any { it is PurchaseResult.AlreadyOwned }) {

				_info.value =
					getString(Res.string.billing_already_owned)

				restoreAndVerify(
					userId = userId,
					origin = PurchaseOrigin.NEW_PURCHASE,
					manual = false
				)

			} else {

				processResults(
					results = results,
					userId = userId,
					origin = PurchaseOrigin.NEW_PURCHASE
				)
			}
		}
	}

	fun restorePurchase() {

		launchOperation(PurchaseOrigin.MANUAL_RESTORE) { userId, _ ->

			restoreAndVerify(
				userId = userId,
				origin = PurchaseOrigin.MANUAL_RESTORE,
				manual = true
			)
		}
	}

	fun refreshPurchases() {

		if (_paid.value) {
			return
		}

		launchOperation(PurchaseOrigin.AUTO_RESTORE) { userId, _ ->

			val confirmed = restoreAndVerify(
				userId = userId,
				origin = PurchaseOrigin.AUTO_RESTORE,
				manual = false
			)

			if (!confirmed && _priceLabel.value == null) {
				try {
					_priceLabel.value =
						billingService.productPrice(
							BillingProducts.APP_ACCESS
						)
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
					// Price can be loaded on a later refresh.
				}
			}

			confirmed
		}
	}

	fun retryPendingPurchases() {

		if (!_paid.value &&
			(_purchaseBlocked.value || restoreFailed)
		) {
			refreshPurchases()
		}
	}

	private fun launchOperation(
		origin: PurchaseOrigin,
		action: suspend (String, String?) -> Boolean
	) {

		viewModelScope.launch {

			if (!operationMutex.tryLock()) {
				return@launch
			}

			try {
				executeOperation(origin, action)
			} finally {
				operationMutex.unlock()
			}
		}
	}

	private suspend fun executeOperation(
		origin: PurchaseOrigin,
		action: suspend (String, String?) -> Boolean
	) {

		if (_paid.value) {
			return
		}

		_loading.value = true

		try {
			val user = sessionRepository.user.first()
				?: return

			if (boundUserId == null) {
				boundUserId = user.id
			}

			if (boundUserId != user.id) {
				return
			}

			if (origin != PurchaseOrigin.AUTO_RESTORE) {
				_error.value = null
				_info.value = null
			}

			val confirmed = action(user.id, user.email)

			if (confirmed && isCurrentUser(user.id)) {
				_error.value = null
				_info.value = null
				_paid.value = true
			}

		} catch (e: CancellationException) {
			throw e

		} catch (_: Exception) {

			when (origin) {

				PurchaseOrigin.NEW_PURCHASE -> {
					_error.value = getString(
						Res.string.billing_purchase_failed
					)
					restoreFailed = true
				}

				PurchaseOrigin.MANUAL_RESTORE -> {
					_error.value = getString(
						Res.string.billing_restore_failed
					)
					restoreFailed = true
				}

				PurchaseOrigin.AUTO_RESTORE -> {
					restoreFailed = true
				}
			}

		} finally {

			updatePurchaseBlocked()

			_loading.value = false
		}
	}

	private suspend fun restoreAndVerify(
		userId: String,
		origin: PurchaseOrigin,
		manual: Boolean
	): Boolean {

		val restored = try {

			billingService.restoreForVerification(
				manual = manual
			)

		} catch (e: CancellationException) {
			throw e

		} catch (_: Exception) {

			listOf(PurchaseResult.RestoreFailed)
		}

		if (restored.any { it is PurchaseResult.Busy }) {
			restoreFailed = true
			return false
		}

		val restoreSuccessful = restored.isNotEmpty() &&
				restored.all {
					it is PurchaseResult.Success ||
							it is PurchaseResult.Pending ||
							it is PurchaseResult.NothingToRestore
				}

		restoreFailed = !restoreSuccessful

		val wasPending = storePending

		if (restored.any { it is PurchaseResult.Pending }) {
			storePending = true

		} else if (
			restoreSuccessful &&
			(
					manual ||
							billingService.reportsPendingPurchases ||
							restored.any { it is PurchaseResult.Success }
					)
		) {
			storePending = false

			if (wasPending && pendingVerifications.isEmpty()) {
				_info.value = null
			}
		}

		val queued = pendingVerifications
			.filterKeys { it.userId == userId }
			.values
			.map { it.result }

		return processResults(
			results = queued + restored,
			userId = userId,
			origin = origin
		)
	}

	private suspend fun processResults(
		results: List<PurchaseResult>,
		userId: String,
		origin: PurchaseOrigin
	): Boolean {

		val hadPendingVerifications = pendingVerifications.isNotEmpty()
		var confirmed = false

		val seen = mutableSetOf<VerificationKey>()

		for (result in results) {

			if (!isCurrentUser(userId)) {
				return false
			}

			if (result is PurchaseResult.Success) {

				val key = verificationKey(result, userId)

				if (key != null && !seen.add(key)) {
					continue
				}

				if (verifyPurchase(result, userId, origin)) {
					confirmed = true
				}
			}
		}

		if (confirmed) {
			storePending = false
			return true
		}

		if (hadPendingVerifications && pendingVerifications.isEmpty()) {
			_info.value = if (storePending) {
				getString(Res.string.billing_purchase_pending)
			} else {
				null
			}
		}

		for (result in results) {

			when (result) {

				is PurchaseResult.Success -> Unit

				is PurchaseResult.Pending -> {
					storePending = true

					_info.value = getString(
						Res.string.billing_purchase_pending
					)
				}

				is PurchaseResult.Cancelled -> {
					if (origin != PurchaseOrigin.AUTO_RESTORE) {
						_info.value = getString(
							Res.string.billing_purchase_cancelled
						)
					}
				}

				is PurchaseResult.Failure -> {
					if (origin != PurchaseOrigin.AUTO_RESTORE) {
						_error.value = getString(
							Res.string.billing_purchase_failed
						)
					}
				}

				is PurchaseResult.RestoreFailed -> {
					restoreFailed = true

					if (origin != PurchaseOrigin.AUTO_RESTORE) {
						_error.value = getString(
							Res.string.billing_restore_failed
						)
					}
				}

				is PurchaseResult.NothingToRestore -> {
					if (origin == PurchaseOrigin.MANUAL_RESTORE &&
						pendingVerifications.isEmpty() &&
						!storePending &&
						results.none { it is PurchaseResult.Success }
					) {
						_info.value = getString(
							Res.string.nothing_to_restore
						)
					}
				}
				is PurchaseResult.Uncertain -> {
					storePending = true
					restoreFailed = true

					_info.value = getString(
						Res.string.billing_purchase_uncertain
					)
				}

				is PurchaseResult.AlreadyOwned -> {
					restoreFailed = true
				}

				is PurchaseResult.Busy -> Unit
			}
		}

		if (pendingVerifications.isNotEmpty()) {
			_info.value = getString(
				Res.string.billing_verification_retry
			)
		}

		return false
	}

	private fun verificationKey(
		result: PurchaseResult.Success,
		userId: String
	): VerificationKey? {

		val token = when (result.paymentProvider) {

			PaymentProvider.APPLE ->
				result.appleTransactionId

			PaymentProvider.GOOGLE ->
				result.googlePurchaseToken

			else -> null
		}

		if (token.isNullOrBlank()) {
			return null
		}

		return VerificationKey(
			userId = userId,
			provider = result.paymentProvider,
			token = token
		)
	}

	private suspend fun verifyPurchase(
		result: PurchaseResult.Success,
		userId: String,
		origin: PurchaseOrigin
	): Boolean {
		val purchaseAccountId = result.appAccountId

		if (
			purchaseAccountId != null &&
			!purchaseAccountId.equals(userId, ignoreCase = true)
		) {
			if (origin != PurchaseOrigin.AUTO_RESTORE) {
				_error.value = getString(
					Res.string.purchase_linked_to_other_account
				)
			}

			return false
		}
		val key = verificationKey(result, userId)

		if (key == null) {

			if (origin != PurchaseOrigin.AUTO_RESTORE) {
				_error.value = getString(
					Res.string.billing_verification_rejected
				)
			}

			return false
		}

		val effectiveOrigin =
			if (origin == PurchaseOrigin.MANUAL_RESTORE) {
				origin
			} else {
				pendingVerifications[key]?.origin ?: origin
			}

		if (key in completedVerifications) {
			return true
		}

		if (origin == PurchaseOrigin.AUTO_RESTORE &&
			key in rejectedVerifications
		) {
			return false
		}

		if (!isCurrentUser(userId)) {
			return false
		}

		try {

			val verification = when (result.paymentProvider) {

				PaymentProvider.APPLE -> {
					api.verifyApplePurchase(
						dto = VerifyAppleReceiptDto(
							transactionId = key.token,
							productId = result.productId
						),
						expectedUserId = userId
					)
				}

				PaymentProvider.GOOGLE -> {
					api.verifyGooglePurchase(
						dto = VerifyGoogleReceiptDto(
							orderId = result.googleOrderId ?: "",
							productId = result.productId,
							purchaseToken = key.token,
							purchaseData = result.purchaseData ?: "",
							signature = result.signature ?: ""
						),
						expectedUserId = userId
					)
				}

				else -> return false
			}

			if (!verification.hasAccess) {

				pendingVerifications.remove(key)
				rejectedVerifications.add(key)

				if (effectiveOrigin != PurchaseOrigin.AUTO_RESTORE) {
					_error.value = getString(
						Res.string.billing_verification_rejected
					)
				}

				return false
			}

			if (!isCurrentUser(userId)) {
				return false
			}

			billingService.completePurchase(key.token)

			pendingVerifications.remove(key)
			rejectedVerifications.remove(key)
			completedVerifications.add(key)

			return isCurrentUser(userId)

		} catch (e: CancellationException) {

			throw e

		} catch (e: PaymentVerificationHttpException) {

			if (e.retryable) {

				pendingVerifications[key] = RetryItem(
					result,
					effectiveOrigin
				)

			} else {

				pendingVerifications.remove(key)
				rejectedVerifications.add(key)

				if (effectiveOrigin != PurchaseOrigin.AUTO_RESTORE) {

					_error.value = getString(
						if (e.accountConflict) {
							Res.string.purchase_linked_to_other_account
						} else {
							Res.string.billing_verification_rejected
						}
					)
				}
			}

			return false

		} catch (_: Exception) {

			pendingVerifications[key] = RetryItem(
				result,
				effectiveOrigin
			)

			return false
		}
	}

	private suspend fun isCurrentUser(
		expectedUserId: String
	): Boolean {

		return sessionRepository.user.first()?.id ==
				expectedUserId
	}

	private fun updatePurchaseBlocked() {

		_purchaseBlocked.value =
			storePending || pendingVerifications.isNotEmpty()
	}
}