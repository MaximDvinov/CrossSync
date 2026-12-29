package com.cross.sync.notifications.presentation

import androidx.lifecycle.viewModelScope
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.notifications.domain.entity.NotificationAction
import com.cross.sync.notifications.domain.entity.NotificationActionRequest
import com.cross.sync.notifications.domain.entity.NotificationKind
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.notifications.domain.repository.NotificationRepository
import com.cross.sync.notifications.domain.usecase.ClearNotificationHistoryUseCase
import com.cross.sync.notifications.domain.usecase.DismissNotificationUseCase
import com.cross.sync.notifications.domain.usecase.MarkNotificationReadUseCase
import com.cross.sync.notifications.domain.usecase.ObserveNotificationsUseCase
import com.cross.sync.syncing.domain.entity.PairingState
import com.cross.sync.syncing.domain.entity.ServerEvent
import com.cross.sync.syncing.domain.entity.ServerState
import com.cross.sync.syncing.domain.repository.ClipboardServer
import com.cross.sync.syncing.domain.usecases.SendNotificationActionUseCase
import com.cross.sync.syncing.domain.usecases.ObserveConnectedDeviceIdsUseCase
import com.cross.sync.syncing.domain.entity.NotificationActionUnavailableException
import com.cross.sync.syncing.domain.entity.NotificationActionOutcomeUnknownException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationViewModelTest {
    @Test
    fun notificationReplyStatusIsPerDeviceAndAttemptAndOnlySocketWriteSuccessCanClearDraft() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeRepository()
        val call = repository.notifications.value.single()
        val second = call.copy(deviceId = "tablet", notificationKey = "message")
        val third = call.copy(deviceId = "laptop", notificationKey = "email")
        repository.notifications.value = listOf(call, second, third)
        val server = FakeServer(result = { request ->
            when (request.deviceId) {
                "phone" -> Result.success(Unit)
                "tablet" -> Result.failure(NotificationActionUnavailableException("tablet"))
                else -> Result.failure(NotificationActionOutcomeUnknownException("laptop", IllegalStateException("socket failed")))
            }
        })
        server.connectedDeviceIds.value = setOf("phone", "laptop")
        val viewModel = viewModel(repository, server)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        try {
            runCurrent()
            assertEquals(setOf("phone", "laptop"), viewModel.state.value.connectedDeviceIds)

            viewModel.reply(call, 0, "  sent text  ", "attempt-phone")
            advanceUntilIdle()
            val sent = viewModel.state.value.replyOutcomes.getValue("phone:call")
            assertEquals("attempt-phone", sent.attemptId)
            assertEquals("sent text", sent.submittedText)
            assertEquals(NotificationReplyStatus.SOCKET_WRITE_SUCCEEDED, sent.status)
            assertTrue(sent.matchesSuccessfulDraft("attempt-phone", "sent text"))
            assertFalse(sent.matchesSuccessfulDraft("older-attempt", "sent text"))
            assertFalse(sent.matchesSuccessfulDraft("attempt-phone", "edited text"))

            viewModel.reply(second, 0, "keep offline draft", "attempt-tablet")
            advanceUntilIdle()
            val unavailable = viewModel.state.value.replyOutcomes.getValue("tablet:message")
            assertEquals(NotificationReplyStatus.NOT_SENT, unavailable.status)
            assertEquals("keep offline draft", unavailable.submittedText)
            assertFalse(unavailable.matchesSuccessfulDraft("attempt-tablet", "keep offline draft"))
            assertEquals(NotificationReplyStatus.SOCKET_WRITE_SUCCEEDED, viewModel.state.value.replyOutcomes.getValue("phone:call").status)

            viewModel.reply(third, 0, "check before retry", "attempt-laptop")
            advanceUntilIdle()
            val unknown = viewModel.state.value.replyOutcomes.getValue("laptop:email")
            assertEquals(NotificationReplyStatus.UNKNOWN, unknown.status)
            assertEquals("check before retry", unknown.submittedText)
            assertTrue(unknown.message?.contains("Check the phone") == true)
            assertFalse(unknown.matchesSuccessfulDraft("attempt-laptop", "check before retry"))
            assertEquals(listOf("phone", "tablet", "laptop"), server.requests.map { it.deviceId })
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun offlineDismissalArchivesLocallyWithoutReportingFailure() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeRepository()
        val server = FakeServer()
        val viewModel = viewModel(repository, server)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        try {
            viewModel.dismiss(repository.notifications.value.single())
            advanceUntilIdle()
            val stored = viewModel.state.value.notifications.single()
            assertFalse(stored.isActive)
            assertTrue(stored.isRead)
            assertNull(viewModel.state.value.actionError)
            assertTrue(viewModel.state.value.pendingActions.isEmpty())
            assertEquals(NotificationAction.Dismiss, server.requests.single().action)
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun failedCallActionKeepsCallActiveAndRapidDoubleClickSendsOneCommand() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeRepository()
        val server = FakeServer(CompletableDeferred())
        val viewModel = viewModel(repository, server)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        try {
            val call = repository.notifications.value.single()
            viewModel.invoke(call, 1)
            viewModel.invoke(call, 1)
            advanceUntilIdle()
            assertEquals(1, server.requests.size)
            assertEquals(NotificationAction.Invoke(1), server.requests.single().action)
            assertTrue(viewModel.state.value.notifications.single().isActive)
            assertEquals(setOf("phone:call"), viewModel.state.value.pendingActions)

            server.gate?.complete(Unit)
            advanceUntilIdle()
            assertEquals("Android device is offline", viewModel.state.value.actionError)
            assertTrue(viewModel.state.value.pendingActions.isEmpty())
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun historyIsReleasedWhenScreenClosesAndPopupActionsDoNotLoadIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeRepository()
        val server = FakeServer(CompletableDeferred())
        val viewModel = viewModel(repository, server)
        try {
            val popup = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.actions.collect {}
            }
            runCurrent()
            assertEquals(0, repository.notifications.subscriptionCount.value)

            val screen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.state.collect {}
            }
            runCurrent()
            assertEquals(1, repository.notifications.subscriptionCount.value)
            assertEquals(1, viewModel.state.value.notifications.size)
            repository.lastSyncAt.value = 123L
            runCurrent()
            assertEquals(123L, viewModel.state.value.lastSyncAtEpochMillis)
            assertTrue(viewModel.state.value.isLoaded)

            screen.cancel()
            runCurrent()
            assertEquals(0, repository.notifications.subscriptionCount.value)
            assertTrue(viewModel.state.value.notifications.isEmpty())
            assertFalse(viewModel.state.value.isLoaded)

            val reopenedScreen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.state.collect {}
            }
            runCurrent()
            assertEquals(1, viewModel.state.value.notifications.size)
            assertEquals(123L, viewModel.state.value.lastSyncAtEpochMillis)
            assertTrue(viewModel.state.value.isLoaded)
            reopenedScreen.cancel()
            runCurrent()

            // Closing a popup must not cancel its pending phone command.
            viewModel.invoke(repository.notifications.value.single(), 1)
            runCurrent()
            popup.cancel()
            server.gate?.complete(Unit)
            runCurrent()
            assertEquals(1, server.requests.size)
            assertEquals("Android device is offline", viewModel.actions.value.actionError)
            assertTrue(viewModel.actions.value.pendingActions.isEmpty())
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    private fun viewModel(repository: NotificationRepository, server: FakeServer) = NotificationViewModel(
        ObserveNotificationsUseCase(repository),
        MarkNotificationReadUseCase(repository),
        ClearNotificationHistoryUseCase(repository),
        SendNotificationActionUseCase(server),
        DismissNotificationUseCase(repository),
        ObserveConnectedDeviceIdsUseCase(server),
    )

    private class FakeRepository : NotificationRepository {
        val lastSyncAt = MutableStateFlow<Long?>(null)
        val notifications = MutableStateFlow(listOf(SyncedNotification(
            deviceId = "phone", notificationKey = "call", packageName = "phone.app",
            appName = "Phone", title = "Incoming call", body = "Caller",
            postedAt = 1, updatedAt = 1, kind = NotificationKind.Call,
        )))
        override fun observeNotifications() = notifications
        override fun observeActiveNotifications() = notifications.map { list -> list.filter { it.isActive } }
        override fun observeLastSyncAt() = lastSyncAt
        override suspend fun dismiss(deviceId: String, notificationKey: String) {
            notifications.value = notifications.value.map { it.copy(isActive = false, isRead = true) }
        }
        override suspend fun markRead(deviceId: String, notificationKey: String) {
            notifications.value = notifications.value.map { it.copy(isRead = true) }
        }
        override suspend fun upsert(notification: SyncedNotification) = error("Unused")
        override suspend fun markRemoved(deviceId: String, notificationKey: String, removedAt: Long) = error("Unused")
        override suspend fun reconcileActive(deviceId: String, activeKeys: List<String>, capturedAt: Long) = error("Unused")
        override suspend fun clear() = error("Unused")
        override suspend fun clearHistoryBefore(olderThanEpochMillis: Long) = error("Unused")
    }

    private class FakeServer(
        val gate: CompletableDeferred<Unit>? = null,
        private val result: suspend (NotificationActionRequest) -> Result<Unit> = {
            Result.failure(IllegalStateException("Android device is offline"))
        },
    ) : ClipboardServer {
        val requests = mutableListOf<NotificationActionRequest>()
        val connectedDeviceIds = MutableStateFlow<Set<String>>(emptySet())
        override suspend fun sendNotificationAction(action: NotificationActionRequest): Result<Unit> {
            requests += action
            gate?.await()
            return result(action)
        }
        override fun start(): Pair<StateFlow<ServerState>, SharedFlow<ServerEvent>> = error("Unused")
        override fun stop() = Unit
        override fun startPairing(): StateFlow<PairingState> = error("Unused")
        override suspend fun sendCopiedDataWebSocket(message: CopiedData): Result<Unit> = error("Unused")
        override fun observeServerState(): StateFlow<ServerState> = error("Unused")
        override fun observeConnectedDeviceIds(): StateFlow<Set<String>> = connectedDeviceIds
        override fun observeServerEvent(): SharedFlow<ServerEvent> = error("Unused")
        override fun observePairingState(): StateFlow<PairingState?> = error("Unused")
    }
}
