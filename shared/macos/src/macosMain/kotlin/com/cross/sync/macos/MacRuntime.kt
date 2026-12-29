package com.cross.sync.macos

import com.cross.sync.clipboard.data.ClipboardManager
import com.cross.sync.clipboard.di.clipboardModule
import com.cross.sync.clipboard.domain.entity.Application
import com.cross.sync.clipboard.domain.usecase.*
import com.cross.sync.clipboard.presentation.ClipboardViewModel
import androidx.lifecycle.ViewModel
import com.cross.sync.core.db.AppDatabase
import com.cross.sync.core.db.createNativeDatabase
import com.cross.sync.notifications.di.notificationModule
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.notifications.domain.usecase.*
import com.cross.sync.notifications.presentation.NotificationViewModel
import com.cross.sync.setting.domain.DesktopAutoStartManager
import com.cross.sync.setting.domain.SettingPreferencesStore
import com.cross.sync.setting.presentation.DesktopSettingViewModel
import com.cross.sync.syncing.data.repository.DeviceRepositoryImpl
import com.cross.sync.syncing.domain.repository.ClipboardServer
import com.cross.sync.syncing.domain.repository.DeviceRepository
import com.cross.sync.syncing.domain.entity.ServerState
import com.cross.sync.syncing.domain.usecases.*
import com.cross.sync.syncing.network.FileFrameExchange
import com.cross.sync.syncing.network.LocalServer
import com.cross.sync.syncing.network.ScreenInputKind
import com.cross.sync.syncing.network.ServerNetworkInfo
import com.cross.sync.syncing.runtime.DesktopRuntime
import com.cross.sync.syncing.runtime.NotificationDeliveryCoordinator
import com.russhwolf.settings.NSUserDefaultsSettings
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import platform.Foundation.NSUserDefaults

interface SystemNotificationSink {
    fun publish(notification: SyncedNotification)
    fun withdraw(id: String)
}

data class MacRuntimeState(
    val serverError: String? = null,
    val serverPort: Int? = null,
    val connected: Boolean = false,
    val connectedDeviceIds: Set<String> = emptySet(),
    val popups: List<SyncedNotification> = emptyList(),
    val liveUpdate: SyncedNotification? = null,
)

