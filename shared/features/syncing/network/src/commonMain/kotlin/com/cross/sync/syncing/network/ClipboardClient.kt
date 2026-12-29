package com.cross.sync.syncing.network

import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.entity.Category
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import com.cross.sync.notifications.domain.entity.NotificationActionRequest
import com.cross.sync.notifications.domain.entity.NotificationRemoval
import com.cross.sync.notifications.domain.entity.NotificationSnapshot
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.syncing.domain.entity.ClientConnectState
import com.cross.sync.syncing.domain.repository.ClipboardDeliveryRejectedException
import com.cross.sync.syncing.domain.entity.DeviceData
import com.cross.sync.syncing.domain.entity.SyncSettingsKeys
import com.cross.sync.syncing.domain.repository.DeviceRepository
import com.cross.sync.syncing.network.crypto.CryptoEngine
import com.cross.sync.syncing.network.model.CopiedDataDto
import com.cross.sync.syncing.network.model.DataPackage
import com.cross.sync.syncing.network.model.DeviceDataDto
import com.cross.sync.syncing.network.model.QrConnectionConfig
import com.cross.sync.syncing.network.model.RefreshRequest
import com.cross.sync.syncing.network.model.SyncPayloadDto
import com.cross.sync.syncing.network.model.TokenResponse
import com.cross.sync.syncing.network.model.toDomain
import com.cross.sync.syncing.network.model.toDto
import com.russhwolf.settings.Settings
import com.russhwolf.settings.get
import com.russhwolf.settings.set
import io.github.aakira.napier.Napier
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.auth.Auth
import io.ktor.client.plugins.auth.providers.BearerTokens
import io.ktor.client.plugins.auth.providers.bearer
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.receiveDeserialized
import io.ktor.client.plugins.websocket.sendSerialized
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.URLProtocol
import io.ktor.serialization.kotlinx.KotlinxWebsocketSerializationConverter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.websocket.readText
import io.ktor.websocket.CloseReason
import io.ktor.websocket.close
import io.ktor.util.appendIfNameAbsent
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.TimeoutCancellationException
import kotlin.coroutines.cancellation.CancellationException

