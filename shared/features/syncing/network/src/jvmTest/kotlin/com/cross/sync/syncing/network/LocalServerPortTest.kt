package com.cross.sync.syncing.network

import com.cross.sync.clipboard.domain.entity.Category
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import com.cross.sync.clipboard.domain.repository.SystemClipboardRepository
import com.cross.sync.notifications.domain.entity.NotificationRemoval
import com.cross.sync.notifications.domain.entity.NotificationSnapshot
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.syncing.domain.entity.DeviceData
import com.cross.sync.syncing.domain.entity.PairingState
import com.cross.sync.syncing.domain.entity.ServerEvent
import com.cross.sync.syncing.domain.entity.ServerState
import com.cross.sync.syncing.domain.entity.ClientConnectState
import com.cross.sync.syncing.domain.entity.SyncSettingsKeys
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.application.install
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import com.cross.sync.syncing.domain.repository.DeviceRepository
import com.cross.sync.syncing.network.crypto.AesGcmCryptoEngine
import com.cross.sync.syncing.network.model.QrConnectionConfig
import com.cross.sync.syncing.network.model.DataPackage
import com.cross.sync.syncing.network.model.SyncPayloadDto
import com.cross.sync.syncing.network.model.CopiedDataDto
import com.russhwolf.settings.PropertiesSettings
import com.russhwolf.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.LinkedBlockingQueue
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString

