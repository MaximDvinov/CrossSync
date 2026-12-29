package com.cross.sync.syncing.runtime

import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.notifications.domain.entity.isLiveUpdate
import com.cross.sync.notifications.domain.entity.currentLiveUpdate
import com.cross.sync.setting.domain.ApplicationNotificationRule
import com.cross.sync.setting.domain.DesktopNotificationDelivery

/** Shared delivery policy. Platform code only renders the resulting effects. */
class NotificationDeliveryCoordinator(
    private val delivery: () -> DesktopNotificationDelivery,
    private val system: (SyncedNotification) -> Unit,
    private val popup: (SyncedNotification) -> Unit,
    private val hide: (String) -> Unit,
    private val liveUpdate: (SyncedNotification?) -> Unit = {},
    private val rule: (String) -> ApplicationNotificationRule = { ApplicationNotificationRule.BANNER_AND_HISTORY },
) {
    private var initialized = false
    private val delivered = mutableMapOf<String, Long>()
    fun onChanged(notifications: List<SyncedNotification>) {
        liveUpdate(notifications.filter { rule(it.packageName) == ApplicationNotificationRule.BANNER_AND_HISTORY }.currentLiveUpdate())
        val active = notifications.filter { it.isActive && !it.isLiveUpdate }
        val ids = active.mapTo(mutableSetOf()) { key(it) }
        if (initialized) {
            delivered.keys.filterNot(ids::contains).forEach(hide)
            val mode = delivery()
            active.filter { delivered[key(it)] != it.updatedAt }.forEach {
                if (rule(it.packageName) == ApplicationNotificationRule.BANNER_AND_HISTORY) {
                    if (mode.showsSystem) system(it)
                    if (mode.showsPopup) popup(it)
                }
            }
        }
        delivered.clear()
        active.forEach { delivered[key(it)] = it.updatedAt }
        initialized = true
    }
    private fun key(notification: SyncedNotification) = "${notification.deviceId}:${notification.notificationKey}"
}
