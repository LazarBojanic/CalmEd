package com.calmed.calmedtics.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.amount_label
import calmedtics.shared.generated.resources.payment_amount_unknown
import calmedtics.shared.generated.resources.pay_button_generic
import calmedtics.shared.generated.resources.restore_purchase
import calmedtics.shared.generated.resources.store_google_play
import calmedtics.shared.generated.resources.store_app_store
import com.calmed.calmedtics.getPlatform
import calmedtics.shared.generated.resources.logout
import calmedtics.shared.generated.resources.opening_payment
import calmedtics.shared.generated.resources.pay_button
import calmedtics.shared.generated.resources.payment_description
import calmedtics.shared.generated.resources.payment_heading
import calmedtics.shared.generated.resources.premium_access
import calmedtics.shared.generated.resources.processing
import calmedtics.shared.generated.resources.secure_payment
import com.calmed.calmedtics.theme.appBackgroundGradient
import com.calmed.calmedtics.ui.component.AppButton
import com.calmed.calmedtics.viewmodel.PaymentViewModel
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import calmedtics.shared.generated.resources.cancel
import calmedtics.shared.generated.resources.delete
import calmedtics.shared.generated.resources.delete_account
import calmedtics.shared.generated.resources.delete_account_message
import calmedtics.shared.generated.resources.delete_confirm_hint
import calmedtics.shared.generated.resources.delete_confirm_word
import calmedtics.shared.generated.resources.deleting
import calmedtics.shared.generated.resources.session_delete_account_failed
import com.calmed.calmedtics.viewmodel.SessionViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.material3.Surface

@Composable
fun PaymentScreen(
    onPaid: () -> Unit,
    onAccountDeleted: () -> Unit,
    sessionViewModel: SessionViewModel,
    onLogout: () -> Unit = {},
    viewModel: PaymentViewModel = koinViewModel()
) {
    val loading by viewModel.loading.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val error by viewModel.error.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val info by viewModel.info.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val priceLabel by viewModel.priceLabel.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val paid by viewModel.paid.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val purchaseBlocked by viewModel.purchaseBlocked
        .collectAsStateWithLifecycle(LocalLifecycleOwner.current)

    val platformName = remember { getPlatform().name }
    val isAndroid = remember { platformName.startsWith("Android", ignoreCase = true) }
    val storeName = stringResource(if (isAndroid) Res.string.store_google_play else Res.string.store_app_store)

    val fallbackAmount = stringResource(Res.string.payment_amount_unknown)
    val fallbackPay = stringResource(Res.string.pay_button_generic)
    val restoreLabel = stringResource(Res.string.restore_purchase)

    val scope = rememberCoroutineScope()
    var showDeleteDialog by remember { mutableStateOf(false) }
    var deleteConfirmText by remember { mutableStateOf("") }
    var isDeleting by remember { mutableStateOf(false) }
    var accountDeleted by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    val deleteFailedMessage = stringResource(Res.string.session_delete_account_failed)
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(
        lifecycleOwner,
        viewModel,
        showDeleteDialog,
        isDeleting,
        accountDeleted
    ) {
        if (showDeleteDialog || isDeleting || accountDeleted) {
            return@LaunchedEffect
        }

        lifecycleOwner.lifecycle.repeatOnLifecycle(
            Lifecycle.State.RESUMED
        ) {
            viewModel.refreshPurchases()

            while (isActive) {
                delay(30_000L)
                viewModel.retryPendingPurchases()
            }
        }
    }

    // An automatic purchase restore must not navigate away from the confirmation
    // dialog or navigate to the paid program after account deletion.
    LaunchedEffect(
        paid,
        loading,
        showDeleteDialog,
        isDeleting,
        accountDeleted
    ) {
        if (paid &&
            !loading &&
            !showDeleteDialog &&
            !isDeleting &&
            !accountDeleted
        ) {
            onPaid()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(appBackgroundGradient())
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(Res.string.payment_heading),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Text(
                text = stringResource(Res.string.payment_description, storeName),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = null)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            stringResource(Res.string.premium_access),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = priceLabel?.let { stringResource(Res.string.amount_label, it) }
                            ?: fallbackAmount,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Lock, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(Res.string.secure_payment, storeName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            AppButton(
                text = if (loading) {
                    stringResource(Res.string.processing)
                } else {
                    priceLabel?.let {
                        stringResource(Res.string.pay_button, it)
                    } ?: fallbackPay
                },
                enabled = !loading &&
                        !purchaseBlocked &&
                        !paid &&
                        !showDeleteDialog &&
                        !isDeleting &&
                        !accountDeleted,

                onClick = { viewModel.startNativePayment() }
            )

            AppButton(
                text = if (loading) {
                    stringResource(Res.string.processing)
                } else {
                    restoreLabel
                },
                enabled = !loading && !showDeleteDialog && !isDeleting && !accountDeleted,
                onClick = { viewModel.restorePurchase() }
            )

            AppButton(
                text = stringResource(Res.string.logout),
                enabled = !loading && !showDeleteDialog && !isDeleting && !accountDeleted,
                onClick = { onLogout() }
            )

            TextButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = !loading && !isDeleting && !accountDeleted,
                onClick = {
                    deleteConfirmText = ""
                    deleteError = null
                    showDeleteDialog = true
                }
            ) {
                Text(
                    text = stringResource(Res.string.delete_account),
                    color = MaterialTheme.colorScheme.error
                )
            }
            info?.let { infoText ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ) {
                    Text(
                        text = infoText,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            error?.let { errorText ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    }

    if (showDeleteDialog) {
        val confirmWord = stringResource(Res.string.delete_confirm_word)
        AlertDialog(
            onDismissRequest = {
                if (!isDeleting) {
                    showDeleteDialog = false
                    deleteError = null
                }
            },
            title = { Text(stringResource(Res.string.delete_account)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.delete_account_message))
                    TextField(
                        value = deleteConfirmText,
                        onValueChange = { deleteConfirmText = it },
                        label = { Text(stringResource(Res.string.delete_confirm_hint)) },
                        enabled = !isDeleting,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    deleteError?.let {
                        Text(
                            text = it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting && !accountDeleted && deleteConfirmText == confirmWord,
                    onClick = {
                        if (!isDeleting && !accountDeleted && deleteConfirmText == confirmWord) {
                            isDeleting = true
                            deleteError = null
                            scope.launch {
                                try {
                                    val ok = withContext(NonCancellable) {
                                        sessionViewModel.deleteAccount()
                                    }
                                    if (ok) {
                                        accountDeleted = true
                                        showDeleteDialog = false
                                        onAccountDeleted()
                                    } else {
                                        deleteError = sessionViewModel.error.value ?: deleteFailedMessage
                                    }
                                } finally {
                                    isDeleting = false
                                }
                            }
                        }
                    }
                ) {
                    Text(
                        text = stringResource(
                            if (isDeleting) Res.string.deleting else Res.string.delete
                        ),
                        color = if (isDeleting || deleteConfirmText != confirmWord)
                            MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        showDeleteDialog = false
                        deleteError = null
                    }
                ) {
                    Text(stringResource(Res.string.cancel))
                }
            }
        )
    }
}
