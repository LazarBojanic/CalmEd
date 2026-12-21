package com.calmed.calmedtics.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ExerciseReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // Reject legacy alarms without an owner and stale deliveries after account changes.
        val owner = intent.getStringExtra("reminder_owner")?.takeIf { it.isNotBlank() } ?: return
        val id = intent.getIntExtra("id", -1)
        if (id !in listOf(4001, 4002, 4101, 4102)) return
        withReminderOwner(context, owner) { active, _ ->
            val title = intent.getStringExtra("title") ?: return@withReminderOwner
            val text = intent.getStringExtra("text") ?: return@withReminderOwner
            NotificationHelper.showNotification(context, id, title, text)
            val hour = intent.getIntExtra("hour", -1)
            val minute = intent.getIntExtra("minute", -1)
            if (id in 4001..4002 && hour in 0..23 && minute in 0..59) {
                ReminderScheduler.scheduleReminder(context, active, hour, minute, id, title, text)
            }
        }
    }
}
