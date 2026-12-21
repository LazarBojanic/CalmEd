package com.calmed.calmedtics.reminders

import com.calmed.calmedtics.settings.PrivateAppPreferences
import com.calmed.calmedtics.settings.ReminderPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReminderSessionTest {
    private class Memory : PrivateAppPreferences {
        val data = mutableMapOf<String, String>()
        override fun getBoolean(key: String, defaultValue: Boolean) =
            data[key]?.toBooleanStrict() ?: defaultValue
        override fun getString(key: String, defaultValue: String) = data[key] ?: defaultValue
        override fun putBoolean(key: String, value: Boolean) { data[key] = value.toString() }
        override fun putString(key: String, value: String) { data[key] = value }
        override fun remove(key: String) { data.remove(key) }
    }

    private val memory = Memory()
    private val prefs = ReminderPreferences(memory)
    private val calls = mutableListOf<String>()
    private val session = ReminderSession(prefs, object : ReminderManager {
        override fun enableMorningAndEvening() {
            val id = prefs.owner()
            calls.add("schedule:$id:" + prefs.morning(id) + "/" + prefs.evening(id))
        }
        override fun disableMorningAndEvening() { calls.add("cancel") }
    })

    private fun prepareA() {
        session.signedIn("A")
        prefs.setEnabled("A", true)
        prefs.setMorning("A", "07:10")
        prefs.setEvening("A", "21:30")
        calls.clear()
    }

    @Test fun logoutRetainsTimesAndLoginRestoresWithoutProfile() {
        prepareA()
        session.signedOut()
        assertEquals(listOf("cancel"), calls)
        assertNull(prefs.owner())
        assertTrue(prefs.enabled("A"))
        session.signedIn("A")
        assertEquals("schedule:A:07:10/21:30", calls.last())
    }

    @Test fun accountSwitchRejectsStaleProfileWrites() {
        prepareA()
        session.signedIn("B")
        assertEquals(listOf("cancel"), calls)
        assertFalse(prefs.enabled("B"))
        assertEquals("08:00", prefs.morning("B"))
        assertEquals("17:00", prefs.evening("B"))
        prefs.setMorning("A", "01:11")
        prefs.setEnabled("A", false)
        prefs.setMorning("B", "09:55")
        prefs.setEvening("B", "22:00")
        prefs.setEnabled("B", true)
        session.signedIn("A")
        assertEquals("schedule:A:07:10/21:30", calls.last())
        session.signedIn("B")
        assertEquals("schedule:B:09:55/22:00", calls.last())
    }

    @Test fun deletionClearsOnlyDeletedAccount() {
        prepareA()
        session.signedIn("B")
        prefs.setMorning("B", "10:00")
        session.signedIn("A")
        session.deleted("A")
        assertNull(prefs.owner())
        assertFalse(memory.data.keys.any { it.endsWith(":A") })
        assertEquals("cancel", calls.last())
        assertEquals("10:00", prefs.morning("B"))
    }

    @Test fun legacyDataNeverBelongsToNextLogin() {
        memory.putBoolean("reminders_enabled", true)
        memory.putString("morning_reminder_time", "05:30")
        memory.putString("evening_reminder_time", "22:30")
        memory.putBoolean("showWelcomeVideo:A", true)
        session.startup(true)
        assertEquals(listOf("cancel"), calls)
        assertEquals(setOf("showWelcomeVideo:A"), memory.data.keys.toSet())
        session.signedIn("B")
        assertFalse(prefs.enabled("B"))
        assertEquals("08:00", prefs.morning("B"))
    }

    @Test fun startupWithoutRefreshClearsOwnerEvenWhenPreferencesRemain() {
        prepareA()
        session.startup(false)
        assertNull(prefs.owner())
        assertEquals(listOf("cancel"), calls)
        assertTrue(prefs.enabled("A"))
        assertFalse(prefs.enabled(null))
    }

    @Test fun oldPermissionCallbackIsRejectedEvenAfterSameUserReturns() {
        prepareA()
        val generation = ReminderGeneration()
        val ticket = generation.current()
        assertTrue(generation.accepts(ticket, "A", prefs))
        session.signedOut()
        generation.invalidate()
        session.signedIn("A")
        assertFalse(generation.accepts(ticket, "A", prefs))
        assertFalse(generation.accepts(generation.current(), "B", prefs))
    }

    @Test fun receiverRequiresMatchingLocalSessionAndUnexpiredToken() {
        // Synthetic payload {"sub":"A","exp":2000}, never used for authentication.
        val token = "test.eyJzdWIiOiJBIiwiZXhwIjoyMDAwfQ.test"
        assertTrue(matchesReminderOwner("A", token, 1999))
        assertFalse(matchesReminderOwner("B", token, 1999))
        assertFalse(matchesReminderOwner("A", token, 2000))
        assertFalse(matchesReminderOwner("A", null, 1999))
        assertFalse(matchesReminderOwner(null, token, 1999))
        assertFalse(matchesReminderOwner("A", "broken", 1999))
    }
}
