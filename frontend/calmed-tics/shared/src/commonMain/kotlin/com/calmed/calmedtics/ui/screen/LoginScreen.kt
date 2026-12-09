package com.calmed.calmedtics.ui.screen

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.calmed.calmedtics.ui.component.GoogleSignInButton
import com.calmed.calmedtics.ui.component.AppleSignInButton
import com.calmed.calmedtics.ui.component.PasswordTextField
import com.calmed.calmedtics.ui.component.AppButton
import com.calmed.calmedtics.ui.component.AuthScaffold
import com.calmed.calmedtics.ui.component.SecondaryButton
import com.calmed.calmedtics.ui.component.TextField
import com.calmed.calmedtics.settings.AppSettings
import com.calmed.calmedtics.viewmodel.AuthViewModel
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import com.calmed.calmedtics.auth.AppleAuthBridge
import com.calmed.calmedtics.auth.GoogleAuthBridge
import com.calmed.calmedtics.logging.AppLog
import com.calmed.calmedtics.logging.LogTags
import org.jetbrains.compose.resources.stringResource
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.create_account
import calmedtics.shared.generated.resources.email_label
import calmedtics.shared.generated.resources.forgot_password
import calmedtics.shared.generated.resources.logging_in
import calmedtics.shared.generated.resources.login_title
import calmedtics.shared.generated.resources.password_label
import calmedtics.shared.generated.resources.use_offline_mode
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp

private val log = AppLog(LogTags.AUTH)

@Composable
fun LoginScreen(
    onNavigateRegister: () -> Unit,
    onNavigateForgotPassword: () -> Unit,
    onNavigateOffline: () -> Unit,
    onLoginSuccess: () -> Unit,
    onGoogleSignIn: () -> Unit,
    onAppleSignIn: () -> Unit,
    viewModel: AuthViewModel = koinViewModel()
) {
    val scope = rememberCoroutineScope()
    var appleSigningIn by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val callback: (Result<String>) -> Unit = { result ->
            appleSigningIn = true

            scope.launch {
                var success = false

                try {
                    val identityToken = result.getOrNull()

                    if (!identityToken.isNullOrBlank()) {
                        log.debug("Apple callback received")

                        success = viewModel.loginWithApple(identityToken)

                        log.debug("Apple login result=$success")

                        if (success) onLoginSuccess()
                    } else {
                        AppleAuthBridge.clearNonce()
                        log.error("Apple Sign-In callback failed")
                        viewModel.reportAppleSignInFailure()
                    }
                } finally {
                    if (!success) {
                        appleSigningIn = false
                    }
                }
            }
        }

        AppleAuthBridge.onIdToken = callback

        onDispose {
            if (AppleAuthBridge.onIdToken === callback) {
                AppleAuthBridge.onIdToken = null
                AppleAuthBridge.clearNonce()
            }
        }
    }

    LaunchedEffect(Unit) {
        GoogleAuthBridge.onIdToken = { idToken ->
            if (idToken.isSuccess) {
                scope.launch {
                    val ok = viewModel.loginWithGoogle(idToken.getOrNull() ?: "")
                    if (ok) onLoginSuccess()
                }
            }
            GoogleAuthBridge.onIdToken = null
        }
    }

    val loading by viewModel.loading.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val error by viewModel.error.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val appSettings: AppSettings = koinInject()

    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    if (appleSigningIn) {
        AuthScaffold(title = stringResource(Res.string.login_title)) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                CircularProgressIndicator()

                Text(
                    text = stringResource(Res.string.logging_in),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        return
    }

    AuthScaffold(title = stringResource(Res.string.login_title)) {
            if (error != null) {
                Text(error!!, color = MaterialTheme.colorScheme.error)
            }

            TextField(
                value = email,
                onValueChange = { email = it },
                label = stringResource(Res.string.email_label),
                singleLine = true,
            )

            PasswordTextField(
                value = password,
                onValueChange = { password = it },
                label = stringResource(Res.string.password_label),
                singleLine = true,
                isError = false,
                supportingText = null,
            )

            AppButton(
                text = if (loading) stringResource(Res.string.logging_in) else stringResource(Res.string.login_title),
                onClick = {
                    scope.launch {
                        val success = viewModel.login(email, password)
                        if (success) {
                            onLoginSuccess()
                        }
                    }
                },
                enabled = !loading
            )

            SecondaryButton(
                text = stringResource(Res.string.create_account),
                onClick = onNavigateRegister,
                enabled = !loading
            )

            SecondaryButton(
                text = stringResource(Res.string.use_offline_mode),
                onClick = onNavigateOffline,
                enabled = !loading
            )

            GoogleSignInButton(
                onClick = onGoogleSignIn,
                enabled = !loading
            )
            AppleSignInButton(
                onClick = onAppleSignIn,
                enabled = !loading
            )

            TextButton(
                onClick = onNavigateForgotPassword,
                enabled = !loading,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(Res.string.forgot_password))
            }
    }

}
