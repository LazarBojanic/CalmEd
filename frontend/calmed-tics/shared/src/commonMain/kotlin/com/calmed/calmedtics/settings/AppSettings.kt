package com.calmed.calmedtics.settings

import com.calmed.calmedtics.video.VideoQuality
import com.russhwolf.settings.Settings

interface PrivateAppPreferences {

    fun getBoolean(key: String, defaultValue: Boolean): Boolean

    fun putBoolean(key: String, value: Boolean)

    fun getString(key: String, defaultValue: String): String

    fun putString(key: String, value: String)
}

private class SettingsPrivateAppPreferences(
    private val settings: Settings
) : PrivateAppPreferences {

    override fun getBoolean(
        key: String,
        defaultValue: Boolean
    ): Boolean =
        settings.getBoolean(key, defaultValue)

    override fun putBoolean(
        key: String,
        value: Boolean
    ) {
        settings.putBoolean(key, value)
    }

    override fun getString(
        key: String,
        defaultValue: String
    ): String =
        settings.getString(key, defaultValue)

    override fun putString(
        key: String,
        value: String
    ) {
        settings.putString(key, value)
    }
}

class AppSettings(
    private val settings: Settings,
    private val privatePreferences: PrivateAppPreferences =
        SettingsPrivateAppPreferences(settings)
) {

    companion object {
        private const val KEY_SHOW_WELCOME_VIDEO = "showWelcomeVideo"
        private const val KEY_SHOW_COURSE_OVERVIEW = "showCourseOverview"
        private const val KEY_REMINDERS_ENABLED = "reminders_enabled"
        private const val KEY_MORNING_REMINDER_TIME = "morning_reminder_time"
        private const val KEY_EVENING_REMINDER_TIME = "evening_reminder_time"
        private const val KEY_DOWNLOAD_RESOLUTION = "download_resolution"
        private const val KEY_PLAYBACK_RESOLUTION = "playback_resolution"
        private const val KEY_KEEP_SCREEN_AWAKE = "keep_screen_awake"
        private const val KEY_DOWNLOAD_WIFI_ONLY = "download_wifi_only"
    }

    private fun welcomeVideoKey(userId: String?): String {
        val suffix = userId?.takeIf { it.isNotBlank() }

        return if (suffix == null) {
            KEY_SHOW_WELCOME_VIDEO
        } else {
            "$KEY_SHOW_WELCOME_VIDEO:$suffix"
        }
    }

    private fun courseOverviewKey(userId: String?): String {
        val suffix = userId?.takeIf { it.isNotBlank() }

        return if (suffix == null) {
            KEY_SHOW_COURSE_OVERVIEW
        } else {
            "$KEY_SHOW_COURSE_OVERVIEW:$suffix"
        }
    }

    fun getShowWelcomeVideo(userId: String?): Boolean =
        privatePreferences.getBoolean(
            welcomeVideoKey(userId),
            true
        )

    fun setShowWelcomeVideo(userId: String?, value: Boolean) {
        privatePreferences.putBoolean(
            welcomeVideoKey(userId),
            value
        )
    }

    fun getShowCourseOverview(userId: String?): Boolean =
        privatePreferences.getBoolean(
            courseOverviewKey(userId),
            true
        )

    fun setShowCourseOverview(userId: String?, value: Boolean) {
        privatePreferences.putBoolean(
            courseOverviewKey(userId),
            value
        )
    }

    fun isRemindersEnabled(): Boolean =
        privatePreferences.getBoolean(
            KEY_REMINDERS_ENABLED,
            false
        )

    fun setRemindersEnabled(value: Boolean) {
        privatePreferences.putBoolean(
            KEY_REMINDERS_ENABLED,
            value
        )
    }

    fun getMorningReminderTime(): String =
        privatePreferences.getString(
            KEY_MORNING_REMINDER_TIME,
            "08:00"
        )

    fun setMorningReminderTime(value: String) {
        privatePreferences.putString(
            KEY_MORNING_REMINDER_TIME,
            value
        )
    }

    fun getEveningReminderTime(): String =
        privatePreferences.getString(
            KEY_EVENING_REMINDER_TIME,
            "17:00"
        )

    fun setEveningReminderTime(value: String) {
        privatePreferences.putString(
            KEY_EVENING_REMINDER_TIME,
            value
        )
    }

    fun getDownloadResolution(): VideoQuality =
        VideoQuality.fromName(
            settings.getStringOrNull(KEY_DOWNLOAD_RESOLUTION)
        )

    fun setDownloadResolution(value: VideoQuality) {
        settings.putString(KEY_DOWNLOAD_RESOLUTION, value.name)
    }

    fun getPlaybackResolution(): VideoQuality =
        VideoQuality.fromName(
            settings.getStringOrNull(KEY_PLAYBACK_RESOLUTION)
        )

    fun setPlaybackResolution(value: VideoQuality) {
        settings.putString(KEY_PLAYBACK_RESOLUTION, value.name)
    }

    fun isKeepScreenAwake(): Boolean =
        settings.getBoolean(KEY_KEEP_SCREEN_AWAKE, false)

    fun setKeepScreenAwake(value: Boolean) {
        settings.putBoolean(KEY_KEEP_SCREEN_AWAKE, value)
    }

    fun isDownloadWifiOnly(): Boolean =
        settings.getBoolean(KEY_DOWNLOAD_WIFI_ONLY, true)

    fun setDownloadWifiOnly(value: Boolean) {
        settings.putBoolean(KEY_DOWNLOAD_WIFI_ONLY, value)
    }
}