package com.cross.sync.syncing.domain.entity

import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.notifications.domain.entity.NotificationRemoval
import com.cross.sync.notifications.domain.entity.NotificationSnapshot
import com.cross.sync.notifications.domain.entity.SyncedNotification
import kotlinx.coroutines.CompletableDeferred

sealed interface ServerState {
    class Starting : ServerState
    data class Started(val port: Int) : ServerState
    class Stopped : ServerState
    data class Error(
        val message: String, val throwable: Throwable
    ) : ServerState
}

sealed interface ServerEvent {
    data class AddedDevice(
        val deviceData: DeviceData
    ) : ServerEvent

    data class ReceivedCopiedData(
        val copiedData: CopiedData,
        val eventId: String? = null,
        val sourceDeviceId: String? = null,
        val deliveryReceipt: CompletableDeferred<Boolean>? = null,
        val saveHistory: Boolean = true,
    ) : ServerEvent

    data class ReceivedNotification(
        val deviceId: String,
        val notification: SyncedNotification,
    ) : ServerEvent

    data class RemovedNotification(
        val deviceId: String,
        val removal: NotificationRemoval,
    ) : ServerEvent

    data class ReceivedNotificationSnapshot(
        val deviceId: String,
        val snapshot: NotificationSnapshot,
    ) : ServerEvent
}
