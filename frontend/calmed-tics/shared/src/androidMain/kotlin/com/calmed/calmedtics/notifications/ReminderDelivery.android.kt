package com.calmed.calmedtics.notifications

import android.content.BroadcastReceiver
import android.content.Context
import com.calmed.calmedtics.di.provideSettings
import com.calmed.calmedtics.logging.AppLog
import com.calmed.calmedtics.logging.LogTags
import com.calmed.calmedtics.reminders.AndroidReminderManager
import com.calmed.calmedtics.reminders.ReminderManager
import com.calmed.calmedtics.reminders.matchesReminderOwner
import com.calmed.calmedtics.settings.AppSettings
import com.calmed.calmedtics.store.AndroidRefreshTokenStorage
import com.calmed.calmedtics.store.RefreshTokenStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

// Receivers can start before the first Activity and before the Koin graph exists.
internal fun BroadcastReceiver.withReminderOwner(
    context: Context,
    expected: String?,
    onReady: (String, ReminderManager) -> Unit
) {
    val result = goAsync()
    val app = context.applicationContext
    CoroutineScope(Dispatchers.Main.immediate).launch {
        try {
            val koin = GlobalContext.getOrNull()
            val settings = koin?.getOrNull<AppSettings>() ?: AppSettings(provideSettings(app))
            val prefs = settings.reminders
            val before = prefs.owner()
            if (expected != null && expected != before) return@launch
            if (before == null || !prefs.enabled(before)) {
                ReminderScheduler.cancelMorningAndEvening(app)
                return@launch
            }
            val storage = koin?.getOrNull<RefreshTokenStorage>() ?: AndroidRefreshTokenStorage(app)
            val matches = withContext(Dispatchers.IO) {
                matchesReminderOwner(before, storage.read(), System.currentTimeMillis() / 1000L)
            }
            // Logout or a switch may have occurred while reading the keystore.
            if (before != prefs.owner() || !prefs.enabled(before)) return@launch
            if (!matches) {
                ReminderScheduler.cancelMorningAndEvening(app)
                return@launch
            }
            val manager = koin?.getOrNull<ReminderManager>() ?: AndroidReminderManager(app, settings)
            if (!manager.areNotificationsEnabled()) {
                manager.disableMorningAndEvening()
                return@launch
            }
            onReady(before, manager)
        } catch (error: Exception) {
            AppLog(LogTags.REMINDERS).warn("Unable to verify reminder session", error)
        } finally {
            result?.finish()
        }
    }
}