class ClipboardClient(
    private val cryptoEngine: CryptoEngine,
    private val deviceRepository: DeviceRepository,
    private val localClipboardRepository: LocalClipboardRepository,
    private val setting: Settings
) {
    val fileExchange = FileClientExchange()

    /** Runs while connected so the paired Mac can also send files to this device. */
    suspend fun runFileSession(onRequest: suspend (String) -> String) {
        val device = deviceRepository.getDeviceById(null) ?: throw ClientException("Device not found")
        val host = setting[SyncSettingsKeys.VERIFIED_SERVER_HOST, ""]
        val port = setting[SyncSettingsKeys.VERIFIED_SERVER_PORT, 0]
        require(host.isNotBlank() && port in 1..65535) { "Connect to the paired Mac first" }
        val http = createHttpClient(json, deviceRepository, setting, host, port, authenticated = false)
        try {
            http.webSocket(method = HttpMethod.Get, path = FileTransferProtocol.ROUTE) {
                val keys = withTimeout(SYNC_PROOF_TIMEOUT_MS) {
                    val challenge = receiveDeserialized<SyncProofChallenge>()
                    val nonce = cryptoEngine.generateKey()
                    sendSerialized(SyncProofResponse(device.id, nonce, FileTransferProtocol.proof(
                        cryptoEngine, device.secretKey, "client", device.id, challenge.serverNonce, nonce,
                    )))
                    val accepted = receiveDeserialized<SyncProofAccepted>()
                    check(SyncProofProtocol.matches(accepted.proof, FileTransferProtocol.proof(
                        cryptoEngine, device.secretKey, "server", device.id, challenge.serverNonce, nonce,
                    ))) { "Mac verification failed" }
                    SyncProofProtocol.sessionKeys(cryptoEngine, device.secretKey, device.id, challenge.serverNonce, nonce)
                }
                suspend fun sendFrame(frame: String) {
                    require(frame.length <= FileTransferProtocol.MAX_FRAME_CHARS)
                    send(io.ktor.websocket.Frame.Text(cryptoEngine.encrypt(frame, keys.clientToServer)))
                }
                fileExchange.attach(::sendFrame)
                try {
                    for (frame in incoming) {
                        val text = (frame as? io.ktor.websocket.Frame.Text)?.readText() ?: continue
                        require(text.length <= FileTransferProtocol.MAX_ENCRYPTED_FRAME_CHARS)
                        val plain = cryptoEngine.decrypt(text, keys.serverToClient).getOrThrow()
                        val message = json.decodeFromString<FileFrame>(plain)
                        if (message.kind == "ack" || message.kind == "error") {
                            fileExchange.acceptResponse(plain)
                        } else {
                            sendFrame(onRequest(plain))
                        }
                    }
                } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { fileExchange.detach() }
                }
            }
        } finally {
            http.close()
        }
    }

    private val json: Json = Json
    private var client: HttpClient? = null
    private var activeProofSession: DefaultClientWebSocketSession? = null
    private var activeProofKeys: SyncSessionKeys? = null
    private var activeProofSupportsDeliveryAck = false
    private var activeProofSupportsImages = false
    private var activeProofSupportsPrivate = false
    private val pendingDeliveryAcks = mutableMapOf<String, CompletableDeferred<Boolean>>()
    private val deliveryAcksMutex = Mutex()
    private var config: QrConnectionConfig? = null
    private val messagesFlow = MutableSharedFlow<IncomingCopiedData>(1)
    private val categorySelectionFlow = MutableSharedFlow<SyncPayloadDto.CategorySelectionPayload>(1)
    fun observeCategorySelection(): Flow<SyncPayloadDto.CategorySelectionPayload> = categorySelectionFlow
    private val categoryContentsFlow = MutableSharedFlow<SyncPayloadDto.CategoryContentsPayload>(1)
    fun observeCategoryContents(): Flow<SyncPayloadDto.CategoryContentsPayload> = categoryContentsFlow
    private val categoryFlow = MutableSharedFlow<Category>(1)
    private val categoryBindingFlow = MutableSharedFlow<CategoryBinding>(1)
    // Actions are commands with one consumer (the Android sync service). A channel
    // keeps commands received during reconnect/startup instead of dropping them as
    // a replay=0 SharedFlow would.
    private val notificationActionChannel = Channel<NotificationActionRequest>(Channel.BUFFERED)

    private val privateDeliveries = Channel<Pair<CopiedData, String>>(1)
    fun observePrivateDeliveries(): Flow<Pair<CopiedData, String>> = privateDeliveries.receiveAsFlow()
    suspend fun acknowledgePrivateDelivery(eventId: String, accepted: Boolean) {
        sendPayloadToServer(SyncPayloadDto.PrivateClipboardReceipt(eventId, accepted))
    }

    private val notificationRules = MutableSharedFlow<Map<String, String>>(extraBufferCapacity = 1)
    fun observeNotificationRules(): Flow<Map<String, String>> = notificationRules
    private val screenRequest = MutableStateFlow<String?>(null)
    fun observeScreenRequests(): StateFlow<String?> = screenRequest
    fun consumeScreenRequest(token: String): Boolean = screenRequest.compareAndSet(token, null)

    private val connectedState = MutableStateFlow<ClientConnectState>(ClientConnectState.Idle)

    suspend fun pairToServer(
        deviceId: String,
        deviceName: String,
        qrConnectionConfig: String
    ): Result<Unit> = runCatchingForApi {
        config = json.decodeFromString<QrConnectionConfig>(qrConnectionConfig)

        setting[SyncSettingsKeys.PORT] = config!!.port

        var lastError: Throwable? = null
        val candidates = config!!.candidateHosts()

        for (host in candidates) {
            setting[SyncSettingsKeys.HOST] = host
            client?.close()

            val httpClient = createHttpClient(
                json = json,
                deviceRepository = deviceRepository,
                setting = setting,
                host = host,
                port = config!!.port,
                authenticated = false,
            ).also { client = it }

            val tokens = runCatching {
                httpClient.post(PAIR_ROUTE) {
                    setBody(
                        DeviceDataDto(
                            id = deviceId,
                            name = deviceName,
                            pairingKey = config!!.pairingKey
                        )
                    )
                }.body<TokenResponse>()
            }.onFailure {
                lastError = it
                httpClient.close()
                if (client === httpClient) client = null
            }.getOrNull() ?: continue

            val knownHosts = listOf(tokens.serverIp, config!!.ip)
                .filterNotNull()
                .plus(tokens.serverIps)
                .plus(config!!.ipAddresses)
                .normalizedHosts()

            setting[SyncSettingsKeys.HOST] = host
            setting[SyncSettingsKeys.HOSTS] = knownHosts.joinToString(",")
            setting[SyncSettingsKeys.CONNECTED_DESKTOP_NAME] = tokens.serverName ?: "Mac"
            setting[SyncSettingsKeys.CONNECTED_DESKTOP_IP] = host

            setting.remove("setting.remoteNotificationRules")
            deviceRepository.saveDevice(
                DeviceData(
                    id = deviceId,
                    name = deviceName,
                    accessToken = tokens.accessToken,
                    refreshToken = tokens.refreshToken,
                    secretKey = config!!.secretKey
                )
            )

            return@runCatchingForApi
        }

        throw lastError ?: ClientException()
    }

    fun disconnect() {
        runCatching {
            client?.close()
        }
        client = null
        activeProofSession = null
        activeProofKeys = null
        activeProofSupportsDeliveryAck = false
        activeProofSupportsPrivate = false
        screenRequest.value = null
        connectedState.value = ClientConnectState.Idle
    }

    suspend fun connect(
        discoveredEndpoints: List<DiscoveredServerEndpoint> = emptyList(),
        discoveryError: String? = null,
    ): Flow<ClientConnectState> {
        Napier.log(io.github.aakira.napier.LogLevel.INFO, "Websocket", message = "start connect")
        connectedState.emit(ClientConnectState.Connecting)

        val device = deviceRepository.getDeviceById(null)
        if (device == null) {
            connectedState.emit(ClientConnectState.Error("Device not found"))
            return connectedState
        }

        val savedEndpoints = savedHosts().map { host ->
            DiscoveredServerEndpoint(host, setting[SyncSettingsKeys.PORT, 0])
        }.filter { it.port > 0 }
        val storedProofHost = setting[SyncSettingsKeys.VERIFIED_SERVER_HOST, ""]
        val storedProofPort = setting[SyncSettingsKeys.VERIFIED_SERVER_PORT, 0]
        val proofOnlyEndpoints = (
            discoveredEndpoints + listOfNotNull(
                storedProofHost.takeIf { it.isNotBlank() && storedProofPort > 0 }
                    ?.let { DiscoveredServerEndpoint(it, storedProofPort) }
            )
        ).distinctBy { it.host to it.port }
        val proofOnlyKeys = proofOnlyEndpoints.mapTo(mutableSetOf()) { it.host to it.port }
        val candidates = (proofOnlyEndpoints + savedEndpoints).distinctBy { it.host to it.port }
        var lastError: Throwable? = null

        for (endpoint in candidates) {
            try {
                if (connectWithProof(endpoint, device, PrivacySyncProtocol.ROUTE)) return connectedState
                if (connectWithProof(endpoint, device, CollectionSyncProtocol.ROUTE)) return connectedState
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
            }

            try {
                if (connectWithProof(endpoint, device, SyncProofProtocol.DELIVERY_ACK_ROUTE)) return connectedState
                lastError = ClientException("Pair verification failed for " + endpoint.host)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
            }

            try {
                if (connectWithProof(endpoint, device, SyncProofProtocol.ROUTE)) return connectedState
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
            }

            if (SyncProofProtocol.allowsLegacyFallback(endpoint, proofOnlyKeys, savedEndpoints)) {
                try {
                    connectLegacy(endpoint.host, endpoint.port, device)
                    return connectedState
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    lastError = error
                }
            }
        }

        if (discoveryError != null) {
            connectedState.emit(ClientConnectState.Error(discoveryError))
        } else {
            val error = lastError ?: ClientException()
            connectedState.emit(ClientConnectState.Disconnected(error))
        }
        return connectedState
    }

    fun screenTargetName(): String? {
        if (screenRequest.value == null) return null
        return setting[SyncSettingsKeys.CONNECTED_DESKTOP_NAME, ""].ifBlank { "Mac" }
    }

    /** A separate connection keeps screen traffic away from clipboard delivery. */
    suspend fun streamScreen(frames: Flow<ByteArray>, requestToken: String? = null) =
        streamScreen(frames.map { ScreenStreamFrame(it) }, requestToken, onInput = {})

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun streamScreen(
        frames: Flow<ScreenStreamFrame>,
        requestToken: String?,
        onKeyFrameRequested: (suspend () -> Unit)? = null,
        onInput: suspend (ScreenInput) -> Unit,
    ) {
        val device = deviceRepository.getDeviceById(null) ?: throw ClientException("Device not found")
        val host = setting[SyncSettingsKeys.VERIFIED_SERVER_HOST, ""]
        val port = setting[SyncSettingsKeys.VERIFIED_SERVER_PORT, 0]
        require(host.isNotBlank() && port in 1..65535) { "Connect to the paired Mac first" }
        val http = createHttpClient(json, deviceRepository, setting, host, port, authenticated = false)
        try {
            http.webSocket(method = HttpMethod.Get, path = ScreenMirrorProtocol.ROUTE) {
                val (keys, acceptsInput, canRequestKeyFrame) = withTimeout(SYNC_PROOF_TIMEOUT_MS) {
                    val challenge = receiveDeserialized<SyncProofChallenge>()
                    val nonce = cryptoEngine.generateKey()
                    sendSerialized(SyncProofResponse(device.id, nonce, ScreenMirrorProtocol.proof(
                        cryptoEngine, device.secretKey, "client", device.id, challenge.serverNonce, nonce,
                    )))
                    val accepted = receiveDeserialized<ScreenProofAccepted>()
                    check(SyncProofProtocol.matches(accepted.proof, ScreenMirrorProtocol.proof(
                        cryptoEngine, device.secretKey, "server", device.id, challenge.serverNonce, nonce,
                    ))) { "Mac verification failed" }
                    Triple(
                        SyncProofProtocol.sessionKeys(cryptoEngine, device.secretKey, device.id, challenge.serverNonce, nonce),
                        accepted.screenInput && !requestToken.isNullOrEmpty(),
                        accepted.keyFrameRecovery && onKeyFrameRequested != null,
                    )
                }
                val startOptions = if (canRequestKeyFrame) ScreenMirrorProtocol.RECOVERY_PREFIX else ""
                send(io.ktor.websocket.Frame.Text(cryptoEngine.encrypt(
                    "start:" + startOptions + requestToken.orEmpty(), keys.clientToServer,
                )))
                coroutineScope {
                    val sender = launch {
                        frames.collect { frame ->
                            require(frame.bytes.size <= 2_000_000)
                            val encoded = Base64.encode(frame.bytes)
                            val payload = if (acceptsInput && frame.viewport != null) "!${frame.viewport}.$encoded" else encoded
                            send(io.ktor.websocket.Frame.Text(cryptoEngine.encrypt(payload, keys.clientToServer)))
                        }
                        close(CloseReason(CloseReason.Codes.NORMAL, "Screen sharing finished"))
                    }
                    try {
                        var lastSequence = 0L
                        for (frame in incoming) {
                            if ((!acceptsInput && !canRequestKeyFrame) || frame !is io.ktor.websocket.Frame.Text) continue
                            val text = frame.readText()
                            require(text.length <= 2048) { "Invalid screen input frame" }
                            val decoded = cryptoEngine.decrypt(text, keys.serverToClient).getOrThrow()
                            if (decoded == ScreenMirrorProtocol.REQUEST_KEY_FRAME) {
                                if (canRequestKeyFrame) onKeyFrameRequested?.invoke()
                                continue
                            }
                            if (!acceptsInput) continue
                            val command = json.decodeFromString<ScreenInputMessage>(decoded)
                            if (command.sequence <= lastSequence || !command.input.isValid()) continue
                            lastSequence = command.sequence
                            onInput(command.input)
                        }
                        val reason = closeReason.await()
                        check(reason?.code == CloseReason.Codes.NORMAL.code) {
                            reason?.message ?: "Connection to the Mac was interrupted"
                        }
                    } finally {
                        sender.cancel()
                    }
                }
            }
        } finally {
            http.close()
        }
    }

    private suspend fun connectWithProof(
        endpoint: DiscoveredServerEndpoint,
        device: DeviceData,
        path: String,
    ): Boolean {
        client?.close()
        val httpClient = createHttpClient(
            json = json,
            deviceRepository = deviceRepository,
            setting = setting,
            host = endpoint.host,
            port = endpoint.port,
            authenticated = false,
        ).also { client = it }
        var proofAccepted = false
        var openedSession: DefaultClientWebSocketSession? = null

        try {
            httpClient.webSocket(method = HttpMethod.Get, path = path) {
                val keys = withTimeoutOrNull(SYNC_PROOF_TIMEOUT_MS) {
                    val challenge = receiveDeserialized<SyncProofChallenge>()
                    val clientNonce = cryptoEngine.generateKey()
                    sendSerialized(
                        SyncProofResponse(
                            deviceId = device.id,
                            clientNonce = clientNonce,
                            proof = SyncProofProtocol.clientProof(
                                cryptoEngine,
                                device.secretKey,
                                device.id,
                                challenge.serverNonce,
                                clientNonce,
                            ),
                        )
                    )
                    val accepted = receiveDeserialized<SyncProofAccepted>()
                    val expectedProof = SyncProofProtocol.serverProof(
                        cryptoEngine,
                        device.secretKey,
                        device.id,
                        challenge.serverNonce,
                        clientNonce,
                    )
                    check(SyncProofProtocol.matches(expectedProof, accepted.proof)) {
                        "Mac proof did not match the paired device"
                    }
                    SyncProofProtocol.sessionKeys(
                        cryptoEngine,
                        device.secretKey,
                        device.id,
                        challenge.serverNonce,
                        clientNonce,
                    )
                } ?: throw ClientException("Mac pairing verification timed out")

                proofAccepted = true
                openedSession = this
                activeProofSession = this
                activeProofKeys = keys
                activeProofSupportsDeliveryAck = path == SyncProofProtocol.DELIVERY_ACK_ROUTE || path == CollectionSyncProtocol.ROUTE || path == PrivacySyncProtocol.ROUTE
                activeProofSupportsImages = path == CollectionSyncProtocol.ROUTE || path == PrivacySyncProtocol.ROUTE
                activeProofSupportsPrivate = path == PrivacySyncProtocol.ROUTE
                setting[SyncSettingsKeys.VERIFIED_SERVER_HOST] = endpoint.host
                setting[SyncSettingsKeys.VERIFIED_SERVER_PORT] = endpoint.port

                val knownCopiedDataIds = localClipboardRepository.getAllCopiedDataIds().toSet()
                val snapshotRequest = SyncPayloadDto.SnapshotRequestPayload(knownCopiedDataIds)
                sendSerialized(
                    DataPackage(
                        cryptoEngine.encrypt(
                            json.encodeToString<SyncPayloadDto>(snapshotRequest),
                            keys.clientToServer,
                        )
                    )
                )
                connectedState.emit(ClientConnectState.Connected)
                Napier.log(io.github.aakira.napier.LogLevel.INFO, "Websocket", message = "paired Mac connected")
                consumeServerPayloads(keys.serverToClient)
            }
            return proofAccepted
        } finally {
            if (activeProofSession === openedSession) {
                screenRequest.value = null
                activeProofSession = null
                activeProofKeys = null
                activeProofSupportsDeliveryAck = false
                activeProofSupportsPrivate = false
                activeProofSupportsImages = false
            }
            httpClient.close()
            if (client === httpClient) client = null
        }
    }

    private suspend fun connectLegacy(host: String, port: Int, device: DeviceData) {
        client?.close()
        val httpClient = createHttpClient(
            json = json,
            deviceRepository = deviceRepository,
            setting = setting,
            host = host,
            port = port,
            authenticated = true,
        ).also { client = it }

        try {
            httpClient.webSocket(method = HttpMethod.Get, path = SYNC_ROUTE) {
                activeProofSession = null
                activeProofKeys = null
                activeProofSupportsDeliveryAck = false
                activeProofSupportsPrivate = false
                val knownCopiedDataIds = localClipboardRepository.getAllCopiedDataIds().toSet()
                val snapshotRequest = SyncPayloadDto.SnapshotRequestPayload(knownCopiedDataIds)
                sendSerialized(
                    DataPackage(
                        cryptoEngine.encrypt(
                            json.encodeToString<SyncPayloadDto>(snapshotRequest),
                            device.secretKey,
                        )
                    )
                )
                connectedState.emit(ClientConnectState.Connected)
                consumeServerPayloads(device.secretKey)
            }
        } finally {
            httpClient.close()
            if (client === httpClient) client = null
        }
    }

    private suspend fun DefaultClientWebSocketSession.consumeServerPayloads(serverToClientKey: String) {
        try {
            while (true) {
                val data = receiveDeserialized<DataPackage>()
                cryptoEngine.decrypt(data.encryptedContent, serverToClientKey).onSuccess { plain ->
                    val payload = runCatching { json.decodeFromString<SyncPayloadDto>(plain) }.getOrNull()
                    when (payload) {
                        is SyncPayloadDto.TransientCopiedDataPayload -> {
                            if (activeProofSupportsPrivate) privateDeliveries.send(payload.data.toDomain() to payload.eventId)
                        }
                        is SyncPayloadDto.CopiedDataPayload -> messagesFlow.emit(
                            IncomingCopiedData(payload.data.toDomain(), updateSystemClipboard = true, eventId = payload.eventId)
                        )
                        is SyncPayloadDto.HistoryCopiedDataPayload -> messagesFlow.emit(
                            IncomingCopiedData(payload.data.toDomain(), updateSystemClipboard = false)
                        )
                        is SyncPayloadDto.CurrentClipboardPayload -> messagesFlow.emit(
                            IncomingCopiedData(payload.data.toDomain(), updateSystemClipboard = true)
                        )
                        is SyncPayloadDto.CategoryPayload -> categoryFlow.emit(
                            Category(payload.categoryId, payload.name)
                        )
                        is SyncPayloadDto.ClipboardImagePayload -> {
                            if (activeProofSupportsImages && setting.getBoolean("setting.clipboardImages", false)) {
                                payload.toImage()?.let { messagesFlow.emit(IncomingCopiedData(it, updateSystemClipboard = true)) }
                            }
                        }
                        is SyncPayloadDto.CategorySelectionPayload -> categorySelectionFlow.emit(payload)
                        is SyncPayloadDto.CategoryContentsPayload -> categoryContentsFlow.emit(payload)
                        is SyncPayloadDto.CategoryBindingPayload -> categoryBindingFlow.emit(
                            CategoryBinding(payload.categoryId, payload.copiedDataId)
                        )
                        is SyncPayloadDto.NotificationRules -> notificationRules.emit(payload.rules)
                        is SyncPayloadDto.ScreenRequest -> if (activeProofSupportsPrivate) {
                            screenRequest.value = payload.token
                        }
                        is SyncPayloadDto.NotificationActionPayload -> notificationActionChannel.send(payload.request)
                        is SyncPayloadDto.ClipboardDeliveryAckPayload -> {
                            val acknowledgement = deliveryAcksMutex.withLock {
                                pendingDeliveryAcks[payload.eventId]
                            }
                            acknowledgement?.complete(payload.accepted)
                        }
                        null -> {
                            val message = json.decodeFromString<CopiedDataDto>(plain)
                            messagesFlow.emit(
                                IncomingCopiedData(message.toDomain(), updateSystemClipboard = true)
                            )
                        }
                        else -> Unit
                    }
                }
            }
        } catch (error: CancellationException) {
            connectedState.emit(ClientConnectState.Disconnected(error))
            throw error
        } catch (error: Throwable) {
            connectedState.emit(ClientConnectState.Disconnected(error))
        }
    }

    suspend fun sendCopiedData(copiedData: CopiedData, eventId: String? = null): Result<Unit> = runCatchingForApi {
        if (copiedData is CopiedData.Image) {
            require(activeProofSupportsImages && setting.getBoolean("setting.clipboardImages", false)) {
                "Clipboard image sync is disabled or unsupported"
            }
            sendPayloadToServer(copiedData.toImagePayload() ?: error("Unsupported clipboard image"))
            return@runCatchingForApi
        }
        sendPayloadToServer(
            SyncPayloadDto.CopiedDataPayload(
                data = copiedData.toDto(),
                eventId = eventId ?: cryptoEngine.generateKey(),
            )
        )
    }

    suspend fun sendCopiedDataAwaitingAcknowledgement(
        copiedData: CopiedData,
        eventId: String,
        transient: Boolean = false,
    ): Result<Boolean> {
        return try {
            if (transient && !activeProofSupportsPrivate) error("Private delivery requires an updated Mac")
            if (!activeProofSupportsDeliveryAck) {
                sendCopiedData(copiedData, eventId).getOrThrow()
                return Result.success(false)
            }

            val acknowledgement = CompletableDeferred<Boolean>()
            deliveryAcksMutex.withLock {
                check(eventId !in pendingDeliveryAcks) {
                    "A clipboard send with this event ID is already waiting for acknowledgement"
                }
                pendingDeliveryAcks[eventId] = acknowledgement
            }
            try {
                sendPayloadToServer(
                    if (transient) SyncPayloadDto.TransientCopiedDataPayload(copiedData.toDto(), eventId)
                    else SyncPayloadDto.CopiedDataPayload(data = copiedData.toDto(), eventId = eventId)
                )
                val accepted = withTimeout(CLIPBOARD_DELIVERY_ACK_TIMEOUT_MS) { acknowledgement.await() }
                if (!accepted) throw ClipboardDeliveryRejectedException()
                Result.success(true)
            } finally {
                deliveryAcksMutex.withLock {
                    if (pendingDeliveryAcks[eventId] === acknowledgement) pendingDeliveryAcks.remove(eventId)
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            Result.failure(timeout)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }

    suspend fun sendNotification(notification: SyncedNotification): Result<Unit> = runCatchingForApi {
        sendPayloadToServer(SyncPayloadDto.NotificationPayload(notification))
    }

    suspend fun removeNotification(removal: NotificationRemoval): Result<Unit> = runCatchingForApi {
        sendPayloadToServer(SyncPayloadDto.NotificationRemovedPayload(removal))
    }

    suspend fun sendNotificationSnapshot(snapshot: NotificationSnapshot): Result<Unit> = runCatchingForApi {
        sendPayloadToServer(SyncPayloadDto.NotificationSnapshotPayload(snapshot))
    }

    suspend fun observeCopiedData(): Flow<IncomingCopiedData> {
        return messagesFlow
    }

    suspend fun observeCategories(): Flow<Category> {
        return categoryFlow
    }

    suspend fun observeCategoryBindings(): Flow<CategoryBinding> {
        return categoryBindingFlow
    }

    fun observeNotificationActions(): Flow<NotificationActionRequest> = notificationActionChannel.receiveAsFlow()

    fun observeConnectedState(): StateFlow<ClientConnectState> {
        return connectedState
    }

    private fun savedHosts(): List<String> {
        return listOf(setting[SyncSettingsKeys.HOST, ""])
            .plus(setting[SyncSettingsKeys.HOSTS, ""].split(','))
            .normalizedHosts()
    }

    private suspend fun sendPayloadToServer(payload: SyncPayloadDto) {
        val httpClient = client ?: throw ClientException()
        val device = deviceRepository.getDeviceById(null) ?: throw ClientException()
        val plain = json.encodeToString<SyncPayloadDto>(payload)
        val proofSession = activeProofSession
        val proofKeys = activeProofKeys
        if (proofSession != null && proofKeys != null) {
            proofSession.sendSerialized(
                DataPackage(cryptoEngine.encrypt(plain, proofKeys.clientToServer))
            )
        } else {
            val legacyPayload = when (payload) {
                is SyncPayloadDto.CopiedDataPayload -> payload.copy(eventId = null)
                else -> payload
            }
            val legacyPlain = json.encodeToString<SyncPayloadDto>(legacyPayload)
            httpClient.post(SEND_ROUTE) {
                setBody(DataPackage(cryptoEngine.encrypt(legacyPlain, secretKey = device.secretKey)))
            }
        }
    }

    companion object {}
}

data class CategoryBinding(
    val categoryId: Long,
    val copiedDataId: Long
)

data class IncomingCopiedData(
    val data: CopiedData,
    val updateSystemClipboard: Boolean,
    val eventId: String? = null,
)

private const val CLIPBOARD_DELIVERY_ACK_TIMEOUT_MS = 8_000L

private fun createHttpClient(
    json: Json,
    deviceRepository: DeviceRepository,
    setting: Settings,
    host: String = setting[SyncSettingsKeys.HOST, ""],
    port: Int = setting[SyncSettingsKeys.PORT, 0],
    authenticated: Boolean = true,
): HttpClient {
    return HttpClient {
        expectSuccess = true
        install(HttpTimeout) {
            requestTimeoutMillis = 5_000
            connectTimeoutMillis = 3_000
            socketTimeoutMillis = 5_000
        }
        install(WebSockets) {
            pingIntervalMillis = 60_000
            contentConverter = KotlinxWebsocketSerializationConverter(Json {
                ignoreUnknownKeys = true
                isLenient = true
            })
        }
        install(ContentNegotiation) { json(json) }

        install(Logging) {
            sanitizeHeader { header ->
                header == HttpHeaders.Authorization ||
                    header == HttpHeaders.Cookie ||
                    header == HttpHeaders.SetCookie
            }
            logger = object : Logger {
                override fun log(message: String) {
                    Napier.log(
                        io.github.aakira.napier.LogLevel.VERBOSE,
                        tag = "HttpRequest",
                        message = message
                    )
                }
            }

            level = LogLevel.HEADERS
        }

        if (authenticated) install(Auth) {
            bearer {
                loadTokens {
                    val device = deviceRepository.getDeviceById(null)
                    device?.let {
                        BearerTokens(device.accessToken, device.refreshToken)
                    }
                }

                refreshTokens {
                    val device = deviceRepository.getDeviceById(null)
                        ?: throw ClientException("Device not found")
                    val tokens = client.post(AUTH_REFRESH_ROUTE) {
                        setBody(RefreshRequest(device.refreshToken))
                        markAsRefreshTokenRequest()
                    }.body<TokenResponse>()

                    deviceRepository.saveDevice(
                        device.copy(
                            accessToken = tokens.accessToken,
                            refreshToken = tokens.refreshToken
                        )
                    )

                    BearerTokens(
                        accessToken = tokens.accessToken,
                        refreshToken = tokens.refreshToken
                    )
                }
            }
        }

        defaultRequest {
            url {
                protocol = URLProtocol.HTTP
                this.host = host
                this.port = port
            }
            headers.appendIfNameAbsent(HttpHeaders.ContentType, "application/json")
        }
    }
}

private fun QrConnectionConfig.candidateHosts(): List<String> {
    return listOf(ip)
        .plus(ipAddresses)
        .normalizedHosts()
}

private fun Iterable<String>.normalizedHosts(): List<String> {
    return map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
}
