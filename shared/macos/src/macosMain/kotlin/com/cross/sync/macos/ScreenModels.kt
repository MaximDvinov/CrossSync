package com.cross.sync.macos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.cross.sync.clipboard.presentation.ClipboardState
import com.cross.sync.clipboard.presentation.ClipboardViewModel
import com.cross.sync.clipboard.presentation.model.CategoryStable
import com.cross.sync.clipboard.presentation.model.CopiedDataStable
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.notifications.domain.usecase.ObserveNotificationsUseCase
import com.cross.sync.notifications.presentation.NotificationActionState
import com.cross.sync.notifications.presentation.NotificationState
import com.cross.sync.notifications.presentation.NotificationViewModel
import com.cross.sync.setting.presentation.DesktopSettingViewModel
import com.cross.sync.setting.presentation.SettingState
import com.cross.sync.setting.domain.DesktopNotificationDelivery
import com.cross.sync.syncing.domain.entity.PairingState
import com.cross.sync.theme.AppThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class StateSubscription internal constructor(private val job: Job) {
    fun cancel() { job.cancel() }
}

internal class ScreenOwner(private val viewModel: ViewModel) {
    private val store = ViewModelStore().apply { put("screen", viewModel) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    fun <T> watch(state: StateFlow<T>, receive: (T) -> Unit): StateSubscription {
        receive(state.value)
        return StateSubscription(scope.launch { state.collect { receive(it) } })
    }
    fun close() { scope.cancel(); store.clear() }
    suspend fun awaitClosed() {
        scope.coroutineContext[Job]?.join()
        viewModel.viewModelScope.coroutineContext[Job]?.join()
    }
}

class ClipboardScreenModel internal constructor(private val model: ClipboardViewModel, private val owner: ScreenOwner) {
    val current: ClipboardState get() = model.state.value
    fun watch(receive: (ClipboardState) -> Unit) = owner.watch(model.state, receive)
    fun selectCategory(id: Long) {
        model.selectCategory(when (id) {
            -1L -> null
            -2L -> CategoryStable.UNCATEGORIZED
            else -> current.categories.firstOrNull { it.id == id }
        })
    }
    fun searchHistory(query: String) = model.searchHistory(query)
    fun loadMoreHistory() = model.loadMoreCopiedData()
    fun copy(id: Long, completed: (String?) -> Unit) {
        copyWithRevision(id) { error, _ -> completed(error) }
    }
    fun copyWithRevision(id: Long, completed: (String?, String?) -> Unit) {
        val item = current.copiedDataList.firstOrNull { it.id == id }
        if (item == null) {
            completed("This clipboard item is no longer available", null)
            return
        }
        owner.scope.launch {
            try {
                val revision = model.copyCopiedData(item)
                completed(null, revision?.toString())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                completed(error.message ?: "Unable to copy this item", null)
            }
        }
    }
    fun delete(id: Long) { current.copiedDataList.firstOrNull { it.id == id }?.let(model::deleteCopiedData) }
    fun moveToCategory(id: Long, categoryId: Long) {
        current.copiedDataList.firstOrNull { it.id == id }?.let { model.moveCopiedDataToCategory(categoryId, it) }
    }
    fun setPinned(id: Long, pinned: Boolean) = model.setPinned(id, pinned)
    fun clear() = model.clearAll()
    fun close() = owner.close()
}

class SettingsScreenModel internal constructor(
    private val model: DesktopSettingViewModel,
    private val owner: ScreenOwner,
    private val refreshRules: () -> Unit,
    private val claimPairing: () -> Boolean,
    private val releasePairing: () -> Boolean,
) {
    val current: SettingState get() = model.state.value
    val qrCode: String? get() = (current.pairingState as? PairingState.QrCodeGenerated)?.qrCode
    val pairingConnected: Boolean get() = current.pairingState is PairingState.Connected
    val pairingError: String? get() = (current.pairingState as? PairingState.Error)?.message
    fun watch(receive: (SettingState) -> Unit) = owner.watch(model.state, receive)
    fun setTheme(value: String) = model.setThemeMode(AppThemeMode.fromStoredValue(value))
    fun setClipboardImagesEnabled(enabled: Boolean) = model.setClipboardImagesEnabled(enabled)
    fun setSyncPaused(paused: Boolean) = model.setSyncPaused(paused)
    fun setNotificationRule(packageName: String, value: String) {
        model.setNotificationRule(packageName, value)
        refreshRules()
    }
    fun setDelivery(value: String) = model.setDesktopNotificationDelivery(DesktopNotificationDelivery.fromStoredValue(value))
    fun toggleAutoStart() = model.toggleLaunchAtSystemStartup()
    fun setAutoStart(enabled: Boolean) = model.setLaunchAtSystemStartup(enabled)
    fun setRetention(days: Int) = model.setClipboardAutoClearTimeout(days)
    fun setQuickSize(size: Int) = model.setQuickAccessHistorySize(size)
    fun setNotificationRetention(days: Int) = model.setNotificationHistoryRetention(days)
    fun isCategorySynced(id: Long): Boolean = model.isCategorySynced(id)
    fun setCategorySynced(id: Long, enabled: Boolean) = model.setCategorySynced(id, enabled)
    fun addCategory(name: String) = model.addCategory(name)
    fun renameCategory(id: Long, name: String) = model.renameCategory(id, name)
    fun deleteCategory(id: Long) = model.deleteCategory(id)
    fun exclude(id: String) = model.addExcludedApplication(id)
    fun include(id: String) = model.removeExcludedApplication(id)
    fun pair(): Boolean {
        if (!claimPairing()) return false
        model.pairingDevice()
        return true
    }

    fun cancelPairing() {
        if (releasePairing()) model.qrCodeCancel()
    }
    fun unpair(id: String) = model.unpairDevice(id)
    fun close() { cancelPairing(); owner.close() }
}

class NotificationsScreenModel internal constructor(
    private val model: NotificationViewModel,
    private val owner: ScreenOwner,
    private val observeNotifications: ObserveNotificationsUseCase,
) {
    val current: NotificationState get() = model.state.value
    fun watch(receive: (NotificationState) -> Unit) = owner.watch(model.state, receive)
    fun watchActions(receive: (NotificationActionState) -> Unit) = owner.watch(model.actions, receive)
    fun dismiss(notification: SyncedNotification) = model.dismiss(notification)
    fun open(notification: SyncedNotification) = model.open(notification)
    fun invoke(notification: SyncedNotification, index: Int) = model.invoke(notification, index)
    fun reply(notification: SyncedNotification, index: Int, text: String, attemptId: String) =
        model.reply(notification, index, text, attemptId)
    fun handleSystemAction(id: String, index: Int, reply: String?, attemptId: String, onUnavailable: () -> Unit) {
        owner.scope.launch {
            val notification = try {
                observeNotifications().first().firstOrNull { NativePresentation.notificationId(it) == id }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                onUnavailable()
                return@launch
            }
            if (notification == null) {
                onUnavailable()
            } else if (reply != null) {
                model.reply(notification, index, reply, attemptId)
            } else {
                model.invoke(notification, index)
            }
        }
    }
    fun clear() = model.clearHistory()
    fun close() = owner.close()
}

object NativePresentation {
    fun date(item: CopiedDataStable): String = item.date.toString().replace('T', ' ').substringBefore('.')
    fun kind(item: CopiedDataStable): String = when (item) {
        is CopiedDataStable.Text -> "text"
        is CopiedDataStable.FormattedText -> item.mimeType.substringAfter('/')
        is CopiedDataStable.Image -> "image"
        is CopiedDataStable.File -> "files"
    }
    fun text(item: CopiedDataStable): String = when (item) {
        is CopiedDataStable.Text -> item.text
        is CopiedDataStable.FormattedText -> item.plainText
        is CopiedDataStable.Image -> item.imagePath
        is CopiedDataStable.File -> item.filePaths.joinToString("\n")
    }
    fun path(item: CopiedDataStable): String? = (item as? CopiedDataStable.Image)?.imagePath
    fun notificationId(notification: SyncedNotification) = "${notification.deviceId}:${notification.notificationKey}"
}
