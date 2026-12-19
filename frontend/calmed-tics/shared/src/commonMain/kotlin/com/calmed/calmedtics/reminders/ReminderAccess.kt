package com.calmed.calmedtics.reminders

import androidx.compose.runtime.Composable
import com.calmed.calmedtics.settings.ReminderPreferences

@Composable
internal expect fun rememberReminderPermissionRequest(onResult: () -> Unit): () -> Unit

internal enum class ReminderAccess { Off, Blocked, Active }

// The account stores the user's choice. Only the system can grant delivery access.
internal class ReminderAccessController(
    private val user: String?,
    private val prefs: ReminderPreferences,
    private val manager: ReminderManager
) {
    private var last: ReminderAccess? = null

    fun update(allowed: Boolean, requested: Boolean? = null): ReminderAccess {
        if (user == null || user != prefs.owner()) return ReminderAccess.Off
        if (requested != null) prefs.setEnabled(user, requested)
        val next = when {
            !prefs.enabled(user) -> ReminderAccess.Off
            !allowed -> ReminderAccess.Blocked
            else -> ReminderAccess.Active
        }
        if (next != last) {
            when (next) {
                ReminderAccess.Active -> manager.enableMorningAndEvening()
                ReminderAccess.Blocked -> manager.disableMorningAndEvening()
                ReminderAccess.Off -> if (last != null) manager.disableMorningAndEvening()
            }
        }
        last = next
        return next
    }
}
