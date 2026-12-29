package com.cross.sync.syncing.network

import com.cross.sync.clipboard.domain.entity.Category
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import com.cross.sync.clipboard.domain.repository.SystemClipboardRepository
import com.cross.sync.syncing.domain.entity.DeviceData
import com.cross.sync.syncing.domain.entity.ServerState
import com.cross.sync.syncing.domain.repository.DeviceRepository
import com.cross.sync.syncing.network.crypto.AesGcmCryptoEngine
import com.cross.sync.syncing.network.crypto.CryptoEngine
import com.cross.sync.syncing.network.model.DataPackage
import com.cross.sync.syncing.network.model.SyncPayloadDto
import com.russhwolf.settings.PropertiesSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.Properties
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalServerConnectedDeviceStateTest {
    @Test
    fun screenInputRequiresCurrentConsentedViewportAndStopsWithTheStream() = runBlocking {
        val crypto = AesGcmCryptoEngine()
        val device = device("phone", crypto)
        val devices = TestDeviceRepository(listOf(device))
        val frames = Channel<String>(1)
        val server = LocalServer(
            crypto, devices, EmptyClipboardRepository, EmptySystemClipboardRepository,
            TestServerTokens, TestServerNetworkInfo, port = 0,
            screenFrame = { frames.trySend(it) },
        )
        val capture = Channel<ScreenStreamFrame>(1)
        val inputs = Channel<ScreenInput>(2)
        val recoveryRequests = Channel<Unit>(1)
        try {
            server.start()
            val port = withTimeout(5_000) {
                server.observeServerState().filterIsInstance<ServerState.Started>().first().port
            }
            val client = ClipboardClient(crypto, devices, EmptyClipboardRepository, PropertiesSettings(Properties()))
            val sync = launch(Dispatchers.IO) { client.connect(listOf(DiscoveredServerEndpoint("127.0.0.1", port))) }
            try {
                awaitConnectedIds(server, setOf(device.id))
                assertTrue(server.requestScreen(device.id))
                val token = withTimeout(5_000) { client.observeScreenRequests().filterNotNull().first() }
                assertEquals(token, client.observeScreenRequests().value)
                assertEquals("Mac", client.screenTargetName())
                assertFalse(client.consumeScreenRequest("old request"))
                assertTrue(client.consumeScreenRequest(token))
                assertNull(client.observeScreenRequests().value)

                val stream = async(Dispatchers.IO) {
                    client.streamScreen(capture.receiveAsFlow(), token, onKeyFrameRequested = {
                        recoveryRequests.send(Unit)
                    }) { inputs.send(it) }
                }
                try {
                    val bytes = byteArrayOf(1, 2, 3)
                    suspend fun navigate(target: String) =
                        server.sendScreenInput(target, ScreenInputKind.Back, 0.0, 0.0, 0.0, 0.0, 0)

                    capture.send(ScreenStreamFrame(bytes))
                    assertEquals("AQID", withTimeout(5_000) { frames.receive() })
                    assertFalse(navigate("invalid:1"))
                    assertTrue(server.requestScreenKeyFrame())
                    assertFalse(server.requestScreenKeyFrame())
                    withTimeout(5_000) { recoveryRequests.receive() }

                    capture.send(ScreenStreamFrame(bytes, viewport = 1))
                    val firstFrame = withTimeout(5_000) { frames.receive() }
                    assertTrue(firstFrame.endsWith(":1.AQID"))
                    val firstTarget = firstFrame.substringBefore('.').removePrefix("!")
                    assertFalse(server.sendScreenInput(
                        firstTarget, ScreenInputKind.Gesture, Double.NaN, 0.5, 0.5, 0.5, 250,
                    ))
                    assertTrue(server.sendScreenInput(
                        firstTarget, ScreenInputKind.Gesture, 0.25, 0.5, 0.75, 0.5, 250,
                    ))
                    assertEquals(
                        ScreenInput(1, ScreenInputKind.Gesture, 0.25, 0.5, 0.75, 0.5, 250),
                        withTimeout(5_000) { inputs.receive() },
                    )

                    capture.send(ScreenStreamFrame(bytes, viewport = 2))
                    val secondTarget = withTimeout(5_000) { frames.receive() }.substringBefore('.').removePrefix("!")
                    assertFalse(navigate(firstTarget))
                    assertTrue(navigate(secondTarget))
                    assertEquals(ScreenInput(2, ScreenInputKind.Back), withTimeout(5_000) { inputs.receive() })

                    capture.send(ScreenStreamFrame(bytes))
                    assertEquals("AQID", withTimeout(5_000) { frames.receive() })
                    assertFalse(navigate(secondTarget))
                    server.stopScreen()
                    withTimeout(5_000) { stream.await() }
                } finally {
                    stream.cancelAndJoin()
                }
            } finally {
                sync.cancelAndJoin()
            }
        } finally {
            capture.close()
            frames.close()
            inputs.close()
            recoveryRequests.close()
            server.stopAndJoin()
        }
    }

    @Test
    fun connectedDeviceIdsTrackRegistrationDisconnectAndStop() = runBlocking {
        val crypto = ToggleCryptoEngine()
        val firstDevice = device("phone", crypto)
        val secondDevice = device("tablet", crypto)
        val server = LocalServer(
            cryptoEngine = crypto,
            deviceRepository = TestDeviceRepository(listOf(firstDevice, secondDevice)),
            localClipboardRepository = EmptyClipboardRepository,
            systemClipboardRepository = EmptySystemClipboardRepository,
            tokens = TestServerTokens,
            network = TestServerNetworkInfo,
            port = 0,
            settings = PropertiesSettings(Properties()),
        )
        val sockets = mutableListOf<WebSocket>()
        var stopped = false
        try {
            server.start()
            val started = withTimeout(5_000) { server.observeServerState().filterIsInstance<ServerState.Started>().first() }
            sockets += connect(started.port, crypto, firstDevice)
            awaitConnectedIds(server, setOf("phone"))
            sockets += connect(started.port, crypto, secondDevice)
            awaitConnectedIds(server, setOf("phone", "tablet"))

            server.disconnectDevice("phone")
            awaitConnectedIds(server, setOf("tablet"))

            crypto.failOnEncrypt = true
            val failedSend = server.sendCopiedDataWebSocket(CopiedData.Text(1, "trigger send failure", applicationId = null))
            assertTrue(failedSend.isFailure)
            awaitConnectedIds(server, emptySet())

            server.stopAndJoin()
            stopped = true
            assertEquals(emptySet(), server.observeConnectedDeviceIds().value)
        } finally {
            sockets.forEach { it.abort() }
            if (!stopped) server.stopAndJoin()
        }
    }

    @Test
    fun fileSessionTransfersFullChunkAndReconnects() = runBlocking {
        val crypto = AesGcmCryptoEngine()
        val device = device("phone", crypto)
        lateinit var exchange: FileFrameExchange
        var offset = 0L
        exchange = FileFrameExchange { id, raw ->
            val frame = Json.decodeFromString<FileFrame>(raw)
            when (frame.kind) {
                "offer" -> Unit
                "chunk" -> {
                    assertEquals(offset, frame.offset)
                    offset += java.util.Base64.getDecoder().decode(frame.chunk).size
                }
                else -> error("Unexpected frame")
            }
            kotlinx.coroutines.runBlocking {
                exchange.reply(id, Json.encodeToString(FileFrame("ack", frame.id, offset = offset)))
            }
        }
        val server = LocalServer(
            crypto, TestDeviceRepository(listOf(device)), EmptyClipboardRepository,
            EmptySystemClipboardRepository, TestServerTokens, TestServerNetworkInfo,
            port = 0, fileExchange = exchange,
        )
        try {
            server.start()
            val port = withTimeout(5_000) {
                server.observeServerState().filterIsInstance<ServerState.Started>().first().port
            }
            val transfer = "ef77d5ca-2908-4bc6-bd73-f08d53a75603"
            fun connectFile(): Triple<WebSocket, ProofListener, SyncSessionKeys> {
                val listener = ProofListener()
                val socket = HttpClient.newHttpClient().newWebSocketBuilder()
                    .buildAsync(URI("ws://127.0.0.1:$port${FileTransferProtocol.ROUTE}"), listener)
                    .get(5, TimeUnit.SECONDS)
                val challenge = Json.decodeFromString<SyncProofChallenge>(listener.nextText())
                val nonce = crypto.generateKey()
                val proof = FileTransferProtocol.proof(crypto, device.secretKey, "client", device.id, challenge.serverNonce, nonce)
                socket.sendText(Json.encodeToString(SyncProofResponse(device.id, nonce, proof)), true).get(5, TimeUnit.SECONDS)
                val accepted = Json.decodeFromString<SyncProofAccepted>(listener.nextText())
                assertEquals(FileTransferProtocol.proof(crypto, device.secretKey, "server", device.id, challenge.serverNonce, nonce), accepted.proof)
                return Triple(socket, listener, SyncProofProtocol.sessionKeys(crypto, device.secretKey, device.id, challenge.serverNonce, nonce))
            }
            fun request(socket: WebSocket, listener: ProofListener, keys: SyncSessionKeys, frame: FileFrame): FileFrame {
                val encrypted = crypto.encrypt(Json.encodeToString(frame), keys.clientToServer)
                socket.sendText(encrypted, true).get(5, TimeUnit.SECONDS)
                return Json.decodeFromString(crypto.decrypt(listener.nextText(), keys.serverToClient).getOrThrow())
            }
            val (first, listener, keys) = connectFile()
            assertEquals(0L, request(first, listener, keys, FileFrame("offer", transfer)).offset)
            val chunk = java.util.Base64.getEncoder().encodeToString(ByteArray(FileTransferProtocol.MAX_CHUNK_BYTES) { 42 })
            assertEquals(FileTransferProtocol.MAX_CHUNK_BYTES.toLong(), request(first, listener, keys, FileFrame("chunk", transfer, offset = 0, chunk = chunk)).offset)
            first.abort()
            val (second, nextListener, nextKeys) = connectFile()
            assertEquals(FileTransferProtocol.MAX_CHUNK_BYTES.toLong(), request(second, nextListener, nextKeys, FileFrame("offer", transfer)).offset)
            val outbound = async(kotlinx.coroutines.Dispatchers.IO) { exchange.send(device.id, Json.encodeToString(FileFrame("cancel", transfer))) }
            val incoming = Json.decodeFromString<FileFrame>(crypto.decrypt(nextListener.nextText(), nextKeys.serverToClient).getOrThrow())
            assertEquals("cancel", incoming.kind)
            val ack = crypto.encrypt(Json.encodeToString(FileFrame("ack", transfer)), nextKeys.clientToServer)
            second.sendText(ack, true).get(5, TimeUnit.SECONDS)
            assertEquals("ack", Json.decodeFromString<FileFrame>(outbound.await()).kind)
            second.abort()
        } finally {
            server.stopAndJoin()
        }
    }

    private suspend fun awaitConnectedIds(server: LocalServer, expected: Set<String>) {
        withTimeout(5_000) { server.observeConnectedDeviceIds().first { it == expected } }
    }

    private fun connect(port: Int, crypto: CryptoEngine, device: DeviceData): WebSocket {
        val listener = ProofListener()
        val socket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI("ws://127.0.0.1:$port${SyncProofProtocol.ROUTE}"), listener)
            .get(5, TimeUnit.SECONDS)
        val challenge = Json.decodeFromString<SyncProofChallenge>(listener.nextText())
        val clientNonce = crypto.generateKey()
        socket.sendText(
            Json.encodeToString(
                SyncProofResponse(
                    deviceId = device.id,
                    clientNonce = clientNonce,
                    proof = SyncProofProtocol.clientProof(crypto, device.secretKey, device.id, challenge.serverNonce, clientNonce),
                ),
            ),
            true,
        ).get(5, TimeUnit.SECONDS)
        val accepted = Json.decodeFromString<SyncProofAccepted>(listener.nextText())
        assertTrue(SyncProofProtocol.matches(
            SyncProofProtocol.serverProof(crypto, device.secretKey, device.id, challenge.serverNonce, clientNonce),
            accepted.proof,
        ))
        val keys = SyncProofProtocol.sessionKeys(crypto, device.secretKey, device.id, challenge.serverNonce, clientNonce)
        val request = SyncPayloadDto.SnapshotRequestPayload(emptySet())
        socket.sendText(
            Json.encodeToString(DataPackage(crypto.encrypt(Json.encodeToString<SyncPayloadDto>(request), keys.clientToServer))),
            true,
        ).get(5, TimeUnit.SECONDS)
        return socket
    }

    private fun device(id: String, crypto: CryptoEngine) = DeviceData(id, id, crypto.generateKey(), "access", "refresh")

    private class ToggleCryptoEngine : CryptoEngine {
        private val delegate = AesGcmCryptoEngine()
        var failOnEncrypt = false
        override fun generateKey(): String = delegate.generateKey()
        override fun encrypt(plainText: String, secretKey: String): String {
            check(!failOnEncrypt) { "Test encryption failure" }
            return delegate.encrypt(plainText, secretKey)
        }
        override fun decrypt(cipherText: String, secretKey: String): Result<String> = delegate.decrypt(cipherText, secretKey)
        override fun hmac(message: String, secretKey: String): String = delegate.hmac(message, secretKey)
    }

    private class ProofListener : WebSocket.Listener {
        private val texts = LinkedBlockingQueue<String>()
        private val fragments = StringBuilder()
        override fun onOpen(webSocket: WebSocket) { webSocket.request(1) }
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            fragments.append(data)
            if (last) {
                texts.offer(fragments.toString())
                fragments.setLength(0)
            }
            webSocket.request(1)
            return null
        }
        fun nextText(): String = checkNotNull(texts.poll(5, TimeUnit.SECONDS)) { "Timed out waiting for WebSocket text" }
    }

    private class TestDeviceRepository(initialDevices: List<DeviceData>) : DeviceRepository {
        private val devices = MutableStateFlow(initialDevices)
        override suspend fun saveDevice(deviceData: DeviceData) { devices.value = devices.value + deviceData }
        override suspend fun getDeviceById(id: String?): DeviceData? =
            if (id == null) devices.value.singleOrNull() else devices.value.firstOrNull { it.id == id }
        override suspend fun deleteDevice(id: String) { devices.value = devices.value.filterNot { it.id == id } }
        override fun observeDevices() = devices
    }

    private object TestServerTokens : ServerTokens {
        override fun access(deviceId: String) = "access"
        override fun refresh(deviceId: String) = "refresh"
        override fun verifyAccess(token: String): String? = null
        override fun verifyRefresh(token: String): String? = null
    }

    private object TestServerNetworkInfo : ServerNetworkInfo {
        override fun addresses() = listOf("127.0.0.1")
        override fun name() = "Test server"
    }

    private object EmptySystemClipboardRepository : SystemClipboardRepository {
        private val data = MutableStateFlow<CopiedData?>(null)
        override suspend fun setData(copiedData: CopiedData) { data.value = copiedData }
        override suspend fun getData() = data.value
        override fun observeData() = data
        override fun initClipboardManager() = data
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
}
