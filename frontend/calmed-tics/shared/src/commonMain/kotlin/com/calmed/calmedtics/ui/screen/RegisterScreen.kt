package com.calmed.calmedtics.ui.screen

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import calmedtics.shared.generated.resources.*
import com.calmed.calmedtics.ui.component.*
import com.calmed.calmedtics.util.isValidEmail
import com.calmed.calmedtics.util.validatePassword
import com.calmed.calmedtics.util.PasswordValidationError
import com.calmed.calmedtics.viewmodel.AuthViewModel
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import com.calmed.calmedtics.auth.AppleAuthBridge

@Composable
fun RegisterScreen(
	onNavigateLogin: () -> Unit,
	onRegisterSuccess: () -> Unit,
	onAppleLoginSuccess: () -> Unit,
	onGoogleSignIn: () -> Unit,
	onAppleSignIn: () -> Unit,
	viewModel: AuthViewModel = koinViewModel()
) {
	val scope = rememberCoroutineScope()
	DisposableEffect(Unit) {
		val callback: (Result<String>) -> Unit = { result ->

			scope.launch {
				val identityToken = result.getOrNull()

				if (!identityToken.isNullOrBlank()) {
					val success = viewModel.loginWithApple(identityToken)

					if (success) {
						onAppleLoginSuccess()
					}
				} else {
					AppleAuthBridge.clearNonce()
					viewModel.reportAppleSignInFailure()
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
	val loading by viewModel.loading.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
	val error by viewModel.error.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
	val info by viewModel.info.collectAsStateWithLifecycle(LocalLifecycleOwner.current)

	var email by remember { mutableStateOf("") }
	var username by remember { mutableStateOf("") }
	var password by remember { mutableStateOf("") }
	var confirmPassword by remember { mutableStateOf("") }

	var emailError by remember { mutableStateOf(false) }
	var passwordError by remember { mutableStateOf<PasswordValidationError?>(null) }

	AuthScaffold(
		title = stringResource(Res.string.register_title),
		onBack = onNavigateLogin,
	) {
		if (error != null) {
			Text(
				error!!,
				color = MaterialTheme.colorScheme.error
			)
		}

		if (info != null) {
			Text(
				info!!,
				color = MaterialTheme.colorScheme.primary
			)
		}

		TextField(
			value = email,
			onValueChange = {
				email = it
				emailError = false
			},
			label = stringResource(Res.string.email_label),
			singleLine = true,
			isError = emailError,
			modifier = Modifier.onFocusChanged { focusState ->
				if (!focusState.isFocused) {
					emailError = email.isNotBlank() && !isValidEmail(email)
				}
			}
		)

		if (emailError) {
			Text(
				text = stringResource(Res.string.invalid_email_message),
				color = MaterialTheme.colorScheme.error
			)
		}

		TextField(
			value = username,
			onValueChange = { username = it },
			label = stringResource(Res.string.username),
			singleLine = true,
		)

		PasswordTextField(
			value = password,
			onValueChange = {
				password = it
				passwordError = null
			},
			label = stringResource(Res.string.password_label),
			singleLine = true,
			modifier = Modifier.onFocusChanged { focusState ->
				if (!focusState.isFocused && password.isNotBlank()) {
					passwordError = validatePassword(password, confirmPassword)
				}
			}
		)

		PasswordTextField(
			value = confirmPassword,
			onValueChange = {
				confirmPassword = it
				passwordError = null
			},
			label = stringResource(Res.string.confirm_password),
			singleLine = true,
			modifier = Modifier.onFocusChanged { focusState ->
				if (!focusState.isFocused && confirmPassword.isNotBlank()) {
					passwordError = validatePassword(password, confirmPassword)
				}
			}
		)

		if (passwordError != null) {
			Text(
				text = passwordErrorMessage(passwordError!!),
				color = MaterialTheme.colorScheme.error
			)
		}

		AppButton(
			text = if (loading) {
				stringResource(Res.string.creating)
			} else {
				stringResource(Res.string.register_title)
			},
			onClick = {
				if (!isValidEmail(email)) {
					emailError = true
					return@AppButton
				}

				val pwError = validatePassword(password, confirmPassword)
				if (pwError != null) {
					passwordError = pwError
					return@AppButton
				}

				scope.launch {
					val success = viewModel.register(
						email,
						username,
						password,
						confirmPassword
					)

					if (success) {
						onRegisterSuccess()
					}
				}
			},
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
	}
}

@Composable
private fun passwordErrorMessage(error: PasswordValidationError): String {
	return stringResource(
		when (error) {
			PasswordValidationError.TOO_SHORT -> Res.string.password_min_length
			PasswordValidationError.MISSING_UPPERCASE -> Res.string.password_uppercase
			PasswordValidationError.MISSING_LOWERCASE -> Res.string.password_lowercase
			PasswordValidationError.MISSING_DIGIT -> Res.string.password_digit
			PasswordValidationError.MISMATCH -> Res.string.passwords_do_not_match
		}
	)
}

