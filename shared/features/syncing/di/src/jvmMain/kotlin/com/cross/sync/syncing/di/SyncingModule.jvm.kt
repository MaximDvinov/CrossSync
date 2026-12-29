package com.cross.sync.syncing.di

import com.cross.sync.setting.domain.SettingPreferencesStore
import com.cross.sync.syncing.data.repository.SyncRepositoryImpl
import com.cross.sync.syncing.domain.repository.ClipboardServer
import com.cross.sync.syncing.domain.repository.SyncRepository
import com.cross.sync.syncing.domain.usecases.AddDeviceUseCase
import com.cross.sync.syncing.domain.usecases.DeleteDeviceUseCase
import com.cross.sync.syncing.domain.usecases.ObserveDevicesUseCase
import com.cross.sync.syncing.domain.usecases.ObservePairingUseCase
import com.cross.sync.syncing.domain.usecases.StartSyncUseCase
import com.cross.sync.syncing.domain.usecases.SendNotificationActionUseCase
import com.cross.sync.syncing.network.LocalServer
import com.cross.sync.syncing.network.JvmServerTokens
import com.cross.sync.syncing.network.JvmServerNetworkInfo
import com.cross.sync.syncing.network.ServerTokens
import com.cross.sync.syncing.network.ServerNetworkInfo
import com.cross.sync.syncing.network.crypto.AesGcmCryptoEngine
import com.cross.sync.syncing.network.crypto.CryptoEngine
import org.koin.core.module.Module
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

actual val platformSyncingModule: Module
    get() = module {

        singleOf(::AesGcmCryptoEngine) bind CryptoEngine::class
        singleOf(::JvmServerTokens) bind ServerTokens::class
        singleOf(::JvmServerNetworkInfo) bind ServerNetworkInfo::class
        single<ClipboardServer> {
            val preferences = get<SettingPreferencesStore>()
            LocalServer(get(), get(), get(), get(), get(), get(), settings = get(), syncedCategories = { preferences.getSyncedCategoryIds() })
        }
        singleOf(::SyncRepositoryImpl) bind SyncRepository::class
        singleOf(::AddDeviceUseCase)
        singleOf(::DeleteDeviceUseCase)
        singleOf(::ObserveDevicesUseCase)
        singleOf(::ObservePairingUseCase)
        single { StartSyncUseCase(get(), get(), get(), get(), get(), get()) }
        singleOf(::SendNotificationActionUseCase)
    }
