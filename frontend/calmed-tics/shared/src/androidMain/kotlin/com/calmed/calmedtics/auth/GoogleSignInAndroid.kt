package com.calmed.calmedtics.auth

import android.app.Activity
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import calmedtics.shared.BuildConfig

private var activityProvider: (() -> Activity)? = null

fun setGoogleAuthActivityProvider(provider: () -> Activity) {
	activityProvider = provider
}

private fun extractGoogleIdToken(credential: Credential): String {
	return when (credential) {
		is CustomCredential -> {
			if (credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
				try {
					GoogleIdTokenCredential.createFrom(credential.data).idToken
				} catch (e: GoogleIdTokenParsingException) {
					throw IllegalStateException("Invalid Google ID token response", e)
				}
			} else {
				throw IllegalStateException("Unexpected credential type: ${credential.type}")
			}
		}
		else -> throw IllegalStateException("Unexpected credential class: ${credential::class.qualifiedName}")
	}
}

private suspend fun getCredential(
	activity: Activity,
	request: GetCredentialRequest
): GetCredentialResponse {
	val cm = CredentialManager.create(activity)
	return cm.getCredential(activity, request)
}

private suspend fun tryReturningUserFlow(activity: Activity): String {
	val googleIdOption = GetGoogleIdOption.Builder()
		.setServerClientId(BuildConfig.googleWebClientId)
		.setFilterByAuthorizedAccounts(true)
		.setAutoSelectEnabled(false)
		.build()

	val request = GetCredentialRequest.Builder()
		.addCredentialOption(googleIdOption)
		.build()

	val response = getCredential(activity, request)
	return extractGoogleIdToken(response.credential)
}

private suspend fun buttonInteractiveFlow(activity: Activity): String {
	val option = GetSignInWithGoogleOption.Builder(
		serverClientId = BuildConfig.googleWebClientId
	)
		.setNonce("calmed-${System.currentTimeMillis()}")
		.build()

	val request = GetCredentialRequest.Builder()
		.addCredentialOption(option)
		.build()

	val response = getCredential(activity, request)
	return extractGoogleIdToken(response.credential)
}

private val googleSignInLock = Mutex()

actual suspend fun getGoogleIdToken(): String = withContext(Dispatchers.Main.immediate) {
    val activity = activityProvider?.invoke()
        ?.takeUnless { it.isFinishing || it.isDestroyed }
        ?: error("No active Google Sign-In activity")
    if (!googleSignInLock.tryLock()) throw GoogleSignInHandled()
    try {
        requestGoogleToken(
            check = {
                try {
                    playServicesIssue(activity)
                } catch (_: RuntimeException) {
                    GoogleSignInIssue.FAILED
                }
            },
            returning = { tryReturningUserFlow(activity) },
            interactive = { buttonInteractiveFlow(activity) },
            show = { showGoogleSignInIssue(activity, it) }
        )
    } finally {
        googleSignInLock.unlock()
    }
}

internal suspend fun requestGoogleToken(
    check: () -> GoogleSignInIssue?,
    returning: suspend () -> String,
    interactive: suspend () -> String,
    show: (GoogleSignInIssue) -> Unit
): String {
    fun stop(issue: GoogleSignInIssue): Nothing {
        show(issue)
        throw GoogleSignInHandled()
    }
    check()?.let { stop(it) }
    val token = try {
        try {
            returning()
        } catch (_: NoCredentialException) {
            interactive()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: GetCredentialCancellationException) {
        throw GoogleSignInHandled()
    } catch (_: NoCredentialException) {
        stop(check() ?: GoogleSignInIssue.NO_ACCOUNT)
    } catch (_: GetCredentialProviderConfigurationException) {
        stop(check() ?: GoogleSignInIssue.PROVIDER)
    } catch (_: Exception) {
        stop(check() ?: GoogleSignInIssue.FAILED)
    }
    if (token.isBlank()) stop(GoogleSignInIssue.FAILED)
    return token
}
