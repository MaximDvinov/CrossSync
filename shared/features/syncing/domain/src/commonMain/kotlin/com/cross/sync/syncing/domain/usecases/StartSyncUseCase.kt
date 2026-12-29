package com.cross.sync.syncing.domain.usecases

import com.cross.sync.setting.domain.ApplicationNotificationRule
import com.cross.sync.setting.domain.SettingPreferencesStore
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import com.cross.sync.clipboard.domain.repository.SystemClipboardRepository
import com.cross.sync.notifications.domain.repository.NotificationRepository
import com.cross.sync.syncing.domain.entity.ServerEvent
import com.cross.sync.syncing.domain.entity.ServerState
import com.cross.sync.syncing.domain.repository.ClipboardServer
import com.cross.sync.syncing.domain.repository.DeviceRepository
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class StartSyncUseCase(
    private val server: ClipboardServer,
    private val systemClipboardRepository: SystemClipboardRepository,
    private val localClipboardRepository: LocalClipboardRepository,
    private val deviceRepository: DeviceRepository,
    private val notificationRepository: NotificationRepository,
    private val preferences: SettingPreferencesStore? = null,
) {
    suspend operator fun invoke(): StateFlow<ServerState> = coroutineScope {
        val (stateFlow, eventFlow) = server.start()
        var lastOutboundKey: String? = null
        var lastOutboundAtMs: Long = 0L
        val sentEventIds = LinkedHashSet<String>()
        val receivedEventIds = LinkedHashSet<Pair<String, String>>()
        val receivedEventIdsInFlight = mutableSetOf<Pair<String, String>>()
        var suppressOutboundKey: String? = null
        var suppressOutboundUntilMs: Long = 0L
        val authorizationCodeCopier = NotificationAuthorizationCodeCopier(systemClipboardRepository)

        launch {
            stateFlow.collect { state ->
                when (state) {
                    is ServerState.Error -> {}
                    is ServerState.Started -> {}
                    is ServerState.Starting -> {}
                    is ServerState.Stopped -> {}
                }
            }
        }

        launch {
            systemClipboardRepository.observeChanges().collect { observation ->
                val message = observation.data
                if (preferences?.getGeneralSettings()?.automaticSyncPaused == true) return@collect
                if (!message.isSyncableText() &&
                    !(message is CopiedData.Image && preferences?.getGeneralSettings()?.clipboardImagesEnabled == true)
                ) return@collect
                val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
                val key = message.normalizedClipboardKey()

                if (observation.isRemote || !observation.shouldSync) return@collect
                val eventId = observation.eventId
                if (eventId == null && key == suppressOutboundKey && now <= suppressOutboundUntilMs) return@collect
                if (eventId == null && key == lastOutboundKey && now - lastOutboundAtMs <= OUTBOUND_DEDUP_WINDOW_MS) return@collect
                if (eventId != null && eventId in sentEventIds) return@collect

                (if (eventId == null) server.sendCopiedDataWebSocket(message) else server.sendCopiedDataWebSocket(message, eventId))
                    .onSuccess {
                        lastOutboundKey = key
                        lastOutboundAtMs = now
                        if (eventId != null) rememberBounded(sentEventIds, eventId)
                    }
            }
        }


        launch {
            eventFlow.collect { event ->
                when (event) {
                    is ServerEvent.AddedDevice -> {
                        deviceRepository.saveDevice(event.deviceData)
                    }

                    is ServerEvent.ReceivedCopiedData -> {
                        if (preferences?.getGeneralSettings()?.automaticSyncPaused == true && event.saveHistory) {
                            event.deliveryReceipt?.complete(false)
                            return@collect
                        }
                        val eventKey = event.sourceDeviceId?.let { source -> event.eventId?.let { source to it } }
                        if (eventKey != null && eventKey in receivedEventIds) {
                            event.deliveryReceipt?.complete(true)
                            return@collect
                        }
                        if (eventKey != null && eventKey in receivedEventIdsInFlight) return@collect

                        val previousSuppressKey = suppressOutboundKey
                        val previousSuppressUntilMs = suppressOutboundUntilMs
                        suppressOutboundKey = event.copiedData.normalizedClipboardKey()
                        suppressOutboundUntilMs = kotlin.time.Clock.System.now().toEpochMilliseconds() + SUPPRESS_OUTBOUND_WINDOW_MS
                        if (eventKey != null) receivedEventIdsInFlight += eventKey
                        var writeSucceeded = false
                        try {
                            if (event.saveHistory) {
                                systemClipboardRepository.setData(event.copiedData, event.sourceDeviceId, event.eventId)
                            } else {
                                systemClipboardRepository.setTransientData(event.copiedData)
                            }
                            writeSucceeded = true
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Throwable) {
                        } finally {
                            if (eventKey != null) {
                                receivedEventIdsInFlight -= eventKey
                                if (writeSucceeded) rememberBounded(receivedEventIds, eventKey)
                            }
                            event.deliveryReceipt?.complete(writeSucceeded)
                            if (!writeSucceeded) {
                                suppressOutboundKey = previousSuppressKey
                                suppressOutboundUntilMs = previousSuppressUntilMs
                            }
                        }
                    }

                    is ServerEvent.ReceivedNotification -> {
                        if (preferences?.getGeneralSettings()?.automaticSyncPaused == true ||
                            preferences?.getNotificationRule(event.notification.packageName) == ApplicationNotificationRule.OFF) return@collect
                        val expectedClipboardRevision = systemClipboardRepository.clipboardRevision()
                        notificationRepository.upsert(event.notification)
                        authorizationCodeCopier.copyIfPresent(
                            event.notification,
                            kotlin.time.Clock.System.now().toEpochMilliseconds(),
                            expectedRevision = expectedClipboardRevision,
                            suppressOutbound = { data ->
                                suppressOutboundKey = data.normalizedClipboardKey()
                                suppressOutboundUntilMs = kotlin.time.Clock.System.now().toEpochMilliseconds() + SUPPRESS_OUTBOUND_WINDOW_MS
                            },
                        )
                    }

                    is ServerEvent.RemovedNotification -> {
                        notificationRepository.markRemoved(
                            deviceId = event.deviceId,
                            notificationKey = event.removal.notificationKey,
                            removedAt = event.removal.removedAt,
                        )
                    }

                    is ServerEvent.ReceivedNotificationSnapshot -> {
                        if (preferences?.getGeneralSettings()?.automaticSyncPaused == true) return@collect
                        notificationRepository.reconcileActive(
                            deviceId = event.deviceId,
                            activeKeys = event.snapshot.activeKeys,
                            capturedAt = event.snapshot.capturedAt,
                        )
                    }
                }
            }
        }

        return@coroutineScope stateFlow
    }

    companion object {
        private const val SUPPRESS_OUTBOUND_WINDOW_MS = 3_000L
        private const val OUTBOUND_DEDUP_WINDOW_MS = 2_000L
    }
}

private fun CopiedData.isSyncableText(): Boolean {
    return this is CopiedData.Text || this is CopiedData.FormattedText
}

private fun <T> rememberBounded(values: LinkedHashSet<T>, value: T) {
    values.remove(value)
    values.add(value)
    if (values.size > MAX_REMEMBERED_EVENTS) values.remove(values.first())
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

private const val MAX_REMEMBERED_EVENTS = 512
