package com.calmed.calmedtics.reminders

import com.calmed.calmedtics.settings.AppSettings
import com.calmed.calmedtics.settings.ReminderPreferences
import com.calmed.calmedtics.util.accessTokenSubject
import com.calmed.calmedtics.util.jwtDecode
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// A stored refresh token is only a local scheduling guard. It cannot authorize API access.
internal fun matchesReminderOwner(id: String?, refresh: String?, nowSeconds: Long): Boolean {
    if (id.isNullOrBlank() || refresh.isNullOrBlank()) return false
    return runCatching {
        val payload = jwtDecode(refresh) ?: return false
        if (accessTokenSubject(refresh) != id) return false
        val expiration = payload["exp"] ?: return true
        (expiration.jsonPrimitive.longOrNull ?: return false) > nowSeconds
    }.getOrDefault(false)
}

// Invalidate permission callbacks when the account, time or enabled flag changes.
internal class ReminderGeneration {
    private var value = 0L
    fun invalidate() { value++ }
    fun current(): Long = value
    fun accepts(ticket: Long, expected: String, prefs: ReminderPreferences): Boolean =
        ticket == value && expected == prefs.owner() && prefs.enabled(expected)
}

// Session transitions and platform scheduling are serialized on the UI thread.
class ReminderSession internal constructor(
    private val prefs: ReminderPreferences,
    private val manager: ReminderManager
) {
    constructor(settings: AppSettings, manager: ReminderManager) : this(settings.reminders, manager)

    internal fun signedOut() {
        try {
            prefs.deactivate()
        } finally {
            manager.disableMorningAndEvening()
        }
    }

    internal fun deleted(id: String) {
        try {
            if (prefs.owner() == id) signedOut()
        } finally {
            prefs.forget(id)
        }
    }

    internal fun signedIn(id: String?) {
        signedOut()
        if (id.isNullOrBlank()) return
        prefs.activate(id)
        if (prefs.enabled(id)) manager.enableMorningAndEvening()
    }

    internal fun startup(hasRefresh: Boolean) {
        if (!hasRefresh || prefs.owner() == null) signedOut()
        prefs.discardLegacy()
    }
}
