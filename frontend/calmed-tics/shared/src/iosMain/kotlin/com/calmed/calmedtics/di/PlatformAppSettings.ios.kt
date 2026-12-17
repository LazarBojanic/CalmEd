package com.calmed.calmedtics.di

import com.calmed.calmedtics.settings.AppSettings
import com.calmed.calmedtics.settings.IosPrivateAppPreferences
import com.russhwolf.settings.Settings

internal actual fun createPlatformAppSettings(
    settings: Settings
): AppSettings =
    AppSettings(
        settings = settings,
        privatePreferences = IosPrivateAppPreferences(settings)
    )