class LocalServerPortTest {
    @Test
    fun stalledProofDoesNotLeaveClientConnecting() = runBlocking {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val server = embeddedServer(Netty, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                webSocket(SyncProofProtocol.DELIVERY_ACK_ROUTE) {
                    requests.incrementAndGet()
                    awaitCancellation()
                }
                webSocket(SyncProofProtocol.ROUTE) {
                    requests.incrementAndGet()
                    awaitCancellation()
                }
            }
        }.start(wait = false)
        val port = server.engine.resolvedConnectors().first().port
        val crypto = AesGcmCryptoEngine()
        val settings = PropertiesSettings(Properties()).apply {
            putString(SyncSettingsKeys.HOST, "127.0.0.1")
            putInt(SyncSettingsKeys.PORT, port)
        }
        val device = DeviceData("phone", "Test phone", crypto.generateKey(), "access", "refresh")
        val repository = object : DeviceRepository by TestDeviceRepository(listOf(device)) {
            override suspend fun getDeviceById(id: String?): DeviceData? = device.takeIf { id == null || id == it.id }
        }
        val client = ClipboardClient(crypto, repository, EmptyClipboardRepository, settings)
        try {
            withTimeout(25_000) { client.connect() }
            assertEquals(2, requests.get())
            assertFalse(client.observeConnectedState().value is ClientConnectState.Connecting)
        } finally {
            client.disconnect()
            server.stop(0, 1_000)
        }
    }

    @Test
    fun acknowledgedClipboardRetryAfterReconnectDoesNotEmitOrWriteAgain() = runTest {
        val crypto = AesGcmCryptoEngine()
        val device = DeviceData("phone", "Test phone", crypto.generateKey(), "access", "refresh")
        val server = createServer(
            port = 0,
            settings = PropertiesSettings(Properties()),
            deviceRepository = TestDeviceRepository(listOf(device)),
            clipboardRepository = EmptyClipboardRepository,
        )
        val receivedEvents = Channel<ServerEvent.ReceivedCopiedData>(Channel.UNLIMITED)
        val eventCollector = launch(Dispatchers.Default) {
            server.observeServerEvent().collect { event ->
                if (event is ServerEvent.ReceivedCopiedData) receivedEvents.send(event)
            }
        }
        try {
            server.start()
            val started = assertIs<ServerState.Started>(awaitStartup(server))
            val first = connectAckSocket(started.port, crypto, device)
            val payload = SyncPayloadDto.CopiedDataPayload(
                data = CopiedDataDto.TextDto(
                    id = 0,
                    text = "same manual clipboard text",
                    applicationId = null,
                ),
                eventId = "same-event-id",
            )
            sendPayload(first.socket, first.keys, payload)
            val firstEvent = withContext(Dispatchers.Default) {
                withTimeout(5_000) { receivedEvents.receive() }
            }
            assertEquals("same-event-id", firstEvent.eventId)
            assertEquals("phone", firstEvent.sourceDeviceId)
            assertTrue(firstEvent.deliveryReceipt?.complete(true) == true)
            assertEquals(true, readDeliveryAck(first.listener, first.keys, crypto).accepted)
            first.socket.abort()

            val reconnected = connectAckSocket(started.port, crypto, device)
            try {
                sendPayload(reconnected.socket, reconnected.keys, payload)
                assertEquals(true, readDeliveryAck(reconnected.listener, reconnected.keys, crypto).accepted)
                assertTrue(receivedEvents.tryReceive().isFailure)
            } finally {
                reconnected.socket.abort()
            }
        } finally {
            eventCollector.cancel()
            receivedEvents.close()
            server.stopAndJoin()
        }
    }

    @Test
    fun acknowledgedClipboardEventIdCannotBeReusedWithDifferentCompletedPayload() = runTest {
        val crypto = AesGcmCryptoEngine()
        val device = DeviceData("phone", "Test phone", crypto.generateKey(), "access", "refresh")
        val server = createServer(
            port = 0,
            settings = PropertiesSettings(Properties()),
            deviceRepository = TestDeviceRepository(listOf(device)),
            clipboardRepository = EmptyClipboardRepository,
        )
        val receivedEvents = Channel<ServerEvent.ReceivedCopiedData>(Channel.UNLIMITED)
        val eventCollector = launch(Dispatchers.Default) {
            server.observeServerEvent().collect { event ->
                if (event is ServerEvent.ReceivedCopiedData) receivedEvents.send(event)
            }
        }
        try {
            server.start()
            val started = assertIs<ServerState.Started>(awaitStartup(server))
            val first = connectAckSocket(started.port, crypto, device)
            sendPayload(first.socket, first.keys, copiedTextPayload("original", "same-event-id"))
            val acceptedEvent = withContext(Dispatchers.Default) {
                withTimeout(5_000) { receivedEvents.receive() }
            }
            assertTrue(acceptedEvent.deliveryReceipt?.complete(true) == true)
            assertTrue(readDeliveryAck(first.listener, first.keys, crypto).accepted)
            first.socket.abort()

            val reconnected = connectAckSocket(started.port, crypto, device)
            try {
                sendPayload(reconnected.socket, reconnected.keys, copiedTextPayload("changed", "same-event-id"))
                assertFalse(readDeliveryAck(reconnected.listener, reconnected.keys, crypto).accepted)
                assertTrue(receivedEvents.tryReceive().isFailure)
            } finally {
                reconnected.socket.abort()
            }
        } finally {
            eventCollector.cancel()
            receivedEvents.close()
            server.stopAndJoin()
        }
    }

    @Test
    fun acknowledgedClipboardEventIdCannotBeReusedWithDifferentInFlightPayload() = runTest {
        val crypto = AesGcmCryptoEngine()
        val device = DeviceData("phone", "Test phone", crypto.generateKey(), "access", "refresh")
        val server = createServer(
            port = 0,
            settings = PropertiesSettings(Properties()),
            deviceRepository = TestDeviceRepository(listOf(device)),
            clipboardRepository = EmptyClipboardRepository,
        )
        val receivedEvents = Channel<ServerEvent.ReceivedCopiedData>(Channel.UNLIMITED)
        val eventCollector = launch(Dispatchers.Default) {
            server.observeServerEvent().collect { event ->
                if (event is ServerEvent.ReceivedCopiedData) receivedEvents.send(event)
            }
        }
        try {
            server.start()
            val started = assertIs<ServerState.Started>(awaitStartup(server))
            val first = connectAckSocket(started.port, crypto, device)
            sendPayload(first.socket, first.keys, copiedTextPayload("original", "same-event-id"))
            val pendingEvent = withContext(Dispatchers.Default) {
                withTimeout(5_000) { receivedEvents.receive() }
            }

            val reconnected = connectAckSocket(started.port, crypto, device)
            try {
                sendPayload(reconnected.socket, reconnected.keys, copiedTextPayload("changed", "same-event-id"))
                assertFalse(readDeliveryAck(reconnected.listener, reconnected.keys, crypto).accepted)
                assertTrue(receivedEvents.tryReceive().isFailure)
            } finally {
                first.socket.abort()
                reconnected.socket.abort()
            }
        } finally {
            eventCollector.cancel()
            receivedEvents.close()
            server.stopAndJoin()
        }
    }

    @Test
    fun proofRouteRejectsAnUnpairedDevice() = runTest {
        val server = createServer(port = 0, settings = PropertiesSettings(Properties()))
        try {
            server.start()
            val started = assertIs<ServerState.Started>(awaitStartup(server))
            val listener = ProofWebSocketListener()
            val socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI("ws://127.0.0.1:${started.port}${SyncProofProtocol.ROUTE}"), listener)
                .get(5, TimeUnit.SECONDS)
            try {
                val challenge = Json.decodeFromString<SyncProofChallenge>(listener.firstText.get(5, TimeUnit.SECONDS))
                val crypto = AesGcmCryptoEngine()
                val clientNonce = crypto.generateKey()
                socket.sendText(
                    Json.encodeToString(
                        SyncProofResponse(
                            deviceId = "not-paired",
                            clientNonce = clientNonce,
                            proof = SyncProofProtocol.clientProof(
                                crypto,
                                crypto.generateKey(),
                                "not-paired",
                                challenge.serverNonce,
                                clientNonce,
                            ),
                        )
                    ),
                    true,
                ).get(5, TimeUnit.SECONDS)
                assertEquals(1008, listener.closeCode.get(5, TimeUnit.SECONDS))
            } finally {
                socket.abort()
            }
        } finally {
            server.stopAndJoin()
        }
    }

    @Test
    fun unpairBeforeSessionRegistrationRejectsTheVerifiedSocket() = runTest {
        val crypto = AesGcmCryptoEngine()
        val pairedDevice = DeviceData("phone", "Test phone", crypto.generateKey(), "access", "refresh")
        val registrationLookupStarted = CompletableDeferred<Unit>()
        val finishRegistrationLookup = CompletableDeferred<Unit>()
        val repository = TestDeviceRepository(listOf(pairedDevice)) { lookupNumber ->
            if (lookupNumber == 2) {
                registrationLookupStarted.complete(Unit)
                finishRegistrationLookup.await()
            }
        }
        val server = createServer(
            port = 0,
            settings = PropertiesSettings(Properties()),
            deviceRepository = repository,
        )
        try {
            server.start()
            val started = assertIs<ServerState.Started>(awaitStartup(server))
            val listener = ProofWebSocketListener()
            val socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI("ws://127.0.0.1:${started.port}${SyncProofProtocol.ROUTE}"), listener)
                .get(5, TimeUnit.SECONDS)
            try {
                val challenge = Json.decodeFromString<SyncProofChallenge>(listener.firstText.get(5, TimeUnit.SECONDS))
                val clientNonce = crypto.generateKey()
                socket.sendText(
                    Json.encodeToString(
                        SyncProofResponse(
                            pairedDevice.id,
                            clientNonce,
                            SyncProofProtocol.clientProof(
                                crypto,
                                pairedDevice.secretKey,
                                pairedDevice.id,
                                challenge.serverNonce,
                                clientNonce,
                            ),
                        )
                    ),
                    true,
                ).get(5, TimeUnit.SECONDS)

                registrationLookupStarted.await()
                repository.deleteDevice(pairedDevice.id)
                val disconnect = async(Dispatchers.Default) { server.disconnectDevice(pairedDevice.id) }
                finishRegistrationLookup.complete(Unit)
                disconnect.await()

                assertEquals(1008, listener.closeCode.get(5, TimeUnit.SECONDS))
                assertEquals(0, repository.currentDeviceCount())
            } finally {
                socket.abort()
            }
        } finally {
            finishRegistrationLookup.complete(Unit)
            server.stopAndJoin()
        }
    }

    @Test
    fun proofSessionDispatchesNotificationSnapshotAndRemovalWithoutDisconnect() = runTest {
        val crypto = AesGcmCryptoEngine()
        val device = DeviceData("phone", "Test phone", crypto.generateKey(), "access", "refresh")
        val repository = TestDeviceRepository(listOf(device))
        val server = createServer(
            port = 0,
            settings = PropertiesSettings(Properties()),
            deviceRepository = repository,
            clipboardRepository = EmptyClipboardRepository,
        )
        try {
            server.start()
            val started = assertIs<ServerState.Started>(awaitStartup(server))
            val events = async(Dispatchers.Default) {
                server.observeServerEvent().take(3).toList()
            }
            val listener = ProofWebSocketListener()
            val socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI("ws://127.0.0.1:${started.port}${SyncProofProtocol.ROUTE}"), listener)
                .get(5, TimeUnit.SECONDS)
            try {
                val challenge = Json.decodeFromString<SyncProofChallenge>(listener.nextText())
                val clientNonce = crypto.generateKey()
                socket.sendText(
                    Json.encodeToString(
                        SyncProofResponse(
                            device.id,
                            clientNonce,
                            SyncProofProtocol.clientProof(
                                crypto,
                                device.secretKey,
                                device.id,
                                challenge.serverNonce,
                                clientNonce,
                            ),
                        )
                    ),
                    true,
                ).get(5, TimeUnit.SECONDS)
                val accepted = Json.decodeFromString<SyncProofAccepted>(listener.nextText())
                assertTrue(
                    SyncProofProtocol.matches(
                        SyncProofProtocol.serverProof(
                            crypto,
                            device.secretKey,
                            device.id,
                            challenge.serverNonce,
                            clientNonce,
                        ),
                        accepted.proof,
                    )
                )
                val keys = SyncProofProtocol.sessionKeys(
                    crypto,
                    device.secretKey,
                    device.id,
                    challenge.serverNonce,
                    clientNonce,
                )
                socket.sendText(
                    Json.encodeToString(
                        DataPackage(
                            crypto.encrypt(
                                Json.encodeToString<SyncPayloadDto>(SyncPayloadDto.SnapshotRequestPayload(emptySet())),
                                keys.clientToServer,
                            )
                        )
                    ),
                    true,
                ).get(5, TimeUnit.SECONDS)
                val payloads = listOf(
                    SyncPayloadDto.NotificationSnapshotPayload(NotificationSnapshot(listOf("n1"), 1)),
                    SyncPayloadDto.NotificationPayload(
                        SyncedNotification(
                            deviceId = "spoofed-device",
                            notificationKey = "n1",
                            packageName = "test.package",
                            appName = "Test",
                            title = "Title",
                            body = "Body",
                            postedAt = 1,
                            updatedAt = 1,
                        )
                    ),
                    SyncPayloadDto.NotificationRemovedPayload(NotificationRemoval("n1", 2)),
                )
                payloads.forEach { payload ->
                    socket.sendText(
                        Json.encodeToString(
                            DataPackage(
                                crypto.encrypt(Json.encodeToString<SyncPayloadDto>(payload), keys.clientToServer)
                            )
                        ),
                        true,
                    ).get(5, TimeUnit.SECONDS)
                }

                val dispatched = events.await()
                assertIs<ServerEvent.ReceivedNotificationSnapshot>(dispatched[0])
                assertEquals(device.id, assertIs<ServerEvent.ReceivedNotification>(dispatched[1]).deviceId)
                assertEquals(device.id, assertIs<ServerEvent.ReceivedNotification>(dispatched[1]).notification.deviceId)
                assertIs<ServerEvent.RemovedNotification>(dispatched[2])
            } finally {
                socket.abort()
            }
        } finally {
            server.stopAndJoin()
        }
    }

    @Test
    fun occupiedPortFallsBackAndPairingUsesTheListeningPort() = runTest {
        ServerSocket(0).use { occupied ->
            val settings = PropertiesSettings(Properties())
            val server = createServer(occupied.localPort, settings)
            try {
                val pairing = server.startPairing()
                val result = withContext(Dispatchers.Default) {
                    withTimeout(10000) { pairing.first { it is PairingState.QrCodeGenerated || it is PairingState.Error } }
                }
                val qr = Json.decodeFromString<QrConnectionConfig>(assertIs<PairingState.QrCodeGenerated>(result).qrCode)
                assertTrue(qr.port in 1..65535)
                assertNotEquals(occupied.localPort, qr.port)
                assertEquals(qr.port, settings.getIntOrNull("sync.serverPort"))
                val status = withContext(Dispatchers.IO) {
                    val connection = URI("http://127.0.0.1:${qr.port}/pair").toURL().openConnection() as HttpURLConnection
                    try {
                        connection.requestMethod = "POST"
                        connection.doOutput = true
                        connection.connectTimeout = 5000
                        connection.readTimeout = 5000
                        connection.setRequestProperty("Content-Type", "application/json")
                        connection.outputStream.use {
                            it.write("""{"id":"phone","name":"Test phone","pairingKey":"${qr.pairingKey}"}""".toByteArray())
                        }
                        connection.responseCode
                    } finally {
                        connection.disconnect()
                    }
                }
                assertEquals(200, status)
                assertIs<ServerState.Started>(server.observeServerState().value)
            } finally {
                server.stopAndJoin()
            }
        }
    }

    @Test
    fun selectedPortIsReusedAfterRestart() = runTest {
        val settings = PropertiesSettings(Properties())
        val first = createServer(0, settings)
        val selectedPort: Int
        try {
            first.start()
            assertIs<ServerState.Started>(awaitStartup(first))
            selectedPort = first.generateQqCode().port
        } finally {
            first.stopAndJoin()
        }
        val restarted = createServer(settings = settings)
        try {
            restarted.start()
            assertIs<ServerState.Started>(awaitStartup(restarted))
            assertEquals(selectedPort, restarted.generateQqCode().port)
        } finally {
            restarted.stopAndJoin()
        }
    }

    @Test
    fun invalidPortRemainsAnErrorAndDoesNotProduceQrCode() = runTest {
        val settings = PropertiesSettings(Properties())
        val server = createServer(65536, settings)
        try {
            server.start()
            assertIs<ServerState.Error>(awaitStartup(server))
            val pairing = server.startPairing()
            withContext(Dispatchers.Default) {
                withTimeout(10000) { pairing.first { it is PairingState.Error } }
            }
            assertNull(settings.getIntOrNull("sync.serverPort"))
        } finally {
            server.stopAndJoin()
        }
    }

    private suspend fun awaitStartup(server: LocalServer): ServerState = withContext(Dispatchers.Default) {
        withTimeout(10000) { server.observeServerState().first { it !is ServerState.Starting } }
    }

    private class ProofWebSocketListener : WebSocket.Listener {
        val firstText = CompletableFuture<String>()
        val closeCode = CompletableFuture<Int>()
        private val receivedTexts = LinkedBlockingQueue<String>()

        fun nextText(): String = receivedTexts.poll(5, TimeUnit.SECONDS)
            ?: error("Timed out waiting for proof WebSocket frame")

        override fun onOpen(webSocket: WebSocket) {
            webSocket.request(1)
        }

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): java.util.concurrent.CompletionStage<*>? {
            val text = data.toString()
            firstText.complete(text)
            receivedTexts.offer(text)
            webSocket.request(1)
            return null
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): java.util.concurrent.CompletionStage<*>? {
            closeCode.complete(statusCode)
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            closeCode.completeExceptionally(error)
        }
    }

    private fun createServer(
        port: Int = 33333,
        settings: Settings,
        deviceRepository: DeviceRepository = TestDeviceRepository(),
        clipboardRepository: LocalClipboardRepository = UnusedClipboardRepository,
    ): LocalServer = LocalServer(
        cryptoEngine = AesGcmCryptoEngine(),
        deviceRepository = deviceRepository,
        localClipboardRepository = clipboardRepository,
        systemClipboardRepository = object : SystemClipboardRepository {
            private val data = MutableStateFlow<CopiedData?>(null)
            override suspend fun setData(copiedData: CopiedData) { data.value = copiedData }
            override suspend fun getData() = data.value
            override fun observeData() = data
            override fun initClipboardManager() = data
        },
        tokens = object : ServerTokens {
            override fun access(deviceId: String) = "access"
            override fun refresh(deviceId: String) = "refresh"
            override fun verifyAccess(token: String): String? = null
            override fun verifyRefresh(token: String): String? = null
        },
        network = object : ServerNetworkInfo {
            override fun addresses() = listOf("127.0.0.1")
            override fun name() = "Test server"
        },
        port = port,
        settings = settings,
    )

    private fun connectAckSocket(port: Int, crypto: AesGcmCryptoEngine, device: DeviceData): AckSocket {
        val listener = ProofWebSocketListener()
        val socket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI("ws://127.0.0.1:$port${SyncProofProtocol.DELIVERY_ACK_ROUTE}"), listener)
            .get(5, TimeUnit.SECONDS)
        val challenge = Json.decodeFromString<SyncProofChallenge>(listener.nextText())
        val clientNonce = crypto.generateKey()
        socket.sendText(
            Json.encodeToString(
                SyncProofResponse(
                    deviceId = device.id,
                    clientNonce = clientNonce,
                    proof = SyncProofProtocol.clientProof(
                        crypto,
                        device.secretKey,
                        device.id,
                        challenge.serverNonce,
                        clientNonce,
                    ),
                )
            ),
            true,
        ).get(5, TimeUnit.SECONDS)
        val accepted = Json.decodeFromString<SyncProofAccepted>(listener.nextText())
        assertTrue(
            SyncProofProtocol.matches(
                SyncProofProtocol.serverProof(
                    crypto,
                    device.secretKey,
                    device.id,
                    challenge.serverNonce,
                    clientNonce,
                ),
                accepted.proof,
            )
        )
        val keys = SyncProofProtocol.sessionKeys(
            crypto,
            device.secretKey,
            device.id,
            challenge.serverNonce,
            clientNonce,
        )
        sendPayload(socket, keys, SyncPayloadDto.SnapshotRequestPayload(emptySet()))
        return AckSocket(socket, listener, keys)
    }

    private fun sendPayload(socket: WebSocket, keys: SyncSessionKeys, payload: SyncPayloadDto) {
        socket.sendText(
            Json.encodeToString(
                DataPackage(
                    AesGcmCryptoEngine().encrypt(Json.encodeToString<SyncPayloadDto>(payload), keys.clientToServer)
                )
            ),
            true,
        ).get(5, TimeUnit.SECONDS)
    }

    private fun copiedTextPayload(text: String, eventId: String): SyncPayloadDto.CopiedDataPayload =
        SyncPayloadDto.CopiedDataPayload(
            data = CopiedDataDto.TextDto(id = 0, text = text, applicationId = null),
            eventId = eventId,
        )

    private fun readDeliveryAck(
        listener: ProofWebSocketListener,
        keys: SyncSessionKeys,
        crypto: AesGcmCryptoEngine,
    ): SyncPayloadDto.ClipboardDeliveryAckPayload {
        val data = Json.decodeFromString<DataPackage>(listener.nextText())
        val plain = crypto.decrypt(data.encryptedContent, keys.serverToClient).getOrThrow()
        return assertIs<SyncPayloadDto.ClipboardDeliveryAckPayload>(Json.decodeFromString<SyncPayloadDto>(plain))
    }

    private data class AckSocket(
        val socket: WebSocket,
        val listener: ProofWebSocketListener,
        val keys: SyncSessionKeys,
    )

    private class TestDeviceRepository(
        initialDevices: List<DeviceData> = emptyList(),
        private val beforeLookup: suspend (Int) -> Unit = {},
    ) : DeviceRepository {
        private val devices = MutableStateFlow(initialDevices)
        private var lookupCount = 0

        override suspend fun saveDevice(deviceData: DeviceData) {
            devices.value = devices.value.filterNot { it.id == deviceData.id } + deviceData
        }

        override suspend fun getDeviceById(id: String?): DeviceData? {
            beforeLookup(++lookupCount)
            return devices.value.firstOrNull { it.id == id }
        }

        override suspend fun deleteDevice(id: String) {
            devices.value = devices.value.filterNot { it.id == id }
        }

        override fun observeDevices() = devices

        fun currentDeviceCount(): Int = devices.value.size
    }

    private object EmptyClipboardRepository : LocalClipboardRepository {
        override suspend fun addCopiedData(copiedData: CopiedData) = Unit
        override suspend fun getLastCopiedData(): CopiedData? = null
        override suspend fun getCopiedDataById(id: Long): CopiedData? = null
        override suspend fun deleteCopiedDataById(id: Long) = Unit
        override suspend fun addCategory(category: Category) = Unit
        override suspend fun updateCategory(category: Category) = Unit
        override suspend fun getCategoryById(id: Long): Category? = null
        override suspend fun deleteCategoryById(id: Long) = Unit
        override suspend fun addCopiedDataToCategory(copiedDataId: Long, categoryId: Long) = Unit
        override suspend fun moveCopiedDataToCategory(copiedDataId: Long, fromCategoryId: Long?, toCategoryId: Long) = Unit
        override suspend fun getAllCopiedData(): List<CopiedData> = emptyList()
        override suspend fun clearAllCopiedDataInCategory(categoryId: Long?) = Unit
        override suspend fun clearUncategorizedCopiedData() = Unit
        override suspend fun clearCopiedDataOlderThan(olderThanEpochMillis: Long) = Unit
        override fun observeCopiedData() = MutableStateFlow(emptyList<CopiedData>())
        override fun observeCopiedDataByCategory(categoryId: Long) = MutableStateFlow(emptyList<CopiedData>())
        override fun observeUncategorizedCopiedData() = MutableStateFlow(emptyList<CopiedData>())
        override fun observeCategories() = MutableStateFlow(emptyList<Category>())
    }

    private object UnusedClipboardRepository : LocalClipboardRepository {
        override suspend fun addCopiedData(copiedData: CopiedData): Unit = error("Unused")
        override suspend fun getLastCopiedData(): CopiedData? = error("Unused")
        override suspend fun getCopiedDataById(id: Long): CopiedData? = error("Unused")
        override suspend fun deleteCopiedDataById(id: Long): Unit = error("Unused")
        override suspend fun addCategory(category: Category): Unit = error("Unused")
        override suspend fun updateCategory(category: Category): Unit = error("Unused")
        override suspend fun getCategoryById(id: Long): Category? = error("Unused")
        override suspend fun deleteCategoryById(id: Long): Unit = error("Unused")
        override suspend fun addCopiedDataToCategory(copiedDataId: Long, categoryId: Long): Unit = error("Unused")
        override suspend fun moveCopiedDataToCategory(copiedDataId: Long, fromCategoryId: Long?, toCategoryId: Long): Unit = error("Unused")
        override suspend fun getAllCopiedData(): List<CopiedData> = error("Unused")
        override suspend fun clearAllCopiedDataInCategory(categoryId: Long?): Unit = error("Unused")
        override suspend fun clearUncategorizedCopiedData(): Unit = error("Unused")
        override suspend fun clearCopiedDataOlderThan(olderThanEpochMillis: Long): Unit = error("Unused")
        override fun observeCopiedData() = error("Unused")
        override fun observeCopiedDataByCategory(categoryId: Long) = error("Unused")
        override fun observeUncategorizedCopiedData() = error("Unused")
        override fun observeCategories() = error("Unused")
    }
}
