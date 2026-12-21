package com.calmed.calmedtics.settings

internal class ReminderPreferences(private val store: PrivateAppPreferences) {
    private companion object {
        const val ENABLED = "reminders_enabled"
        const val MORNING = "morning_reminder_time"
        const val EVENING = "evening_reminder_time"
        const val OWNER = "reminder_session_owner"
    }

    // No fallback to unowned preferences, even for the first login after an upgrade.
    fun owner(): String? = store.getString(OWNER, "").takeIf { it.isNotBlank() }

    fun activate(id: String) {
        require(id.isNotBlank())
        store.putString(OWNER, id)
    }

    fun deactivate() = store.remove(OWNER)

    fun enabled(id: String?): Boolean =
        !id.isNullOrBlank() && store.getBoolean("$ENABLED:$id", false)

    fun morning(id: String?): String =
        if (id.isNullOrBlank()) "08:00" else store.getString("$MORNING:$id", "08:00")

    fun evening(id: String?): String =
        if (id.isNullOrBlank()) "17:00" else store.getString("$EVENING:$id", "17:00")

    fun setEnabled(id: String?, value: Boolean) {
        if (!id.isNullOrBlank() && id == owner()) store.putBoolean("$ENABLED:$id", value)
    }

    fun setMorning(id: String?, value: String) {
        if (!id.isNullOrBlank() && id == owner()) store.putString("$MORNING:$id", value)
    }

    fun setEvening(id: String?, value: String) {
        if (!id.isNullOrBlank() && id == owner()) store.putString("$EVENING:$id", value)
    }

    fun forget(id: String) {
        require(id.isNotBlank())
        if (owner() == id) deactivate()
        for (key in listOf(ENABLED, MORNING, EVENING)) store.remove("$key:$id")
    }

    fun discardLegacy() {
        for (key in listOf(ENABLED, MORNING, EVENING)) store.remove(key)
    }
}
