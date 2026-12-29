package com.cross.sync.core.db.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "notification_sync_state")
data class NotificationSyncStateEntity(
    @PrimaryKey val deviceId: String,
    val lastSyncedAt: Long,
)
