package com.calmed.calmedtics

import calmedtics.shared.BuildConfig
import com.calmed.calmedtics.billing.BillingService
import com.calmed.calmedtics.billing.IosBillingService
import com.calmed.calmedtics.database.AppDatabase
import com.calmed.calmedtics.database.getAppDatabase
import com.calmed.calmedtics.database.getDatabaseBuilder
import com.calmed.calmedtics.di.provideSettings
import com.calmed.calmedtics.reminders.IosReminderManager
import com.calmed.calmedtics.reminders.ReminderManager
import com.calmed.calmedtics.service.specification.IVideoDownloadManager
import com.calmed.calmedtics.service.specification.IosVideoDownloadManager
import com.calmed.calmedtics.settings.AppSettings
import com.calmed.calmedtics.store.ITokenStore
import com.calmed.calmedtics.store.KeychainRefreshTokenStorage
import com.calmed.calmedtics.store.RefreshTokenStorage
import com.calmed.calmedtics.store.TokenStore
import com.calmed.calmedtics.util.ConnectivityMonitor
import com.calmed.calmedtics.util.ImagePickerProvider
import com.calmed.calmedtics.util.IosConnectivityMonitor
import com.calmed.calmedtics.util.IosImagePicker
import com.russhwolf.settings.Settings
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.darwin.Darwin
import org.koin.dsl.module

actual fun platformEngine(): HttpClientEngineFactory<*> = Darwin

fun iosModule() = module {
    single<Settings> { provideSettings() }
    single<ConnectivityMonitor> { IosConnectivityMonitor() }

    single<RefreshTokenStorage> { KeychainRefreshTokenStorage() }
    single<ITokenStore> { TokenStore(get(), get<com.calmed.calmedtics.reminders.ReminderSession>()) }

    single<AppDatabase> { getAppDatabase(getDatabaseBuilder()) }
    single { get<AppDatabase>().getUserDao() }
    single { get<AppDatabase>().getUserInfoTicsDao() }
    single { get<AppDatabase>().getExerciseCompletionDao() }
    single { get<AppDatabase>().getProgramExerciseDao() }
    single { get<AppDatabase>().getExerciseGroupDao() }

    single<BillingService> { IosBillingService() }
    single { ImagePickerProvider { IosImagePicker() } }
    single<ReminderManager> { IosReminderManager(get()) }
    single<IVideoDownloadManager> { IosVideoDownloadManager() }
    single { get<IVideoDownloadManager>() as IosVideoDownloadManager }
}

fun initKoinIos() {
    initKoin(
        baseUrl = appBaseUrl,
        development = BuildConfig.development,
        iosModule(),
    )
}
