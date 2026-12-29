package com.cross.sync.syncing.domain.repository

import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.notifications.domain.entity.NotificationRemoval
import com.cross.sync.notifications.domain.entity.NotificationSnapshot
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.syncing.domain.entity.ClientConnectState
import kotlinx.coroutines.flow.Flow

class ClipboardDeliveryRejectedException : Exception("Mac could not write the clipboard value")

interface SyncRepository {
    suspend fun pairToServer(
        deviceId: String,
        deviceName: String,
        qrConnectionConfig: String
    ): Result<Unit>

    suspend fun connect(): Result<Flow<ClientConnectState>>

    /** Requests a fresh connection after an unconfirmed manual delivery. */
    suspend fun reconnect(): Result<Flow<ClientConnectState>> = connect()

    suspend fun sendCopiedData(data: CopiedData): Result<Unit>
    /** Returns true only when the Mac confirmed its clipboard write; false means the server is legacy. */
    suspend fun sendPrivateCopiedData(data: CopiedData, eventId: String): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Private delivery is unavailable"))
    suspend fun sendCopiedDataAwaitingAcknowledgement(data: CopiedData, eventId: String): Result<Boolean> =
        sendCopiedData(data).map { false }
    suspend fun sendNotification(notification: SyncedNotification): Result<Unit>
    suspend fun removeNotification(removal: NotificationRemoval): Result<Unit>
    suspend fun sendNotificationSnapshot(snapshot: NotificationSnapshot): Result<Unit>

    fun disconnect(): Result<Unit>
}
