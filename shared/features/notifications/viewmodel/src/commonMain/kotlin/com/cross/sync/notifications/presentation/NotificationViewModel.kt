package com.cross.sync.notifications.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cross.sync.notifications.domain.entity.NotificationAction
import com.cross.sync.notifications.domain.entity.NotificationActionRequest
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.notifications.domain.usecase.MarkNotificationReadUseCase
import com.cross.sync.notifications.domain.usecase.DismissNotificationUseCase
import com.cross.sync.notifications.domain.usecase.ClearNotificationHistoryUseCase
import com.cross.sync.notifications.domain.usecase.ObserveNotificationsUseCase
import com.cross.sync.syncing.domain.usecases.SendNotificationActionUseCase
import com.cross.sync.syncing.domain.usecases.ObserveConnectedDeviceIdsUseCase
import com.cross.sync.syncing.domain.entity.NotificationActionNotSentException
import com.cross.sync.syncing.domain.entity.NotificationActionOutcomeUnknownException
import com.cross.sync.syncing.domain.entity.NotificationActionUnavailableException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class NotificationState(
    val notifications: List<SyncedNotification> = emptyList(),
    val actionError: String? = null,
    val pendingActions: Set<String> = emptySet(),
    val lastSyncAtEpochMillis: Long = 0L,
    val isLoaded: Boolean = false,
    val connectedDeviceIds: Set<String> = emptySet(),
    val replyOutcomes: Map<String, NotificationReplyOutcome> = emptyMap(),
)

enum class NotificationReplyStatus {
    SENDING,
    SOCKET_WRITE_SUCCEEDED,
    NOT_SENT,
    UNKNOWN,
}

data class NotificationReplyOutcome(
    val attemptId: String,
    val submittedText: String,
    val status: NotificationReplyStatus,
    val message: String? = null,
) {
    fun matchesSuccessfulDraft(attemptId: String, text: String): Boolean =
        this.attemptId == attemptId && submittedText == text && status == NotificationReplyStatus.SOCKET_WRITE_SUCCEEDED
}

data class NotificationActionState(
    val actionError: String? = null,
    val pendingActions: Set<String> = emptySet(),
    val connectedDeviceIds: Set<String> = emptySet(),
    val replyOutcomes: Map<String, NotificationReplyOutcome> = emptyMap(),
)

