package com.calmed.calmedtics.reminders

import com.calmed.calmedtics.settings.PrivateAppPreferences
import com.calmed.calmedtics.settings.ReminderPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReminderAccessTest {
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
    private val manager = object : ReminderManager {
        override fun enableMorningAndEvening() { calls += "schedule" }
        override fun disableMorningAndEvening() { calls += "cancel" }
    }
    private val controller = ReminderAccessController("A", prefs, manager)

    init {
        prefs.activate("A")
        prefs.setMorning("A", "07:05")
        prefs.setEvening("A", "21:15")
    }

    @Test fun deniedToggleShowsBlockedAndCancels() {
        assertEquals(ReminderAccess.Blocked, controller.update(false, true))
        assertEquals(listOf("cancel"), calls)
    }

    @Test fun revocationStopsActiveReminders() {
        controller.update(true, true)
        assertEquals(ReminderAccess.Blocked, controller.update(false))
        assertEquals(listOf("schedule", "cancel"), calls)
    }

    @Test fun repeatedDenialDoesNotSchedule() {
        controller.update(false, true)
        controller.update(false, true)
        assertEquals(ReminderAccess.Blocked, controller.update(false))
        assertEquals(listOf("cancel"), calls)
    }

    @Test fun restoredPermissionSchedulesOnceAndPreservesTimes() {
        controller.update(false, true)
        assertEquals(ReminderAccess.Active, controller.update(true))
        controller.update(true)
        assertEquals(listOf("cancel", "schedule"), calls)
        assertEquals("07:05", prefs.morning("A"))
        assertEquals("21:15", prefs.evening("A"))
    }

    @Test fun keepOffPreventsActivationOnGrant() {
        controller.update(false, true)
        controller.update(false, false)
        assertFalse(prefs.enabled("A"))
        assertEquals(ReminderAccess.Off, controller.update(true))
        assertFalse("schedule" in calls)
    }

    @Test fun noRequestMeansNoWarningOrScheduling() {
        assertEquals(ReminderAccess.Off, controller.update(false))
        assertEquals(ReminderAccess.Off, controller.update(true))
        assertTrue(calls.isEmpty())
    }

    @Test fun previousAccountCannotAlterNewAccount() {
        controller.update(false, true)
        prefs.activate("B")
        prefs.setEnabled("B", true)
        calls.clear()
        assertEquals(ReminderAccess.Off, controller.update(true))
        controller.update(false, false)
        assertTrue(calls.isEmpty())
        assertTrue(prefs.enabled("B"))
    }

    @Test fun blockedStateSurvivesReopeningProfile() {
        controller.update(false, true)
        val reopened = ReminderAccessController("A", prefs, manager)
        assertEquals(ReminderAccess.Blocked, reopened.update(false))
        assertFalse("schedule" in calls)
    }
}