class MacRuntime(desktop: DesktopServices, crypto: CryptoOperations, system: SystemNotificationSink,
                 dataDirectory: String, settingsSuite: String, listenPort: Int) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val fileExchange = FileFrameExchange { deviceId, frame -> desktop.fileFrame(deviceId, frame) }
    private val state = MutableStateFlow(MacRuntimeState())
    private val application: KoinApplication
    private val runtime: DesktopRuntime
    private val screenFrames = Channel<String?>(3)
    private var screenNeedsKeyFrame = true
    private var closed = false
    private val screens = mutableSetOf<ScreenOwner>()
    private var pairingOwner: ScreenOwner? = null
    val current: MacRuntimeState get() = state.value
    fun replyFileFrame(deviceId: String, frame: String) {
        scope.launch { fileExchange.reply(deviceId, frame) }
    }

    fun sendFileFrame(deviceId: String, frame: String, completed: (String?, String?) -> Unit) {
        scope.launch {
            try {
                completed(fileExchange.send(deviceId, frame), null)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                completed(null, error.message ?: "File transfer failed")
            }
        }
    }

    init {
        val settings = NSUserDefaultsSettings(NSUserDefaults(suiteName = settingsSuite))
        val preferences = SettingPreferencesStore(settings)
        val clipboard = NativeClipboardManager(desktop, preferences, scope)
        application = koinApplication {
            modules(clipboardModule, notificationModule, module {
                single<AppDatabase> { createNativeDatabase(dataDirectory) }
                single<Settings> { settings }
                single { preferences }
                single<ClipboardManager> { clipboard }
                single<DeviceRepository> { DeviceRepositoryImpl(get()) }
                single<ClipboardServer> {
                    LocalServer(NativeCryptoEngine(crypto), get(), get(), get(), NativeTokens(crypto, settings),
                        object : ServerNetworkInfo {
                            override fun addresses() = desktop.lanAddresses()
                            override fun name() = desktop.deviceName()
                        }, listenPort, settings,
                        screenFrame = ::queueScreenFrame,
                        screenEnded = {
                            screenNeedsKeyFrame = true
                            try {
                                screenFrames.send(null)
                            } catch (_: ClosedSendChannelException) {
                                // The runtime has already closed the UI's frame channel.
                            }
                        },
                        fileExchange = fileExchange,
                        syncedCategories = { preferences.getSyncedCategoryIds() },
                        privacyRules = preferences::notificationRulesForDevice,
                    )
                }
                single<DesktopAutoStartManager> {
                    object : DesktopAutoStartManager {
                        override fun isSupported() = true
                        override fun isEnabled() = desktop.autoStartEnabled()
                        override fun setEnabled(enabled: Boolean): Result<Unit> = runCatching {
                            desktop.setAutoStart(enabled)?.let { error(it) }
                        }
                    }
                }
            })
        }
        scope.launch {
            for (frame in screenFrames) {
                if (frame == null) desktop.screenEnded() else desktop.screenFrame(frame)
            }
        }
        val koin = application.koin
        val delivery = NotificationDeliveryCoordinator(
            delivery = { preferences.getGeneralSettings().desktopNotificationDelivery },
            rule = { preferences.getNotificationRule(it) },
            system = system::publish,
            popup = { notification -> state.update { it.copy(popups = it.popups.filterNot { existing -> key(existing) == key(notification) } + notification) } },
            hide = { id ->
                system.withdraw(id)
                state.update { it.copy(popups = it.popups.filterNot { notification -> key(notification) == id }) }
            },
            liveUpdate = { notification -> state.update { it.copy(liveUpdate = notification) } },
        )
        runtime = DesktopRuntime(koin.get(), koin.get(),
            StartSyncUseCase(koin.get(), koin.get(), koin.get(), koin.get(), koin.get(), preferences),
            koin.get(), koin.get(), preferences, koin.get(), delivery)
        scope.launch {
            koin.get<SaveApplicationsUseCase>()(desktop.installedApplications().map { Application(it.id, it.name, it.icon, it.path) })
        }
        scope.launch {
            koin.get<ClipboardServer>().observeServerState().collect { server ->
                state.update {
                    it.copy(
                        serverError = (server as? ServerState.Error)?.message,
                        serverPort = (server as? ServerState.Started)?.port,
                    )
                }
            }
        }
        scope.launch {
            koin.get<ClipboardServer>().observeConnectedDeviceIds().collect { devices ->
                state.update { it.copy(connected = devices.isNotEmpty(), connectedDeviceIds = devices) }
            }
        }
        runtime.start()
    }
    @OptIn(ExperimentalEncodingApi::class)
    private fun queueScreenFrame(frame: String) {
        if (screenNeedsKeyFrame) {
            val encoded = if (frame.startsWith('!')) frame.substringAfter('.', "") else frame
            val bytes = runCatching { Base64.decode(encoded) }.getOrNull() ?: return
            val key = (0 until (bytes.size - 3).coerceAtLeast(0)).any { index ->
                bytes[index] == 0.toByte() && bytes[index + 1] == 0.toByte() &&
                    bytes[index + 2] == 1.toByte() && (bytes[index + 3].toInt() and 31) == 5
            }
            if (!key) return
        }
        val queued = screenFrames.trySend(if (screenNeedsKeyFrame) "~$frame" else frame)
        screenNeedsKeyFrame = queued.isFailure
        if (queued.isFailure && !queued.isClosed) requestScreenKeyFrame()
    }

    fun sendPrivateClipboard(id: Long, deviceId: String, completed: (String?) -> Unit) {
        scope.launch {
            val result = try {
                val koin = application.koin
                val data = koin.get<com.cross.sync.clipboard.domain.repository.LocalClipboardRepository>()
                    .getCopiedDataById(id) ?: error("Clipboard item is unavailable")
                koin.get<ClipboardServer>().sendPrivateClipboard(deviceId, data).getOrThrow()
                null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                error.message ?: "Private delivery failed"
            }
            completed(result)
        }
    }

    fun startScreen(deviceId: String, completed: (Boolean) -> Unit) {
        scope.launch {
            completed((application.koin.get<ClipboardServer>() as? LocalServer)?.requestScreen(deviceId) == true)
        }
    }
    fun stopScreen() {
        scope.launch { (application.koin.get<ClipboardServer>() as? LocalServer)?.stopScreen() }
    }
    fun requestScreenKeyFrame() {
        scope.launch(Dispatchers.Default) {
            (application.koin.get<ClipboardServer>() as? LocalServer)?.requestScreenKeyFrame()
        }
    }
    fun sendScreenGesture(
        target: String, x: Double, y: Double, endX: Double, endY: Double, durationMillis: Int,
    ) {
        scope.launch {
            (application.koin.get<ClipboardServer>() as? LocalServer)
                ?.sendScreenInput(target, ScreenInputKind.Gesture, x, y, endX, endY, durationMillis)
        }
    }

    fun sendScreenNavigation(target: String, home: Boolean) {
        scope.launch {
            val kind = if (home) ScreenInputKind.Home else ScreenInputKind.Back
            (application.koin.get<ClipboardServer>() as? LocalServer)
                ?.sendScreenInput(target, kind, 0.0, 0.0, 0.0, 0.0, 0)
        }
    }
    fun watch(receive: (MacRuntimeState) -> Unit): StateSubscription {
        receive(state.value)
        return StateSubscription(scope.launch { state.collect { receive(it) } })
    }
    fun clipboardScreen(): ClipboardScreenModel {
        val k = application.koin
        val model = ClipboardViewModel(k.get(), k.get(), k.get(), k.get(), k.get(), k.get(), k.get(), k.get(), k.get(), k.get(), k.get(), k.get(), initializeClipboard = false)
        return ClipboardScreenModel(model, owner(model))
    }
    fun settingsScreen(): SettingsScreenModel {
        val k = application.koin
        val model = DesktopSettingViewModel(k.get(), k.get(), k.get(), k.get(), AddDeviceUseCase(k.get()), DeleteDeviceUseCase(k.get(), k.get()), ObserveDevicesUseCase(k.get()), k.get(), k.get(), k.get())
        val screen = owner(model)
        return SettingsScreenModel(
            model,
            screen,
            refreshRules = { scope.launch { k.get<ClipboardServer>().refreshNotificationRules() } },
            claimPairing = {
                if (pairingOwner == null || pairingOwner === screen) {
                    pairingOwner = screen
                    true
                } else {
                    false
                }
            },
            releasePairing = {
                if (pairingOwner === screen) {
                    pairingOwner = null
                    true
                } else {
                    false
                }
            },
        )
    }
    fun notificationsScreen(): NotificationsScreenModel {
        val k = application.koin
        val observeNotifications = k.get<ObserveNotificationsUseCase>()
        val model = NotificationViewModel(
            observeNotifications, k.get(), k.get(), SendNotificationActionUseCase(k.get()), k.get(),
            ObserveConnectedDeviceIdsUseCase(k.get()),
        )
        return NotificationsScreenModel(model, owner(model), observeNotifications)
    }
    fun dismissPopup(id: String) { state.update { it.copy(popups = it.popups.filterNot { n -> key(n) == id }) } }
    private fun owner(viewModel: ViewModel): ScreenOwner = ScreenOwner(viewModel).also { owner ->
        check(!closed)
        screens += owner
        scope.launch {
            owner.awaitClosed()
            screens -= owner
        }
    }
    fun close(completed: () -> Unit) {
        if (closed) return
        closed = true
        val owners = screens.toList()
        owners.forEach { it.close() }
        screenFrames.close()
        scope.cancel()
        val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        cleanup.launch {
            owners.forEach { it.awaitClosed() }
            scope.coroutineContext[kotlinx.coroutines.Job]?.join()
            runtime.shutdown()
            application.koin.get<AppDatabase>().close()
            application.close()
            screens.clear()
            completed()
            cleanup.cancel()
        }
    }
    private fun key(notification: SyncedNotification) = "${notification.deviceId}:${notification.notificationKey}"
}