class NotificationViewModel(
    observeNotifications: ObserveNotificationsUseCase,
    private val markRead: MarkNotificationReadUseCase,
    private val clearNotificationHistory: ClearNotificationHistoryUseCase,
    private val sendAction: SendNotificationActionUseCase,
    private val dismissLocally: DismissNotificationUseCase,
    observeConnectedDeviceIds: ObserveConnectedDeviceIdsUseCase,
) : ViewModel() {
    private val _actions = MutableStateFlow(NotificationActionState())
    init {
        viewModelScope.launch {
            observeConnectedDeviceIds().collect { connectedIds ->
                _actions.update { it.copy(connectedDeviceIds = connectedIds) }
            }
        }
    }
    // Popup actions do not need to load the notification archive.
    val actions = _actions.asStateFlow()
    val state = combine(observeNotifications(), observeNotifications.lastSyncAt(), actions) { notifications, lastSyncAt, actions ->
        NotificationState(
            notifications = notifications,
            actionError = actions.actionError,
            pendingActions = actions.pendingActions,
            lastSyncAtEpochMillis = lastSyncAt ?: 0L,
            isLoaded = true,
            connectedDeviceIds = actions.connectedDeviceIds,
            replyOutcomes = actions.replyOutcomes,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0),
        NotificationState(),
    )

    fun dismiss(notification: SyncedNotification) = dispatch(notification, NotificationAction.Dismiss)
    fun open(notification: SyncedNotification) = dispatch(notification, NotificationAction.Open)

    fun invoke(notification: SyncedNotification, index: Int) = dispatch(
        notification,
        NotificationAction.Invoke(index),
    )

    fun reply(notification: SyncedNotification, index: Int, text: String, attemptId: String) {
        if (text.isBlank()) return
        val key = notificationKey(notification)
        if (key in _actions.value.pendingActions) return
        val submittedText = text.trim()
        val action = NotificationAction.Reply(index, submittedText)
        val sending = NotificationReplyOutcome(attemptId, submittedText, NotificationReplyStatus.SENDING)
        _actions.update {
            it.copy(
                pendingActions = it.pendingActions + key,
                replyOutcomes = it.replyOutcomes + (key to sending),
            )
        }
        viewModelScope.launch {
            try {
                try {
                    markRead(notification.deviceId, notification.notificationKey)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    setReplyOutcome(
                        key,
                        NotificationReplyOutcome(
                            attemptId,
                            submittedText,
                            NotificationReplyStatus.NOT_SENT,
                            error.message ?: "Reply was not sent. Retry when ready.",
                        ),
                    )
                    return@launch
                }

                val result = try {
                    sendAction(
                        NotificationActionRequest(
                            deviceId = notification.deviceId,
                            notificationKey = notification.notificationKey,
                            action = action,
                        ),
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Result.failure(error)
                }
                val outcome = result.fold(
                    onSuccess = {
                        NotificationReplyOutcome(
                            attemptId,
                            submittedText,
                            NotificationReplyStatus.SOCKET_WRITE_SUCCEEDED,
                            "Sent to connected device",
                        )
                    },
                    onFailure = { error ->
                        when (error) {
                            is NotificationActionUnavailableException -> NotificationReplyOutcome(
                                attemptId,
                                submittedText,
                                NotificationReplyStatus.NOT_SENT,
                                "This Android device is offline. Reconnect it and send again.",
                            )
                            is NotificationActionNotSentException -> NotificationReplyOutcome(
                                attemptId,
                                submittedText,
                                NotificationReplyStatus.NOT_SENT,
                                error.message ?: "Reply was not sent. Retry when ready.",
                            )
                            is NotificationActionOutcomeUnknownException -> NotificationReplyOutcome(
                                attemptId,
                                submittedText,
                                NotificationReplyStatus.UNKNOWN,
                                "The result is unknown. Check the phone before deciding whether to resend.",
                            )
                            else -> NotificationReplyOutcome(
                                attemptId,
                                submittedText,
                                NotificationReplyStatus.UNKNOWN,
                                "The result is unknown. Check the phone before deciding whether to resend.",
                            )
                        }
                    },
                )
                setReplyOutcome(key, outcome)
            } finally {
                _actions.update { it.copy(pendingActions = it.pendingActions - key) }
            }
        }
    }

    private fun setReplyOutcome(key: String, outcome: NotificationReplyOutcome) {
        _actions.update { current ->
            val previous = current.replyOutcomes[key]
            if (previous != null && previous.attemptId != outcome.attemptId) current
            else current.copy(replyOutcomes = current.replyOutcomes + (key to outcome))
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            try {
                clearNotificationHistory()
                _actions.update { it.copy(actionError = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _actions.update { it.copy(actionError = error.message ?: "Failed to clear notifications") }
            }
        }
    }

    private fun dispatch(notification: SyncedNotification, action: NotificationAction) {
        val key = notificationKey(notification)
        if (key in _actions.value.pendingActions) return
        _actions.update { it.copy(pendingActions = it.pendingActions + key, actionError = null) }
        viewModelScope.launch {
            try {
                if (action == NotificationAction.Dismiss) {
                    dismissLocally(notification.deviceId, notification.notificationKey)
                } else {
                    markRead(notification.deviceId, notification.notificationKey)
                }
                val result = sendAction(
                    NotificationActionRequest(
                        deviceId = notification.deviceId,
                        notificationKey = notification.notificationKey,
                        action = action,
                    )
                )
                // Local dismissal is complete even when the phone cannot be reached.
                // Call/reply failures must remain visible so the user can retry.
                if (action != NotificationAction.Dismiss) {
                    _actions.update { it.copy(actionError = result.exceptionOrNull()?.message) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _actions.update { it.copy(actionError = error.message ?: "Failed to execute notification action") }
            } finally {
                _actions.update { it.copy(pendingActions = it.pendingActions - key) }
            }
        }
    }

    private fun notificationKey(notification: SyncedNotification): String =
        "${notification.deviceId}:${notification.notificationKey}"
}
