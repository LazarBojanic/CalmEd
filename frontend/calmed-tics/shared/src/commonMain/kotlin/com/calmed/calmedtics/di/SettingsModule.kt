package com.calmed.calmedtics.di

import com.calmed.calmedtics.settings.AppSettings
import org.koin.dsl.module
import com.russhwolf.settings.Settings

val appSettingsModule = module {
    single<AppSettings> {
        createPlatformAppSettings(get<Settings>())
    }
}
internal expect fun createPlatformAppSettings(
    settings: Settings
): AppSettings