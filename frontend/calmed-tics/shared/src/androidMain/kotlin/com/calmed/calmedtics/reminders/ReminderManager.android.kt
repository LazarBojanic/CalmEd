package com.calmed.calmedtics.reminders

import android.content.Context
import calmedtics.shared.BuildConfig
import com.calmed.calmedtics.logging.AppLog
import com.calmed.calmedtics.logging.LogTags
import com.calmed.calmedtics.notifications.ReminderScheduler
import android.app.NotificationManager
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.calmed.calmedtics.notifications.NotificationChannels
import com.calmed.calmedtics.settings.AppSettings
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

class AndroidReminderManager(
    private val context: Context,
    private val appSettings: AppSettings,
) : ReminderManager {

    private val log = AppLog(LogTags.REMINDERS)

    override fun enableMorningAndEvening() {
        val prefs = appSettings.reminders
        val owner = prefs.owner() ?: return disableMorningAndEvening()
        if (!prefs.enabled(owner)) return disableMorningAndEvening()
        // Background receivers and login must never launch a permission dialog.
        if (!areNotificationsEnabled()) return disableMorningAndEvening()

        val morningTime = prefs.morning(owner).split(":")
        val eveningTime = prefs.evening(owner).split(":")

        val mHour = morningTime.getOrNull(0)?.toIntOrNull() ?: 9
        val mMin = morningTime.getOrNull(1)?.toIntOrNull() ?: 0
        val eHour = eveningTime.getOrNull(0)?.toIntOrNull() ?: 20
        val eMin = eveningTime.getOrNull(1)?.toIntOrNull() ?: 0

        if (BuildConfig.notificationDebug) {
            ReminderScheduler.scheduleTestReminders(
                owner = owner,
                context = context
            )
        } else {
            ReminderScheduler.scheduleMorningAndEvening(
                owner = owner,
                context = context,
                morningHour = mHour,
                morningMinute = mMin,
                eveningHour = eHour,
                eveningMinute = eMin
            )
        }
    }
    override fun areNotificationsEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled() && !channelBlocked()
    }

    private fun channelBlocked(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val service = context.getSystemService(NotificationManager::class.java)
        return service?.getNotificationChannel(NotificationChannels.REMINDERS_ID)?.importance ==
            NotificationManager.IMPORTANCE_NONE
    }

    override fun openNotificationSettings() {
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            NotificationManagerCompat.from(context).areNotificationsEnabled() && channelBlocked()
        ) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                putExtra(Settings.EXTRA_CHANNEL_ID, NotificationChannels.REMINDERS_ID)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            details
        }
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .recoverCatching { context.startActivity(details.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { log.warn("Cannot open notification settings") }
    }
    override fun disableMorningAndEvening() {
        ReminderScheduler.cancelMorningAndEvening(context)
    }
}
