package com.cross.sync.syncing.data.repository

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.ServiceInfo
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import com.cross.sync.clipboard.domain.repository.SystemClipboardRepository
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.syncing.domain.entity.ClientConnectState
import com.cross.sync.syncing.domain.repository.DeviceRepository
import com.cross.sync.syncing.network.ClipboardClient
import com.cross.sync.syncing.network.DiscoveredServerEndpoint
import com.cross.sync.syncing.network.MacServerDiscoveryException
import com.cross.sync.syncing.network.MacServerDiscoveryFailure
import com.cross.sync.syncing.network.IncomingEventIdDeduplicator
import com.cross.sync.setting.domain.SettingPreferencesStore
import com.cross.sync.syncing.network.discoverMacServers
import com.cross.sync.notifications.domain.repository.NotificationActionExecutor
import com.cross.sync.notifications.domain.repository.NotificationSnapshotPublisher
import com.cross.sync.notifications.domain.usecase.SynchronizeNotificationSnapshotsUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

class SyncForegroundService : LifecycleService() {
    private val preferences: SettingPreferencesStore by inject()
    private val client: ClipboardClient by inject()
    private val clipboardRepository: LocalClipboardRepository by inject()
    private val systemClipboardRepository: SystemClipboardRepository by inject()
    private val deviceRepository: DeviceRepository by inject()
    private val notificationActionExecutor: NotificationActionExecutor by inject()
    private val notificationSnapshotPublisher: NotificationSnapshotPublisher by inject()

    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO
    )
    private val networkChanges = Channel<Unit>(Channel.CONFLATED)
    private var connectivityManager: ConnectivityManager? = null
    private var connectivityCallback: ConnectivityManager.NetworkCallback? = null
    private var activeNetwork: Network? = null
    private var networkAddresses: List<String>? = null

    private var isStarted = false
    private var lastIncomingClipboardId: Long? = null
    private var lastIncomingSyncKey: String? = null
    private var lastIncomingSyncAtMs: Long = 0L
    private var lastIncomingSyncData: CopiedData? = null
    private val incomingEventIds = IncomingEventIdDeduplicator()

    override fun onCreate() {
        super.onCreate()
        registerNetworkCallback()

        Log.i("SyncService", "onStartCommand: websocket start")
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP_SYNC) {
            stopServiceNow()
            return START_NOT_STICKY
        }

        val notificationManager = SyncNotificationManager(this)
        notificationManager.createChannel()

        startAsConnectedDeviceForeground(notificationManager.buildNotification())

        Log.i("SyncService", "onStartCommand: websocket start")
        if (intent?.action == ACTION_RECONNECT_SYNC) {
            networkChanges.trySend(Unit)
        }
        if (!isStarted) {
            isStarted = true
            startSyncJobs()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun showScreenRequest(token: String) {
        val manager = getSystemService(android.app.NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(android.app.NotificationChannel(
                "screen-requests", "Screen sharing requests", android.app.NotificationManager.IMPORTANCE_HIGH,
            ))
        }
        val intent = Intent().setClassName(packageName, "com.cross.sync.ScreenCaptureActivity")
            .putExtra("screenRequestToken", token)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = android.app.PendingIntent.getActivity(this, SCREEN_REQUEST_NOTIFICATION_ID, intent,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = if (android.os.Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(this, "screen-requests")
            else @Suppress("DEPRECATION") android.app.Notification.Builder(this)
        try {
            manager.notify(SCREEN_REQUEST_NOTIFICATION_ID, builder.setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Mac requests screen sharing")
                .setContentText("Tap to review and authorize sharing.")
                .setAutoCancel(true).setContentIntent(pending).build())
        } catch (_: SecurityException) {
            // Screen sharing requires permission to display the request notification.
        }
    }

    private fun startSyncJobs() {
        systemClipboardRepository.initClipboardManager()
        serviceScope.launch {
            systemClipboardRepository.observeChanges().collect { observation ->
                val image = observation.data as? CopiedData.Image ?: return@collect
                val settings = preferences.getGeneralSettings()
                if (settings.clipboardImagesEnabled && !settings.automaticSyncPaused && !observation.isRemote) {
                    client.sendCopiedData(image)
                }
            }
        }
        serviceScope.launch {
            val files = AndroidIncomingFiles(this@SyncForegroundService)
            client.observeConnectedState().collectLatest { state ->
                if (state !is ClientConnectState.Connected) return@collectLatest
                while (isActive) {
                    try {
                        client.runFileSession { frame -> files.receive(frame) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w("SyncService", "File session disconnected", error)
                    } finally {
                        files.clearProgress()
                    }
                    delay(3_000)
                }
            }
        }

        serviceScope.launch {
            client.observePrivateDeliveries().collect { (data, eventId) ->
                val accepted = try {
                    systemClipboardRepository.setTransientData(data)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                runCatching { client.acknowledgePrivateDelivery(eventId, accepted) }
            }
        }
        serviceScope.launch {
            val manager = getSystemService(NotificationManager::class.java)
            client.observeScreenRequests().collectLatest { token ->
                if (token == null) {
                    manager.cancel(SCREEN_REQUEST_NOTIFICATION_ID)
                } else {
                    showScreenRequest(token)
                    delay(120_000)
                    client.consumeScreenRequest(token)
                }
            }
        }
        serviceScope.launch {
            client.observeNotificationRules().collect { preferences.setRemoteNotificationRules(it) }
        }
        serviceScope.launch {
            val copiedDataCollectorReady = CompletableDeferred<Unit>()
            val categoryCollectorReady = CompletableDeferred<Unit>()
            val categoryBindingCollectorReady = CompletableDeferred<Unit>()
            val notificationActionCollectorReady = CompletableDeferred<Unit>()

            // Persist history from Mac, but only apply the current/live value to Android's clipboard.
            launch {
                client.observeCopiedData()
                    .onStart { copiedDataCollectorReady.complete(Unit) }
                    .collect { incomingData ->
                        if (preferences.getGeneralSettings().automaticSyncPaused) return@collect
                        val copiedData = incomingData.data
                        if (!copiedData.isSyncableText() &&
                            !(copiedData is CopiedData.Image && preferences.getClipboardImagesEnabled())
                        ) return@collect
                        if (!incomingData.updateSystemClipboard) {
                            persistIfMissing(copiedData)
                            return@collect
                        }
                        if (incomingData.eventId == null && copiedData.id == lastIncomingClipboardId) {
                            return@collect
                        }
                        if (shouldSkipIncomingDuplicate(copiedData, incomingData.eventId)) {
                            return@collect
                        }

                        Log.i("SyncService", "incoming: $copiedData")

                        var clipboardWriteSucceeded = false
                        try {
                            systemClipboardRepository.setData(copiedData)
                            clipboardWriteSucceeded = true
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Log.w(
                                "SyncService",
                                "failed to update system clipboard; keeping the item in app history",
                                error
                            )
                        }
                        if (clipboardWriteSucceeded) {
                            lastIncomingClipboardId = copiedData.id
                            rememberIncoming(copiedData, incomingData.eventId)
                        }
                        persistIfMissing(copiedData)
                    }
            }

            // Receive categories from Mac and mirror them on Android.
            launch {
                client.observeCategories()
                    .onStart { categoryCollectorReady.complete(Unit) }
                    .collect { category ->
                        if (preferences.getGeneralSettings().automaticSyncPaused) return@collect
                        if (clipboardRepository.getCategoryById(category.id) == null) {
                            clipboardRepository.addCategory(category)
                        } else {
                            clipboardRepository.updateCategory(category)
                        }
                    }
            }

            launch {
                val mirrored = getSharedPreferences("mirrored-collections", Context.MODE_PRIVATE)
                client.observeCategorySelection().collect { selection ->
                    if (preferences.getGeneralSettings().automaticSyncPaused) return@collect
                    val previous = mirrored.getStringSet("ids", emptySet()).orEmpty().toSet()
                    val current = selection.categoryIds.map { it.toString() }.toSet()
                    (previous - current).mapNotNull { it.toLongOrNull() }.forEach { id ->
                        clipboardRepository.replaceCategoryBindings(id, emptyList())
                    }
                    mirrored.edit().putStringSet("ids", current).apply()
                }
            }

            launch {
                client.observeCategoryContents().collect { contents ->
                    if (preferences.getGeneralSettings().automaticSyncPaused) return@collect
                    clipboardRepository.replaceCategoryBindings(contents.categoryId, contents.copiedDataIds)
                }
            }

            // Receive category bindings from Mac and mirror relations.
            launch {
                client.observeCategoryBindings()
                    .onStart { categoryBindingCollectorReady.complete(Unit) }
                    .collect { binding ->
                        if (preferences.getGeneralSettings().automaticSyncPaused) return@collect
                        runCatching {
                            clipboardRepository.addCopiedDataToCategory(
                                copiedDataId = binding.copiedDataId,
                                categoryId = binding.categoryId
                            )
                        }.onFailure {
                            Log.w(
                                "SyncService",
                                "failed to apply category binding ${binding.categoryId} -> ${binding.copiedDataId}: ${it.message}"
                            )
                        }
                    }
            }

            launch {
                client.observeNotificationActions()
                    .onStart { notificationActionCollectorReady.complete(Unit) }
                    .collect { request ->
                    notificationActionExecutor.execute(request)
                        .onFailure { error ->
                            Log.w("SyncService", "notification action failed: ${error.message}", error)
                        }
                    }
            }

            launch {
                SynchronizeNotificationSnapshotsUseCase(notificationSnapshotPublisher)(
                    connected = client.observeConnectedState().map { it is ClientConnectState.Connected },
                ) { error ->
                    Log.w("SyncService", "notification snapshot failed; will retry", error)
                }
            }

            copiedDataCollectorReady.await()
            categoryCollectorReady.await()
            categoryBindingCollectorReady.await()
            notificationActionCollectorReady.await()

            // Start networking only after every snapshot consumer is ready.
            reconnectLoop()
        }
    }

    private suspend fun reconnectLoop() {
        var reconnectAttempt = 0
        while (serviceScope.isActive) {
            if (deviceRepository.getDeviceById(null) == null) {
                stopServiceNow()
                break
            }

            if (!hasLocalNetworkAccess()) {
                Log.i("SyncService", "local network permission is unavailable; stopping sync")
                stopServiceNow()
                break
            }

            when (client.observeConnectedState().value) {
                is ClientConnectState.Connected,
                is ClientConnectState.Connecting -> {
                    reconnectAttempt = 0
                    withTimeoutOrNull(CONNECTION_STATE_CHECK_DELAY_MS) { networkChanges.receive() }
                }

                is ClientConnectState.Idle,
                is ClientConnectState.Disconnected,
                is ClientConnectState.Error -> {
                    if (reconnectAttempt > 0) {
                        withTimeoutOrNull(reconnectDelayMillis(reconnectAttempt)) { networkChanges.receive() }
                    }
                    runCatching {
                        connectUntilNetworkChange()
                    }.onFailure {
                        Log.e("SyncService", "connect failed: ${it.message}", it)
                    }
                    reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(MAX_RECONNECT_ATTEMPTS)
                }
            }
        }
    }

    private suspend fun connectUntilNetworkChange() = coroutineScope {
        // A pending signal predates this attempt. A later one cancels its discovery or socket.
        networkChanges.tryReceive()
        val attempt = async { connectWithDiscovery() }
        select<Unit> {
            attempt.onAwait { }
            networkChanges.onReceive {
                attempt.cancelAndJoin()
                client.disconnect()
            }
        }
    }

    private suspend fun connectWithDiscovery() {
        val endpoints = mutableListOf<DiscoveredServerEndpoint>()
        var discoveryError: String? = null
        try {
            val discoveryCompleted = withTimeoutOrNull(DISCOVERY_WINDOW_MS) {
                discoverMacServers(this@SyncForegroundService)
                    .take(MAX_DISCOVERED_SERVERS)
                    .collect { endpoint -> endpoints += endpoint }
                true
            } ?: false
            if (!discoveryCompleted && endpoints.isEmpty()) {
                discoveryError = MacServerDiscoveryException(MacServerDiscoveryFailure.Unavailable).message
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: MacServerDiscoveryException) {
            discoveryError = error.message
            Log.w("SyncService", "paired Mac discovery failed (${error.failure})", error)
        } catch (error: Exception) {
            discoveryError = MacServerDiscoveryException(MacServerDiscoveryFailure.Unavailable).message
            Log.w("SyncService", "paired Mac discovery is unavailable", error)
        }
        client.connect(endpoints, discoveryError)
    }

    private fun registerNetworkCallback() {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (activeNetwork == null) {
                    activeNetwork = network
                    return
                }
                if (activeNetwork != network) {
                    activeNetwork = network
                    networkAddresses = null
                    reconnectForNetworkChange()
                }
            }

            override fun onLost(network: Network) {
                if (activeNetwork == network) {
                    activeNetwork = null
                    networkAddresses = null
                    reconnectForNetworkChange()
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val nextAddresses = linkProperties.linkAddresses.mapNotNull { it.address.hostAddress }
                if (activeNetwork == network && networkAddresses != null && networkAddresses != nextAddresses) {
                    networkAddresses = nextAddresses
                    reconnectForNetworkChange()
                } else if (activeNetwork == network) {
                    networkAddresses = nextAddresses
                }
            }
        }

        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onSuccess {
                connectivityManager = manager
                connectivityCallback = callback
            }
            .onFailure { error ->
                Log.w("SyncService", "network changes will be detected by connection retry", error)
            }
    }

    private fun unregisterNetworkCallback() {
        val manager = connectivityManager ?: return
        val callback = connectivityCallback ?: return
        runCatching { manager.unregisterNetworkCallback(callback) }
        connectivityManager = null
        connectivityCallback = null
    }

    private fun reconnectForNetworkChange() {
        client.disconnect()
        networkChanges.trySend(Unit)
    }

    private suspend fun persistIfMissing(copiedData: CopiedData) {
        if (clipboardRepository.getCopiedDataById(copiedData.id) != null) return
        clipboardRepository.addCopiedData(copiedData)
    }

    private suspend fun shouldSkipIncomingDuplicate(copiedData: CopiedData, eventId: String?): Boolean {
        if (eventId != null) return incomingEventIds.contains(eventId)

        val key = copiedData.normalizedClipboardKey()
        val now = System.currentTimeMillis()
        val isWithinWindow = key == lastIncomingSyncKey && now - lastIncomingSyncAtMs <= INCOMING_DEDUP_WINDOW_MS
        if (!isWithinWindow) return false

        val previousData = lastIncomingSyncData
        val isUpgradeToFormatted = previousData is CopiedData.Text && copiedData is CopiedData.FormattedText
        if (!isUpgradeToFormatted) return true

        // Replace the previously persisted plain text with formatted text for the same payload.
        clipboardRepository.deleteCopiedDataById(previousData.id)
        return false
    }

    private fun rememberIncoming(copiedData: CopiedData, eventId: String?) {
        lastIncomingSyncKey = copiedData.normalizedClipboardKey()
        lastIncomingSyncAtMs = System.currentTimeMillis()
        lastIncomingSyncData = copiedData
        if (eventId != null) incomingEventIds.remember(eventId)
    }

    private fun stopServiceNow() {
        client.disconnect()
        stopForeground(true)
        stopSelf()
    }

    private fun startAsConnectedDeviceForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                SyncNotificationManager.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(SyncNotificationManager.NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_STOP_SYNC = "com.cross.sync.ACTION_STOP_SYNC"
        const val ACTION_RECONNECT_SYNC = "com.cross.sync.ACTION_RECONNECT_SYNC"
        private const val CONNECTION_STATE_CHECK_DELAY_MS = 30_000L
        private const val SCREEN_REQUEST_NOTIFICATION_ID = 8155
        private const val INITIAL_RECONNECT_DELAY_MS = 5_000L
        private const val MAX_RECONNECT_DELAY_MS = 5 * 60_000L
        private const val MAX_RECONNECT_ATTEMPTS = 6
        private const val DISCOVERY_WINDOW_MS = 5_000L
        private const val MAX_DISCOVERED_SERVERS = 8
        private const val INCOMING_DEDUP_WINDOW_MS = 2_500L

        private fun reconnectDelayMillis(attempt: Int): Long {
            return (INITIAL_RECONNECT_DELAY_MS * (1L shl (attempt - 1)))
                .coerceAtMost(MAX_RECONNECT_DELAY_MS)
        }
    }
}

private fun CopiedData.isSyncableText(): Boolean {
    return this is CopiedData.Text || this is CopiedData.FormattedText
}

private fun CopiedData.normalizedClipboardKey(): String {
    return when (this) {
        is CopiedData.Text -> "plain:${text.normalizeClipboardText()}"
        is CopiedData.FormattedText -> "plain:${plainText.normalizeClipboardText()}"
        is CopiedData.Image -> "image:$imagePath"
        is CopiedData.File -> "file:${filePaths.joinToString("|")}"
    }
}

private fun String.normalizeClipboardText(): String {
    return trim()
        .replace("\r\n", "\n")
        .replace(Regex("\\s+"), " ")
}

class SyncNotificationManager(
    private val context: Context
) {
    companion object {
        const val CHANNEL_ID = "sync_channel"
        const val NOTIFICATION_ID = 1001
        private const val REQUEST_CODE_STOP_SYNC = 1002
    }

    fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Clipboard Sync",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Clipboard synchronization service"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }

            context
                .getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    fun buildNotification(): Notification {
        val stopIntent = Intent(context, SyncForegroundService::class.java).apply {
            action = SyncForegroundService.ACTION_STOP_SYNC
        }
        val stopPendingIntent = PendingIntent.getService(
            context,
            REQUEST_CODE_STOP_SYNC,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("CrossSync")
            .setContentText("Clipboard synchronization is active")
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                stopPendingIntent
            )
            .build()
    }
}
