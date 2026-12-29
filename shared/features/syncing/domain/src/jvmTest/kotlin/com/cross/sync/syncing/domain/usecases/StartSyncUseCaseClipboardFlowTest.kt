package com.cross.sync.syncing.domain.usecases

import com.cross.sync.clipboard.domain.entity.ClipboardWriteOutcome
import com.cross.sync.clipboard.domain.entity.Category
import com.cross.sync.clipboard.domain.entity.ClipboardObservation
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import com.cross.sync.clipboard.domain.repository.SystemClipboardRepository
import com.cross.sync.clipboard.domain.usecase.AddCopiedDataUseCase
import com.cross.sync.clipboard.domain.usecase.InitClipboardManagerUseCase
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.notifications.domain.repository.NotificationRepository
import com.cross.sync.syncing.domain.entity.DeviceData
import com.cross.sync.syncing.domain.entity.PairingState
import com.cross.sync.syncing.domain.entity.ServerEvent
import com.cross.sync.syncing.domain.entity.ServerState
import com.cross.sync.syncing.domain.repository.ClipboardServer
import com.cross.sync.syncing.domain.repository.DeviceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartSyncUseCaseClipboardFlowTest {
    @Test
    fun manualClipboardWriteIsSentAndSavedToHistory() = runBlocking {
        withSync { server, clipboard, history ->
            clipboard.write("manual")
            await { server.sent.size == 1 && history.items.size == 1 }

            assertEquals("manual", (server.sent.single() as CopiedData.Text).text)
            assertEquals("manual", (history.items.single() as CopiedData.Text).text)
        }
    }

    @Test
    fun restoringAnItemFromHistoryWritesAndSendsIt() = runBlocking {
        withSync { server, clipboard, history ->
            val saved = text("history")
            history.items += saved
            AddCopiedDataUseCase(clipboard, history)(saved.id)
            await { server.sent.size == 1 && history.items.size == 2 }

            assertEquals("history", (server.sent.single() as CopiedData.Text).text)
            assertEquals("history", (clipboard.state.value as CopiedData.Text).text)
        }
    }

    @Test
    fun incomingClipboardEventIsWrittenAndSavedWithoutEcho() = runBlocking {
        withSync { server, clipboard, history ->
            val incoming = text("phone")
            server.events.emit(ServerEvent.ReceivedCopiedData(incoming))
            await { clipboard.writes.size == 1 && history.items.size == 1 }

            assertEquals(incoming, clipboard.state.value)
            assertTrue(server.sent.isEmpty())
        }
    }

    @Test
    fun notificationCodeIsWrittenAndSavedWithoutEcho() = runBlocking {
        withSync { server, clipboard, history ->
            server.events.emit(
                ServerEvent.ReceivedNotification(
                    deviceId = "phone",
                    notification = notification(),
                ),
            )
            await { clipboard.writes.size == 1 && history.items.size == 1 }

            assertEquals("012345", (clipboard.state.value as CopiedData.Text).text)
            assertEquals("012345", (history.items.single() as CopiedData.Text).text)
            assertTrue(server.sent.isEmpty())
        }
    }

    @Test
    fun duplicateIncomingEventDoesNotCreateAnOutboundLoopOrHistoryDuplicate() = runBlocking {
        withSync { server, clipboard, history ->
            val incoming = text("repeated")
            val firstReceipt = CompletableDeferred<Boolean>()
            val retryReceipt = CompletableDeferred<Boolean>()
            server.events.emit(
                ServerEvent.ReceivedCopiedData(
                    incoming,
                    eventId = "event-1",
                    sourceDeviceId = "phone",
                    deliveryReceipt = firstReceipt,
                )
            )
            await { firstReceipt.isCompleted }
            server.events.emit(
                ServerEvent.ReceivedCopiedData(
                    incoming,
                    eventId = "event-1",
                    sourceDeviceId = "phone",
                    deliveryReceipt = retryReceipt,
                )
            )
            await { retryReceipt.isCompleted }
            await { clipboard.writes.size == 1 && history.items.isNotEmpty() }
            delay(50)

            assertEquals(1, clipboard.writes.size)
            assertEquals(1, history.items.size)
            assertTrue(firstReceipt.await())
            assertTrue(retryReceipt.await())
            assertTrue(server.sent.isEmpty())
        }
    }

    @Test
    fun rapidDistinctManualWritesRemainDistinctOutboundEvents() = runBlocking {
        withSync { server, clipboard, _ ->
            clipboard.write("first")
            clipboard.write("second")
            await { server.sent.size == 2 }

            assertEquals(listOf("first", "second"), server.sent.map { (it as CopiedData.Text).text })
        }
    }

    @Test
    fun equalManualClipboardValuesWithDistinctRevisionsAreSentAsNewEvents() = runBlocking {
        withSync { server, clipboard, _ ->
            clipboard.write("same")
            await { server.sent.size == 1 }
            clipboard.write("same")
            await { server.sent.size == 2 }
            assertEquals(listOf("revision-1", "revision-2"), server.sentEventIds)
        }
    }

    @Test
    fun manualRecopyOfRemoteTextWithNewRevisionIsSent() = runBlocking {
        withSync { server, clipboard, _ ->
            server.events.emit(ServerEvent.ReceivedCopiedData(text("same"), eventId = "remote-same", sourceDeviceId = "phone"))
            await { clipboard.writes.size == 1 }
            clipboard.write("same")
            await { server.sent.size == 1 }

            assertEquals(listOf("revision-2"), server.sentEventIds)
        }
    }

    @Test
    fun remoteEchoIsNotSentAfterLegacySuppressionWindowExpires() = runBlocking {
        withSync { server, clipboard, _ ->
            server.events.emit(ServerEvent.ReceivedCopiedData(text("remote"), eventId = "remote-1", sourceDeviceId = "phone"))
            await { clipboard.writes.isNotEmpty() }
            delay(3_100)

            assertTrue(server.sent.isEmpty())
        }
    }

    @Test
    fun clipboardWriteFailureDoesNotRememberRemoteEventId() = runBlocking {
        withSync { server, clipboard, _ ->
            var attempts = 0
            clipboard.beforeWrite = {
                attempts++
                if (attempts == 1) error("clipboard preparation failed")
            }
            val firstReceipt = CompletableDeferred<Boolean>()
            server.events.emit(
                ServerEvent.ReceivedCopiedData(
                    text("retry"),
                    eventId = "retry-event",
                    sourceDeviceId = "phone",
                    deliveryReceipt = firstReceipt,
                )
            )
            await { attempts == 1 }
            await { firstReceipt.isCompleted }
            val retryReceipt = CompletableDeferred<Boolean>()
            server.events.emit(
                ServerEvent.ReceivedCopiedData(
                    text("retry"),
                    eventId = "retry-event",
                    sourceDeviceId = "phone",
                    deliveryReceipt = retryReceipt,
                )
            )
            await { clipboard.writes.size == 1 }
            await { retryReceipt.isCompleted }

            assertEquals(2, attempts)
            assertFalse(firstReceipt.await())
            assertTrue(retryReceipt.await())
            assertTrue(server.sent.isEmpty())
        }
    }

    @Test
    fun delayedAutomaticCodeCopyDoesNotReplaceNewerManualClipboardContent() = runBlocking {
        withSync { server, clipboard, _ ->
            val autoCopyStarted = CompletableDeferred<Unit>()
            val finishAutoCopy = CompletableDeferred<Unit>()
            clipboard.beforeWrite = { data ->
                if (data is CopiedData.Text && data.text == "012345") {
                    autoCopyStarted.complete(Unit)
                    finishAutoCopy.await()
                }
            }
            val eventJob = CoroutineScope(currentCoroutineContext()).launch {
                server.events.emit(
                    ServerEvent.ReceivedNotification(
                        deviceId = "phone",
                        notification = notification(),
                    ),
                )
            }

            withTimeout(1_000) { autoCopyStarted.await() }
            clipboard.write("newer manual content")
            finishAutoCopy.complete(Unit)
            eventJob.join()

            await { clipboard.writes.size == 1 }
            assertEquals("newer manual content", (clipboard.state.value as CopiedData.Text).text)
        }
    }

    private suspend fun withSync(
        test: suspend (FakeServer, FakeClipboard, FakeHistory) -> Unit,
    ) {
        val server = FakeServer()
        val clipboard = FakeClipboard()
        val history = FakeHistory()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val sync = StartSyncUseCase(server, clipboard, history, FakeDevices(), FakeNotifications())
        val syncJob = scope.launch { sync() }
        val historyJob = scope.launch { InitClipboardManagerUseCase(history, clipboard)() }
        try {
            test(server, clipboard, history)
        } finally {
            syncJob.cancelAndJoin()
            historyJob.cancelAndJoin()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(1_000) {
            while (!condition()) delay(1)
        }
    }

    private fun text(value: String) = CopiedData.Text(
        id = value.hashCode().toLong(),
        text = value,
        applicationId = "test",
    )

    private fun notification() = SyncedNotification(
        deviceId = "phone",
        notificationKey = "otp",
        packageName = "test.app",
        appName = "Test",
        title = "",
        body = "Code: 012345",
        postedAt = System.currentTimeMillis(),
        updatedAt = System.currentTimeMillis(),
    )

    private class FakeServer : ClipboardServer {
        val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 8)
        val sent = mutableListOf<CopiedData>()
        val sentEventIds = mutableListOf<String>()
        private val state = MutableStateFlow<ServerState>(ServerState.Started(port = 33333))
        override fun start(): Pair<StateFlow<ServerState>, SharedFlow<ServerEvent>> = state to events
        override fun stop() = Unit
        override fun startPairing(): StateFlow<PairingState> = MutableStateFlow(PairingState.Idle())
        override suspend fun sendCopiedDataWebSocket(message: CopiedData): Result<Unit> {
            sent += message
            return Result.success(Unit)
        }
        override suspend fun sendCopiedDataWebSocket(message: CopiedData, eventId: String): Result<Unit> {
            sent += message
            sentEventIds += eventId
            return Result.success(Unit)
        }
        override suspend fun sendNotificationAction(
            action: com.cross.sync.notifications.domain.entity.NotificationActionRequest,
        ): Result<Unit> = Result.success(Unit)
        override fun observeServerState(): StateFlow<ServerState> = state
        override fun observeServerEvent(): SharedFlow<ServerEvent> = events
        override fun observePairingState(): StateFlow<PairingState?> = MutableStateFlow(null)
    }

    private inner class FakeClipboard : SystemClipboardRepository {
        val state = MutableStateFlow<CopiedData?>(null)
        private val changes = MutableSharedFlow<ClipboardObservation>(replay = 1, extraBufferCapacity = 8)
        val writes = mutableListOf<CopiedData>()
        private var revision = 0
        var beforeWrite: suspend (CopiedData) -> Unit = {}
        override suspend fun setData(copiedData: CopiedData) {
            writeData(copiedData, shouldSync = true, sourceDeviceId = null, eventId = "revision-${revision + 1}", isRemote = false)
        }
        override suspend fun setData(copiedData: CopiedData, shouldSync: Boolean) {
            writeData(copiedData, shouldSync, sourceDeviceId = null, eventId = "revision-${revision + 1}", isRemote = false)
        }
        override suspend fun setData(copiedData: CopiedData, sourceDeviceId: String?, eventId: String?) {
            writeData(copiedData, shouldSync = false, sourceDeviceId, eventId, isRemote = true)
        }
        override suspend fun clipboardRevision(): Long = revision.toLong()
        override suspend fun setDataIfRevision(copiedData: CopiedData, expectedRevision: Long): ClipboardWriteOutcome {
            beforeWrite(copiedData)
            val currentRevision = revision.toLong()
            if (currentRevision != expectedRevision) return ClipboardWriteOutcome.RevisionChanged(currentRevision)
            writeData(copiedData, shouldSync = false, sourceDeviceId = null, eventId = "revision-${revision + 1}", isRemote = false, callBeforeWrite = false)
            return ClipboardWriteOutcome.Written(revision.toLong())
        }
        private suspend fun writeData(
            copiedData: CopiedData,
            shouldSync: Boolean,
            sourceDeviceId: String?,
            eventId: String?,
            isRemote: Boolean,
            callBeforeWrite: Boolean = true,
        ) {
            if (callBeforeWrite) beforeWrite(copiedData)
            writes += copiedData
            state.value = copiedData
            revision++
            changes.emit(ClipboardObservation(copiedData, revision.toLong(), eventId, sourceDeviceId, isRemote, shouldSync))
        }
        suspend fun write(value: String) = setData(text(value))
        override suspend fun getData(): CopiedData? = state.value
        override fun observeData(): StateFlow<CopiedData?> = state
        override fun observeChanges(): Flow<ClipboardObservation> = changes
        override fun initClipboardManager(): StateFlow<CopiedData?> = state
    }

    private class FakeHistory : LocalClipboardRepository {
        val items = mutableListOf<CopiedData>()
        override suspend fun addCopiedData(copiedData: CopiedData) { items += copiedData }
        override suspend fun getLastCopiedData(): CopiedData? = items.lastOrNull()
        override suspend fun getCopiedDataById(id: Long): CopiedData? = items.firstOrNull { it.id == id }
        override suspend fun deleteCopiedDataById(id: Long) { items.removeAll { it.id == id } }
        override suspend fun addCategory(category: Category) = Unit
        override suspend fun updateCategory(category: Category) = Unit
        override suspend fun getCategoryById(id: Long): Category? = null
        override suspend fun deleteCategoryById(id: Long) = Unit
        override suspend fun addCopiedDataToCategory(copiedDataId: Long, categoryId: Long) = Unit
        override suspend fun moveCopiedDataToCategory(copiedDataId: Long, fromCategoryId: Long?, toCategoryId: Long) = Unit
        override suspend fun getAllCopiedData(): List<CopiedData> = items.toList()
        override suspend fun clearAllCopiedDataInCategory(categoryId: Long?) = Unit
        override suspend fun clearUncategorizedCopiedData() = Unit
        override suspend fun clearCopiedDataOlderThan(olderThanEpochMillis: Long) = Unit
        override fun observeCopiedData(): Flow<List<CopiedData>> = MutableStateFlow(items)
        override fun observeCopiedDataByCategory(categoryId: Long): Flow<List<CopiedData>> = MutableStateFlow(emptyList())
        override fun observeUncategorizedCopiedData(): Flow<List<CopiedData>> = MutableStateFlow(items)
        override fun observeCategories(): Flow<List<Category>> = MutableStateFlow(emptyList())
    }

    private class FakeDevices : DeviceRepository {
        override suspend fun saveDevice(deviceData: DeviceData) = Unit
        override suspend fun getDeviceById(id: String?): DeviceData? = null
        override suspend fun deleteDevice(id: String) = Unit
        override fun observeDevices(): Flow<List<DeviceData>> = MutableStateFlow(emptyList())
    }

    private class FakeNotifications : NotificationRepository {
        override suspend fun upsert(notification: SyncedNotification) = Unit
        override suspend fun markRemoved(deviceId: String, notificationKey: String, removedAt: Long) = Unit
        override suspend fun markRead(deviceId: String, notificationKey: String) = Unit
        override suspend fun dismiss(deviceId: String, notificationKey: String) = Unit
        override suspend fun reconcileActive(deviceId: String, activeKeys: List<String>, capturedAt: Long) = Unit
        override suspend fun clear() = Unit
        override suspend fun clearHistoryBefore(olderThanEpochMillis: Long) = Unit
        override fun observeNotifications(): Flow<List<SyncedNotification>> = MutableStateFlow(emptyList())
        override fun observeActiveNotifications(): Flow<List<SyncedNotification>> = MutableStateFlow(emptyList())
        override fun observeLastSyncAt(): Flow<Long?> = MutableStateFlow(null)
    }
}
