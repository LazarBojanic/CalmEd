package com.calmed.calmedtics.auth

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.calmed.calmedtics.shared.R
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

// AndroidX credentials-play-services-auth provider floor, not a marketing version.
// Recheck when updating AndroidX Credentials. The higher PRE_U threshold in AndroidX
// selects an alternative flow, not the minimum for all sign-ins.
// https://android.googlesource.com/platform/frameworks/support/+/79173042418987358d880570628ea5007ab90958/credentials/credentials-play-services-auth/src/main/java/androidx/credentials/playservices/CredentialProviderPlayServicesImpl.kt
internal const val CREDENTIALS_GMS_MIN = 230815045

internal enum class GoogleSignInIssue {
    UPDATE, INSTALL, ENABLE, UPDATING, INVALID, PROVIDER, NO_ACCOUNT, FAILED
}

internal fun resolvePlayServices(
    clientCheck: () -> Int,
    providerCheck: (Int) -> Int
): GoogleSignInIssue? {
    val client = clientCheck()
    val result = if (client == ConnectionResult.SUCCESS) providerCheck(CREDENTIALS_GMS_MIN) else client
    return when (result) {
        ConnectionResult.SUCCESS -> null
        ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED -> GoogleSignInIssue.UPDATE
        ConnectionResult.SERVICE_MISSING -> GoogleSignInIssue.INSTALL
        ConnectionResult.SERVICE_DISABLED -> GoogleSignInIssue.ENABLE
        ConnectionResult.SERVICE_UPDATING -> GoogleSignInIssue.UPDATING
        ConnectionResult.SERVICE_INVALID -> GoogleSignInIssue.INVALID
        else -> GoogleSignInIssue.FAILED
    }
}

internal fun playServicesIssue(activity: Activity): GoogleSignInIssue? {
    val api = GoogleApiAvailability.getInstance()
    return resolvePlayServices(
        clientCheck = { api.isGooglePlayServicesAvailable(activity) },
        providerCheck = { minimum -> api.isGooglePlayServicesAvailable(activity, minimum) }
    )
}

private const val GMS = "com.google.android.gms"

private fun Activity.openIfAvailable(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

private fun Activity.openRemedy(issue: GoogleSignInIssue) {
    val opened = if (issue == GoogleSignInIssue.ENABLE) {
        openIfAvailable(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$GMS"))) ||
            openIfAvailable(Intent(Settings.ACTION_APPLICATION_SETTINGS))
    } else {
        openIfAvailable(
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$GMS"))
                .setPackage("com.android.vending")
        ) || openIfAvailable(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$GMS"))
        )
    }
    if (!opened) Toast.makeText(this, R.string.calmed_gms_open_failed, Toast.LENGTH_LONG).show()
}

internal fun showGoogleSignInIssue(activity: Activity, issue: GoogleSignInIssue) {
    if (activity.isFinishing || activity.isDestroyed) return
    val message = when (issue) {
        GoogleSignInIssue.UPDATE -> R.string.calmed_gms_update_needed
        GoogleSignInIssue.INSTALL -> R.string.calmed_gms_missing
        GoogleSignInIssue.ENABLE -> R.string.calmed_gms_disabled
        GoogleSignInIssue.UPDATING -> R.string.calmed_gms_updating
        GoogleSignInIssue.INVALID -> R.string.calmed_gms_invalid
        GoogleSignInIssue.PROVIDER -> R.string.calmed_gms_provider
        GoogleSignInIssue.NO_ACCOUNT -> R.string.calmed_google_account_missing
        GoogleSignInIssue.FAILED -> R.string.calmed_google_sign_in_failed
    }
    val action = when (issue) {
        GoogleSignInIssue.UPDATE -> R.string.calmed_gms_update
        GoogleSignInIssue.INSTALL -> R.string.calmed_gms_install
        GoogleSignInIssue.ENABLE -> R.string.calmed_gms_settings
        GoogleSignInIssue.PROVIDER -> R.string.calmed_gms_check
        else -> null
    }
    val dialog = AlertDialog.Builder(activity)
        .setTitle(R.string.calmed_google_title)
        .setMessage(message)
    if (action != null) {
        dialog.setPositiveButton(action) { _, _ -> activity.openRemedy(issue) }
        dialog.setNegativeButton(android.R.string.cancel, null)
    } else {
        dialog.setPositiveButton(android.R.string.ok, null)
    }
    dialog.show()
}
