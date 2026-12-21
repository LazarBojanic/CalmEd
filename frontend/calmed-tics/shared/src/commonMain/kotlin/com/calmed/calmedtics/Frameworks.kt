package com.calmed.calmedtics

import com.calmed.calmedtics.di.appSettingsModule
import com.calmed.calmedtics.reminders.ReminderSession
import com.calmed.calmedtics.settings.AppSettings
import com.calmed.calmedtics.http.AppApi
import com.calmed.calmedtics.http.AppHttpClient
import com.calmed.calmedtics.http.IAppApi
import com.calmed.calmedtics.navigation.appNavigationModule
import com.calmed.calmedtics.repository.DownloadedVideosRepository
import com.calmed.calmedtics.repository.ExercisesRepository
import com.calmed.calmedtics.repository.HomeRepository
import com.calmed.calmedtics.repository.ProgressRepository
import com.calmed.calmedtics.repository.SessionRepository
import com.calmed.calmedtics.service.implementation.AuthService
import com.calmed.calmedtics.service.specification.IAuthService
import com.calmed.calmedtics.util.ServiceAvailabilityChecker
import com.calmed.calmedtics.viewmodel.AuthViewModel
import com.calmed.calmedtics.viewmodel.ExercisesViewModel
import com.calmed.calmedtics.viewmodel.HomeViewModel
import com.calmed.calmedtics.viewmodel.PaymentViewModel
import com.calmed.calmedtics.viewmodel.SessionViewModel
import io.ktor.client.engine.HttpClientEngineFactory
import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.core.module.dsl.viewModel
import com.calmed.calmedtics.service.implementation.ProgressSyncService

expect fun platformEngine(): HttpClientEngineFactory<*>

fun commonModule(baseUrl: String, development: Boolean) = module {
    single { AppHttpClient(baseUrl, platformEngine(), get(), enableLogging = development) }
    single { get<AppHttpClient>().client }
    single<IAppApi> { AppApi(get()) }
    single { HomeRepository(api = get()) }
    single { ExercisesRepository(get(), get(), get()) }
    single { DownloadedVideosRepository(get(), get()) }
    single {
        ProgressRepository(
            get<IAppApi>(),
            get(),
            get()
        )
    }
    single {
        ProgressSyncService(get(), get(), get())
    }
    single { ReminderSession(get<AppSettings>(), get()) }
    single { SessionRepository(get(), get(), get(), get(), get(), get(), get<ReminderSession>()) }
    single<IAuthService> { AuthService(get(), get(), get()) }
    single { ServiceAvailabilityChecker(get(), get()) }
    viewModel { AuthViewModel(get()) }
    viewModel { SessionViewModel(get(), get(), get()) }
    viewModel { HomeViewModel(get(), get()) }
    viewModel { ExercisesViewModel(get(), get()) }
    viewModel { PaymentViewModel(get(), get(), get()) }
}

fun initKoin(baseUrl: String, development: Boolean, vararg platformModules: Module) {
    startKoin {
        modules(
            listOf(commonModule(baseUrl, development), appSettingsModule, appNavigationModule) +
                platformModules
        )
    }
}