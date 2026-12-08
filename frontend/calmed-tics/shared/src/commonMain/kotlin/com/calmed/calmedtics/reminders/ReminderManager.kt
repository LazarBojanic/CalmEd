package com.calmed.calmedtics.reminders

interface ReminderManager {
    fun enableMorningAndEvening()
    fun disableMorningAndEvening()

    fun areNotificationsEnabled(): Boolean = true

    fun openNotificationSettings() {}
}