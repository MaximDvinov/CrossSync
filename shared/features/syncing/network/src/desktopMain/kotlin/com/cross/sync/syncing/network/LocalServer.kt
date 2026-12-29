package com.cross.sync.syncing.network

import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import com.cross.sync.clipboard.domain.repository.SystemClipboardRepository
import com.cross.sync.notifications.domain.entity.NotificationActionRequest
import com.cross.sync.syncing.domain.entity.DeviceData
import com.cross.sync.syncing.domain.entity.NotificationActionNotSentException
import com.cross.sync.syncing.domain.entity.NotificationActionOutcomeUnknownException
import com.cross.sync.syncing.domain.entity.NotificationActionUnavailableException
import com.cross.sync.syncing.domain.entity.PairingState
import com.cross.sync.syncing.domain.entity.ServerEvent
import com.cross.sync.syncing.domain.entity.ServerState
import com.cross.sync.syncing.domain.repository.ClipboardServer
import com.cross.sync.syncing.domain.repository.DeviceRepository
import com.cross.sync.syncing.network.crypto.CryptoEngine
import com.cross.sync.syncing.network.model.ConnectionRespond
import com.cross.sync.syncing.network.model.CopiedDataDto
import com.cross.sync.syncing.network.model.DataPackage
import com.cross.sync.syncing.network.model.DeviceDataDto
import com.cross.sync.syncing.network.model.QrConnectionConfig
import com.cross.sync.syncing.network.model.RefreshRequest
import com.cross.sync.syncing.network.model.SyncPayloadDto
import com.cross.sync.syncing.network.model.TokenResponse
import com.cross.sync.syncing.network.model.toDomain
import com.cross.sync.syncing.network.model.toDto
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ClosedByteChannelException
import io.ktor.serialization.kotlinx.KotlinxWebsocketSerializationConverter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.bearer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CompletableDeferred
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Routing
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.receiveDeserialized
import io.ktor.server.websocket.sendSerialized
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.readText
import io.ktor.websocket.close
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import com.russhwolf.settings.Settings
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.milliseconds

class LocalServer(
    private val cryptoEngine: CryptoEngine,
    private val deviceRepository: DeviceRepository,
    private val localClipboardRepository: LocalClipboardRepository,
    private val systemClipboardRepository: SystemClipboardRepository,
    private val tokens: ServerTokens,
    private val network: ServerNetworkInfo,
    private val port: Int = DEFAULT_PORT,
    private val settings: Settings? = null,
    private val screenFrame: (String) -> Unit = {},
    private val screenEnded: suspend () -> Unit = {},
    private val fileExchange: FileFrameExchange? = null,
    private val syncedCategories: () -> Set<Long>? = { null },
    private val privacyRules: (String) -> Map<String, String> = { emptyMap() },
) : ClipboardServer {
    private val coroutineScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            // CIO also reports a failed bind from its engine coroutine; start() handles the retry.
            if (!error.isAddressAlreadyInUse()) {
                serverState.value = ServerState.Error("Could not start sync.", error)
            }
        })

    private val json: Json = Json
    private var server: EmbeddedServer<*, *>? =
        null
    private data class ServerWebSocketConnection(
        val session: DefaultWebSocketServerSession,
        val keys: SyncSessionKeys,
        val supportsEventIds: Boolean,
        val supportsDeliveryAck: Boolean,
        val supportsCollections: Boolean = false,
        val supportsPrivacy: Boolean = false,
    )

    private data class VerifiedDeviceSession(
        val device: DeviceData,
        val keys: SyncSessionKeys,
        val serverNonce: String,
        val clientNonce: String,
    )

    private val connections = mutableMapOf<String, ServerWebSocketConnection>()
    private val connectionsMutex = Mutex()
    private val screenMutex = Mutex()
    private sealed interface ScreenCommand {
        data class Input(val value: ScreenInput) : ScreenCommand
        data object RequestKeyFrame : ScreenCommand
    }

    private class ScreenSession(val socket: DefaultWebSocketServerSession, val keyFrameRecovery: Boolean) {
        val commands = Channel<ScreenCommand>(8)
        var target: String? = null
        var lastKeyFrameRequest: TimeMark? = null
    }

    private var screenSession: ScreenSession? = null
    private val screenRequests = mutableMapOf<String, Pair<String, Long>>()

    suspend fun requestScreen(deviceId: String): Boolean {
        val connection = connectionsMutex.withLock { connections[deviceId] } ?: return false
        if (!connection.supportsPrivacy) return false
        val token = cryptoEngine.generateKey()
        screenMutex.withLock {
            screenRequests[deviceId] = token to kotlin.time.Clock.System.now().toEpochMilliseconds()
        }
        return try {
            sendPayload(connection, connection.keys.serverToClient, SyncPayloadDto.ScreenRequest(token))
            true
        } catch (_: Exception) {
            screenMutex.withLock { screenRequests.remove(deviceId) }
            false
        }
    }

    suspend fun stopScreen() {
        val session = screenMutex.withLock {
            screenRequests.clear()
            screenSession?.also { it.commands.cancel() }
        }
        session?.socket?.close(CloseReason(CloseReason.Codes.NORMAL, "Screen stopped"))
    }

    suspend fun sendScreenInput(
        target: String, kind: ScreenInputKind, x: Double, y: Double,
        endX: Double, endY: Double, durationMillis: Int,
    ): Boolean {
        val viewport = target.substringAfterLast(':').toIntOrNull() ?: return false
        val input = ScreenInput(viewport, kind, x, y, endX, endY, durationMillis)
        if (!input.isValid()) return false
        return screenMutex.withLock {
            val session = screenSession ?: return@withLock false
            session.target == target && session.commands.trySend(ScreenCommand.Input(input)).isSuccess
        }
    }

    suspend fun requestScreenKeyFrame(): Boolean = screenMutex.withLock {
        val session = screenSession ?: return@withLock false
        if (!session.keyFrameRecovery ||
            session.lastKeyFrameRequest?.let { it.elapsedNow() < 350.milliseconds } == true
        ) return@withLock false
        if (!session.commands.trySend(ScreenCommand.RequestKeyFrame).isSuccess) return@withLock false
        session.lastKeyFrameRequest = TimeSource.Monotonic.markNow()
        true
    }
    private val connectedDeviceIds = MutableStateFlow<Set<String>>(emptySet())
    private val privateDeliveryMutex = Mutex()
    private val privateDeliveryAcks = mutableMapOf<Pair<String, String>, CompletableDeferred<Boolean>>()
    private val deliveryMutex = Mutex()
    private val deliveredClipboardEvents = LinkedHashMap<Pair<String, String>, String>()
    private data class PendingClipboardDelivery(
        val fingerprint: String,
        val writeReceipt: CompletableDeferred<Boolean> = CompletableDeferred(),
        val acknowledgement: CompletableDeferred<Boolean> = CompletableDeferred(),
    )
    private data class DeliveryLookup(
        val pending: PendingClipboardDelivery?,
        val immediateResult: Boolean?,
        val shouldStartDelivery: Boolean,
    )
    private val pendingClipboardEvents = mutableMapOf<Pair<String, String>, PendingClipboardDelivery>()
    private val lifecycleMutex = Mutex()
    private val requestedStart = MutableStateFlow(false)
    private var startJob: Job? = null
    private var stopJob: Job? = null
    private var pairingJob: Job? = null
    private var boundPort: Int? = null

    private val serverState: MutableStateFlow<ServerState> = MutableStateFlow(ServerState.Stopped())
    private val serverEvent = MutableSharedFlow<ServerEvent>(
        replay = 0,
        extraBufferCapacity = SERVER_EVENT_BUFFER_SIZE
    )
    private val pairingState: MutableStateFlow<PairingState> = MutableStateFlow(PairingState.Idle())

    private var actualQrCodeConfig: QrConnectionConfig? = null
    private var activeQrCodeJson: String? = null

    override fun start(): Pair<StateFlow<ServerState>, SharedFlow<ServerEvent>> {
        if (!requestedStart.compareAndSet(false, true)) return serverState to serverEvent
        serverState.value = ServerState.Starting()
        startJob = coroutineScope.launch {
            lifecycleMutex.withLock {
                try {
                    val preferredPort = if (port == DEFAULT_PORT) {
                        settings?.getIntOrNull(SERVER_PORT_KEY)?.takeIf { it in 1..65535 } ?: port
                    } else {
                        port
                    }
                    try {
                        startServer(preferredPort)
                    } catch (error: Exception) {
                        // CIO can wrap a bind failure in CancellationException without cancelling this job.
                        currentCoroutineContext().ensureActive()
                        if (preferredPort == 0 || !error.isAddressAlreadyInUse()) {
                            throw error
                        }
                        server?.stopSuspend(0, 1000)
                        server = null
                        // Binding port 0 lets the OS select and reserve a free port atomically.
                        startServer(0)
                    }
                    settings?.putInt(SERVER_PORT_KEY, checkNotNull(boundPort))
                    serverState.emit(ServerState.Started(checkNotNull(boundPort)))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    server?.stopSuspend(0, 1000)
                    server = null
                    boundPort = null
                    serverState.emit(ServerState.Error("Could not start sync.", error))
                    requestedStart.value = false
                }
            }
        }

        return serverState to serverEvent
    }

    private suspend fun startServer(listenPort: Int) {
        val instance = createDesktopServer(coroutineScope, listenPort) {
            converterInit()
            jsonInit(json)
            authInit()
            routing { routes(); webSocketInit() }
        }
        server = instance
        instance.startSuspend(wait = false)
        boundPort = instance.engine.resolvedConnectors().single().port
    }

    private fun Application.authInit() {
        install(Authentication) {
            bearer(AUTH_NAME) {
                authenticate { credential ->
                    tokens.verifyAccess(credential.token)?.let(::UserIdPrincipal)
                }
            }
        }
    }

    private fun Routing.routes() {
        post(PAIR_ROUTE) {
            println("Device pair")

            val deviceDataDto = call.receive<DeviceDataDto>()
            if (deviceDataDto.pairingKey == actualQrCodeConfig?.pairingKey) {
                val access = tokens.access(deviceDataDto.id)
                val refresh = tokens.refresh(deviceDataDto.id)

                val device = DeviceData(
                    id = deviceDataDto.id,
                    name = deviceDataDto.name,
                    secretKey = actualQrCodeConfig!!.secretKey,
                    accessToken = access,
                    refreshToken = refresh
                )
                deviceRepository.saveDevice(device)
                emitPairingConnected(device)

                serverEvent.emit(ServerEvent.AddedDevice(device))

                val pairedServerIp = actualQrCodeConfig?.ip ?: network.addresses().firstOrNull() ?: "127.0.0.1"
                val pairedServerIps = actualQrCodeConfig?.ipAddresses.orEmpty()
                actualQrCodeConfig = null
                activeQrCodeJson = null

                call.respond(
                    status = HttpStatusCode.OK,
                    message = TokenResponse(
                        accessToken = access,
                        refreshToken = refresh,
                        serverName = network.name(),
                        serverIp = pairedServerIp,
                        serverIps = pairedServerIps
                    )
                )
            } else {
                call.respond(HttpStatusCode.BadRequest, ConnectionRespond(false))
            }
        }

        post(AUTH_REFRESH_ROUTE) {
            val req = call.receive<RefreshRequest>()
            val deviceId = tokens.verifyRefresh(req.refreshToken)

            if (deviceId != null) {
                val device = deviceRepository.getDeviceById(deviceId) ?: return@post call.respond(
                    HttpStatusCode.NotFound,
                    "Device not found"
                )
                if (device.refreshToken == req.refreshToken) {
                    val newAccess = tokens.access(deviceId)
                    val newRefresh = tokens.refresh(deviceId)

                    deviceRepository.saveDevice(
                        device.copy(
                            accessToken = newAccess,
                            refreshToken = newRefresh
                        )
                    )
                    call.respond(TokenResponse(newAccess, newRefresh))
                    return@post
                }
            }
            call.respond(HttpStatusCode.Unauthorized, "Invalid Refresh Token")
        }

        authenticate(AUTH_NAME) {
            post(SEND_ROUTE) {
                val device = call.getAuthData()
                if (device == null) {
                    call.respond(HttpStatusCode.BadRequest, "Device incorrect")
                    return@post
                }

                val data = call.receive<DataPackage>()
                val decryptedData = cryptoEngine.decrypt(
                    data.encryptedContent,
                    secretKey = device.secretKey
                ).getOrElse {
                    call.respond(HttpStatusCode.BadRequest, "Cannot decrypt sync data")
                    return@post
                }
                val payload = runCatching {
                    val payload = json.decodeFromString<SyncPayloadDto>(decryptedData)
                    payload
                }.getOrNull()

                if (!dispatchSyncPayload(device, payload, decryptedData)) {
                    call.respond(HttpStatusCode.BadRequest, "Invalid or unsupported sync payload")
                    return@post
                }
                call.respond(HttpStatusCode.OK)
            }
        }
    }

    private fun Routing.webSocketInit() {
        authenticate(AUTH_NAME) {
            webSocket(SYNC_ROUTE) {
                val device = call.getAuthData() ?: return@webSocket close(
                    CloseReason(CloseReason.Codes.VIOLATED_POLICY, "No device")
                )
                runSyncSession(device, SyncSessionKeys(device.secretKey, device.secretKey), supportsEventIds = false)
            }
        }

        webSocket(FileTransferProtocol.ROUTE) {
            runFileSession()
        }

        webSocket(ScreenMirrorProtocol.ROUTE) {
            runScreenSession()
        }

        webSocket(SyncProofProtocol.ROUTE) {
            runProofSession(supportsDeliveryAck = false)
        }

        webSocket(PrivacySyncProtocol.ROUTE) {
            runProofSession(supportsDeliveryAck = true, supportsCollections = true, supportsPrivacy = true)
        }

        webSocket(CollectionSyncProtocol.ROUTE) {
            runProofSession(supportsDeliveryAck = true, supportsCollections = true)
        }

        webSocket(SyncProofProtocol.DELIVERY_ACK_ROUTE) {
            runProofSession(supportsDeliveryAck = true)
        }
    }

    private suspend fun DefaultWebSocketServerSession.runFileSession() {
        val exchange = fileExchange ?: return close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Files unavailable"))
        val verified = try {
            withTimeout(SYNC_PROOF_TIMEOUT_MS) {
                val nonce = cryptoEngine.generateKey()
                sendSerialized(SyncProofChallenge(nonce))
                val response = receiveDeserialized<SyncProofResponse>()
                val device = deviceRepository.getDeviceById(response.deviceId) ?: return@withTimeout null
                val expected = FileTransferProtocol.proof(cryptoEngine, device.secretKey, "client", device.id, nonce, response.clientNonce)
                if (!SyncProofProtocol.matches(expected, response.proof)) return@withTimeout null
                Triple(device, nonce, response.clientNonce)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Pair verification failed"))
        val (device, serverNonce, clientNonce) = verified
        val keys = SyncProofProtocol.sessionKeys(cryptoEngine, device.secretKey, device.id, serverNonce, clientNonce)
        sendSerialized(SyncProofAccepted(FileTransferProtocol.proof(
            cryptoEngine, device.secretKey, "server", device.id, serverNonce, clientNonce,
        )))
        val attached = exchange.attach(device.id) { response ->
            check(deviceRepository.getDeviceById(device.id)?.secretKey == device.secretKey) { "Device is no longer paired" }
            require(response.length <= FileTransferProtocol.MAX_FRAME_CHARS)
            send(io.ktor.websocket.Frame.Text(cryptoEngine.encrypt(response, keys.serverToClient)))
        }
        if (!attached) return close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "File session already active"))
        try {
            for (frame in incoming) {
                if (deviceRepository.getDeviceById(device.id)?.secretKey != device.secretKey) {
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Device is no longer paired"))
                    break
                }
                val text = (frame as? io.ktor.websocket.Frame.Text)?.readText() ?: continue
                require(text.length <= FileTransferProtocol.MAX_ENCRYPTED_FRAME_CHARS) { "File frame too large" }
                val plain = cryptoEngine.decrypt(text, keys.clientToServer).getOrThrow()
                val message = json.decodeFromString<FileFrame>(plain)
                if (message.kind == "ack" || message.kind == "error") {
                    exchange.acceptResponse(device.id, plain)
                } else {
                    val response = exchange.receive(device.id, plain)
                    require(response.length <= FileTransferProtocol.MAX_FRAME_CHARS)
                    send(io.ktor.websocket.Frame.Text(cryptoEngine.encrypt(response, keys.serverToClient)))
                }
            }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { exchange.detach(device.id) }
        }
    }

    private suspend fun DefaultWebSocketServerSession.runScreenSession() {
        val verified = try {
            withTimeout(SYNC_PROOF_TIMEOUT_MS) {
                val nonce = cryptoEngine.generateKey()
                sendSerialized(SyncProofChallenge(nonce))
                val response = receiveDeserialized<SyncProofResponse>()
                val device = deviceRepository.getDeviceById(response.deviceId) ?: return@withTimeout null
                val expected = ScreenMirrorProtocol.proof(cryptoEngine, device.secretKey, "client", device.id, nonce, response.clientNonce)
                if (!SyncProofProtocol.matches(expected, response.proof)) return@withTimeout null
                Triple(device, nonce, response.clientNonce)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Pair verification failed"))
        val (device, serverNonce, clientNonce) = verified
        val keys = SyncProofProtocol.sessionKeys(cryptoEngine, device.secretKey, device.id, serverNonce, clientNonce)
        sendSerialized(ScreenProofAccepted(ScreenMirrorProtocol.proof(
            cryptoEngine, device.secretKey, "server", device.id, serverNonce, clientNonce,
        ), screenInput = true, keyFrameRecovery = true))
        val start = try {
            withTimeout(SYNC_PROOF_TIMEOUT_MS) {
                val frame = incoming.receive() as? io.ktor.websocket.Frame.Text ?: return@withTimeout null
                cryptoEngine.decrypt(frame.readText(), keys.clientToServer).getOrNull()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (start == null || !start.startsWith("start:")) return close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Invalid screen start"))
        val startOptions = start.removePrefix("start:")
        val token = startOptions.removePrefix(ScreenMirrorProtocol.RECOVERY_PREFIX)
        val session = ScreenSession(this, keyFrameRecovery = startOptions != token)
        val acquired = screenMutex.withLock {
            val request = screenRequests[device.id]
            val valid = token.isEmpty() || (request?.first == token &&
                kotlin.time.Clock.System.now().toEpochMilliseconds() - request.second <= 120_000)
            if (screenSession != null || !valid) false else {
                if (token.isNotEmpty()) screenRequests.remove(device.id)
                screenSession = session
                true
            }
        }
        if (!acquired) return close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Screen request expired"))
        try {
            kotlinx.coroutines.coroutineScope {
                val inputWriter = launch {
                    var sequence = 0L
                    for (command in session.commands) {
                        if (deviceRepository.getDeviceById(device.id) == null) break
                        val payload = when (command) {
                            is ScreenCommand.Input -> json.encodeToString(ScreenInputMessage(++sequence, command.value))
                            ScreenCommand.RequestKeyFrame -> ScreenMirrorProtocol.REQUEST_KEY_FRAME
                        }
                        send(io.ktor.websocket.Frame.Text(cryptoEngine.encrypt(payload, keys.serverToClient)))
                    }
                }
                val revocation = launch {
                    while (true) {
                        kotlinx.coroutines.delay(2_000)
                        if (deviceRepository.getDeviceById(device.id) == null) {
                            this@runScreenSession.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Device unpaired"))
                            this@coroutineScope.cancel()
                            break
                        }
                    }
                }
                try {
                    for (frame in incoming) {
                        val text = (frame as? io.ktor.websocket.Frame.Text)?.readText() ?: continue
                        require(text.length <= 4_000_000) { "Screen frame too large" }
                        val plain = cryptoEngine.decrypt(text, keys.clientToServer).getOrThrow()
                        val tagged = plain.startsWith('!')
                        val viewport = if (tagged) plain.substringBefore('.', "").drop(1).toIntOrNull() else null
                        val target = viewport?.takeIf { it > 0 && token.isNotEmpty() }?.let { "$serverNonce:$it" }
                        screenMutex.withLock { session.target = target }
                        val video = if (tagged) plain.substringAfter('.', "") else plain
                        screenFrame(if (target != null) "!$target.$video" else video)
                    }
                } finally {
                    inputWriter.cancel()
                    revocation.cancel()
                }
            }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                screenMutex.withLock {
                    session.commands.cancel()
                    if (screenSession === session) {
                        try {
                            screenEnded()
                        } finally {
                            screenSession = null
                        }
                    }
                }
            }
        }
    }

    private suspend fun DefaultWebSocketServerSession.runProofSession(supportsDeliveryAck: Boolean, supportsCollections: Boolean = false, supportsPrivacy: Boolean = false) {
            val verified = try {
                withTimeout(SYNC_PROOF_TIMEOUT_MS) {
                    val serverNonce = cryptoEngine.generateKey()
                    sendSerialized(SyncProofChallenge(serverNonce))
                    val response = receiveDeserialized<SyncProofResponse>()
                    val device = deviceRepository.getDeviceById(response.deviceId)
                        ?: return@withTimeout null
                    val expectedProof = SyncProofProtocol.clientProof(
                        cryptoEngine,
                        device.secretKey,
                        device.id,
                        serverNonce,
                        response.clientNonce,
                    )
                    if (!SyncProofProtocol.matches(expectedProof, response.proof)) {
                        return@withTimeout null
                    }
                    VerifiedDeviceSession(
                        device = device,
                        keys = SyncProofProtocol.sessionKeys(
                            cryptoEngine,
                            device.secretKey,
                            device.id,
                            serverNonce,
                            response.clientNonce,
                        ),
                        serverNonce = serverNonce,
                        clientNonce = response.clientNonce,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: return close(
                CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Pair verification failed")
            )

            val connection = registerSyncSession(
                verified.device,
                verified.keys,
                supportsEventIds = true,
                supportsDeliveryAck = supportsDeliveryAck,
                supportsCollections = supportsCollections,
                supportsPrivacy = supportsPrivacy,
            )
                ?: return close(
                    CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Device is no longer paired")
                )
            try {
                sendSerialized(
                    SyncProofAccepted(
                        SyncProofProtocol.serverProof(
                            cryptoEngine,
                            verified.device.secretKey,
                            verified.device.id,
                            verified.serverNonce,
                            verified.clientNonce,
                        )
                    )
                )
                runRegisteredSyncSession(verified.device, connection)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                unregisterSyncSession(verified.device.id, connection)
                throw error
            }
    }

    private suspend fun DefaultWebSocketServerSession.runSyncSession(
        device: DeviceData,
        keys: SyncSessionKeys,
        supportsEventIds: Boolean,
        supportsDeliveryAck: Boolean = false,
    ) {
        val connection = registerSyncSession(device, keys, supportsEventIds, supportsDeliveryAck)
            ?: return close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Device is no longer paired"))
        runRegisteredSyncSession(device, connection)
    }

    private suspend fun DefaultWebSocketServerSession.registerSyncSession(
        device: DeviceData,
        keys: SyncSessionKeys,
        supportsEventIds: Boolean,
        supportsDeliveryAck: Boolean = false,
        supportsCollections: Boolean = false,
        supportsPrivacy: Boolean = false,
    ): ServerWebSocketConnection? {
        val connection = ServerWebSocketConnection(this, keys, supportsEventIds, supportsDeliveryAck, supportsCollections, supportsPrivacy)
        var paired = false
        val replaced = connectionsMutex.withLock {
            val storedDevice = deviceRepository.getDeviceById(device.id)
            if (storedDevice?.secretKey != device.secretKey) return@withLock null
            paired = true
            connections.put(device.id, connection).also {
                connectedDeviceIds.value = connections.keys.toSet()
            }
        }
        if (!paired) return null
        replaced?.session?.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Session replaced"))
        emitPairingConnected(device)
        return connection
    }

    private suspend fun unregisterSyncSession(deviceId: String, connection: ServerWebSocketConnection) {
        connectionsMutex.withLock {
            // A reconnect may already have replaced this session.
            if (connections[deviceId] === connection) {
                connections.remove(deviceId)
                connectedDeviceIds.value = connections.keys.toSet()
            }
        }
        emitPairingByActiveConnections()
    }

    private suspend fun DefaultWebSocketServerSession.runRegisteredSyncSession(
        device: DeviceData,
        connection: ServerWebSocketConnection,
    ) {

        var collectionWatcher: Job? = null
        try {
            val snapshotRequest = receiveDeserialized<DataPackage>()
            val knownCopiedDataIds = cryptoEngine.decrypt(
                snapshotRequest.encryptedContent,
                secretKey = connection.keys.clientToServer,
            ).mapCatching { decrypted ->
                json.decodeFromString<SyncPayloadDto>(decrypted)
            }.getOrNull()
                ?.let { it as? SyncPayloadDto.SnapshotRequestPayload }
                ?.knownCopiedDataIds
                .orEmpty()

            refreshNotificationRules(device.id)
            sendSnapshot(connection, knownCopiedDataIds)
            if (connection.supportsCollections) {
                collectionWatcher = coroutineScope.launch {
                    var previous: Map<Long, List<Long>>? = null
                    var previousNames: Map<Long, String>? = null
                    while (true) {
                        if (settings?.getBoolean("setting.automaticSyncPaused", false) == true) {
                            previous = null
                            previousNames = null
                            kotlinx.coroutines.delay(1000)
                            continue
                        }
                        val selected = syncedCategories()
                        val categories = localClipboardRepository.observeCategories().first()
                            .filter { selected == null || it.id in selected }
                        val contents = categories.associate { category ->
                            category.id to localClipboardRepository.observeCopiedDataByCategory(category.id).first()
                                .map { it.id }.sorted()
                        }
                        val names = categories.associate { it.id to it.name }
                        if (contents != previous || names != previousNames) {
                            sendPayload(connection, connection.keys.serverToClient,
                                SyncPayloadDto.CategorySelectionPayload(contents.keys.sorted()))
                            previous.orEmpty().keys.filterNot(contents::containsKey).forEach { removed ->
                                sendPayload(connection, connection.keys.serverToClient,
                                    SyncPayloadDto.CategoryContentsPayload(removed, emptyList()))
                            }
                            categories.forEach { category ->
                                sendPayload(connection, connection.keys.serverToClient,
                                    SyncPayloadDto.CategoryPayload(category.id, category.name))
                                sendPayload(connection, connection.keys.serverToClient,
                                    SyncPayloadDto.CategoryContentsPayload(category.id, contents.getValue(category.id)))
                            }
                            previous = contents
                            previousNames = names
                        }
                        kotlinx.coroutines.delay(2_000)
                    }
                }
            }

            while (true) {
                val data = receiveDeserialized<DataPackage>()
                val decrypted = cryptoEngine.decrypt(
                    data.encryptedContent,
                    secretKey = connection.keys.clientToServer,
                ).getOrElse { throw it }
                val payload = runCatching { json.decodeFromString<SyncPayloadDto>(decrypted) }.getOrNull()
                if (!dispatchSyncPayload(device, payload, decrypted, connection)) {
                    throw IllegalArgumentException("Unsupported sync payload")
                }
            }
        } catch (e: ClosedReceiveChannelException) {
            println("onClose ${closeReason.await()}")
        } catch (_: ClosedByteChannelException) {
            // A disconnected peer is handled by the session cleanup below.
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("WebSocket error")
            e.printStackTrace()
        } finally {
            collectionWatcher?.cancel()
            unregisterSyncSession(device.id, connection)
        }
    }

    private suspend fun dispatchSyncPayload(
        device: DeviceData,
        payload: SyncPayloadDto?,
        decryptedData: String,
        connection: ServerWebSocketConnection? = null,
    ): Boolean = when (payload) {
        is SyncPayloadDto.ClipboardImagePayload -> {
            val image = payload.takeIf {
                connection?.supportsCollections == true && settings?.getBoolean("setting.clipboardImages", false) == true
            }?.toImage()
            if (image != null) serverEvent.emit(ServerEvent.ReceivedCopiedData(image, sourceDeviceId = device.id))
            true
        }
        is SyncPayloadDto.PrivateClipboardReceipt -> {
            privateDeliveryMutex.withLock { privateDeliveryAcks[device.id to payload.eventId] }
                ?.complete(payload.accepted)
            true
        }
        is SyncPayloadDto.TransientCopiedDataPayload -> {
            if (connection?.supportsDeliveryAck != true) false else {
            val fingerprint = cryptoEngine.hmac(
                "transient:" + json.encodeToString<CopiedDataDto>(payload.data), device.secretKey,
            )
            val accepted = awaitClipboardDelivery(device, payload.data.toDomain(), payload.eventId, fingerprint, saveHistory = false)
            sendPayload(connection, connection.keys.serverToClient, SyncPayloadDto.ClipboardDeliveryAckPayload(payload.eventId, accepted))
            true
            }
        }
        is SyncPayloadDto.CopiedDataPayload -> {
            if (connection?.supportsDeliveryAck == true && payload.eventId != null) {
                val fingerprint = cryptoEngine.hmac(
                    json.encodeToString<CopiedDataDto>(payload.data),
                    device.secretKey,
                )
                val accepted = awaitClipboardDelivery(
                    device,
                    payload.data.toDomain(),
                    payload.eventId,
                    fingerprint,
                )
                sendPayload(
                    connection,
                    connection.keys.serverToClient,
                    SyncPayloadDto.ClipboardDeliveryAckPayload(payload.eventId, accepted),
                )
            } else {
                serverEvent.emit(
                    ServerEvent.ReceivedCopiedData(
                        copiedData = payload.data.toDomain(),
                        eventId = payload.eventId,
                        sourceDeviceId = device.id,
                    )
                )
            }
            true
        }
        is SyncPayloadDto.NotificationPayload -> {
            serverEvent.emit(
                ServerEvent.ReceivedNotification(
                    deviceId = device.id,
                    notification = payload.notification.copy(deviceId = device.id),
                )
            )
            true
        }
        is SyncPayloadDto.NotificationRemovedPayload -> {
            serverEvent.emit(ServerEvent.RemovedNotification(device.id, payload.removal))
            true
        }
        is SyncPayloadDto.NotificationSnapshotPayload -> {
            serverEvent.emit(ServerEvent.ReceivedNotificationSnapshot(device.id, payload.snapshot))
            true
        }
        null -> runCatching {
            val copiedData = json.decodeFromString<CopiedDataDto>(decryptedData).toDomain()
            serverEvent.emit(ServerEvent.ReceivedCopiedData(copiedData, sourceDeviceId = device.id))
        }.isSuccess
        else -> false
    }

    private suspend fun awaitClipboardDelivery(
        device: DeviceData,
        copiedData: CopiedData,
        eventId: String,
        fingerprint: String,
        saveHistory: Boolean = true,
    ): Boolean {
        val key = device.id to eventId
        val lookup = deliveryMutex.withLock {
            val deliveredFingerprint = deliveredClipboardEvents[key]
            if (deliveredFingerprint != null) {
                return@withLock DeliveryLookup(
                    pending = null,
                    immediateResult = deliveredFingerprint == fingerprint,
                    shouldStartDelivery = false,
                )
            }
            val inFlight = pendingClipboardEvents[key]
            if (inFlight != null) {
                return@withLock DeliveryLookup(
                    pending = inFlight,
                    immediateResult = false.takeIf { inFlight.fingerprint != fingerprint },
                    shouldStartDelivery = false,
                )
            }
            val created = PendingClipboardDelivery(fingerprint)
            pendingClipboardEvents[key] = created
            DeliveryLookup(
                pending = created,
                immediateResult = null,
                shouldStartDelivery = true,
            )
        }
        lookup.immediateResult?.let { return it }
        val pending = checkNotNull(lookup.pending)

        if (lookup.shouldStartDelivery) {
            coroutineScope.launch {
                try {
                    serverEvent.emit(
                        ServerEvent.ReceivedCopiedData(
                            copiedData = copiedData,
                            eventId = eventId,
                            sourceDeviceId = device.id,
                            deliveryReceipt = pending.writeReceipt,
                            saveHistory = saveHistory,
                        )
                    )
                } catch (error: CancellationException) {
                    pending.writeReceipt.complete(false)
                    throw error
                } catch (_: Exception) {
                    pending.writeReceipt.complete(false)
                }
            }
            coroutineScope.launch {
                val accepted = pending.writeReceipt.await()
                deliveryMutex.withLock {
                    if (pendingClipboardEvents[key] === pending) {
                        pendingClipboardEvents.remove(key)
                        if (accepted) {
                            deliveredClipboardEvents.remove(key)
                            deliveredClipboardEvents[key] = pending.fingerprint
                            if (deliveredClipboardEvents.size > MAX_DELIVERED_CLIPBOARD_EVENTS) {
                                deliveredClipboardEvents.remove(deliveredClipboardEvents.keys.first())
                            }
                        }
                    }
                }
                pending.acknowledgement.complete(accepted)
            }
        }
        return pending.acknowledgement.await()
    }

    private suspend fun ApplicationCall.getAuthData(): DeviceData? {
        val deviceId = principal<UserIdPrincipal>()?.name

        val device = deviceId?.let {
            deviceRepository.getDeviceById(it)
        }

        return device
    }

    override suspend fun sendPrivateClipboard(deviceId: String, data: CopiedData): Result<Unit> {
        if (!data.isSyncableText()) return Result.failure(IllegalArgumentException("Only text can be sent privately"))
        val connection = connectionsMutex.withLock { connections[deviceId] }
            ?: return Result.failure(IllegalStateException("Device is disconnected"))
        if (!connection.supportsPrivacy) return Result.failure(IllegalStateException("Update CrossSync on Android first"))
        val eventId = cryptoEngine.generateKey()
        val key = deviceId to eventId
        val receipt = CompletableDeferred<Boolean>()
        privateDeliveryMutex.withLock { privateDeliveryAcks[key] = receipt }
        return try {
            sendPayload(connection, connection.keys.serverToClient, SyncPayloadDto.TransientCopiedDataPayload(data.toDto(), eventId))
            check(withTimeout(8_000) { receipt.await() }) { "Android could not write the private clipboard" }
            Result.success(Unit)
        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
            Result.failure(IllegalStateException("Private delivery was not confirmed", timeout))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                privateDeliveryMutex.withLock { privateDeliveryAcks.remove(key) }
            }
        }
    }

    override suspend fun refreshNotificationRules(deviceId: String?) {
        val targets = connectionsMutex.withLock { connections.toMap() }
        targets.filter { (id, connection) -> connection.supportsPrivacy && (deviceId == null || deviceId == id) }
            .forEach { (id, connection) ->
                try {
                    sendPayload(connection, connection.keys.serverToClient, SyncPayloadDto.NotificationRules(privacyRules(id)))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A reconnect sends the current rules again.
                }
            }
    }

    override suspend fun sendCopiedDataWebSocket(message: CopiedData): Result<Unit> =
        sendCopiedDataWebSocketInternal(message, eventId = null)

    override suspend fun sendCopiedDataWebSocket(message: CopiedData, eventId: String): Result<Unit> =
        sendCopiedDataWebSocketInternal(message, eventId)

    private suspend fun sendCopiedDataWebSocketInternal(message: CopiedData, eventId: String?): Result<Unit> {
        val image = if (message is CopiedData.Image && settings?.getBoolean("setting.clipboardImages", false) == true)
            message.toImagePayload() else null
        if (!message.isSyncableText() && image == null) return Result.success(Unit)

        val activeConnections = connectionsMutex.withLock { connections.toMap() }
        var firstError: Throwable? = null

        activeConnections.forEach { (deviceId, connection) ->
            val payload = if (image != null) {
                if (!connection.supportsCollections) return@forEach
                image
            } else SyncPayloadDto.CopiedDataPayload(
                data = message.toDto(),
                eventId = eventId.takeIf { connection.supportsEventIds },
            )
            runCatching {
                sendPayload(
                    connection = connection,
                    secretKey = connection.keys.serverToClient,
                    payload = payload,
                )
            }.onFailure { error ->
                if (firstError == null) firstError = error
                connectionsMutex.withLock {
                    if (connections[deviceId] === connection) {
                        connections.remove(deviceId)
                        connectedDeviceIds.value = connections.keys.toSet()
                    }
                }
            }
        }

        return firstError?.let(Result.Companion::failure) ?: Result.success(Unit)
    }

    override suspend fun sendNotificationAction(action: NotificationActionRequest): Result<Unit> {
        val connection = connectionsMutex.withLock { connections[action.deviceId] }
            ?: return Result.failure(NotificationActionUnavailableException(action.deviceId))

        val dataPackage = try {
            val plain = json.encodeToString<SyncPayloadDto>(SyncPayloadDto.NotificationActionPayload(action))
            DataPackage(cryptoEngine.encrypt(plain, connection.keys.serverToClient))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return Result.failure(NotificationActionNotSentException("Could not prepare notification action", error))
        }

        return try {
            connection.session.sendSerialized(dataPackage)
            Result.success(Unit)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            connectionsMutex.withLock {
                if (connections[action.deviceId] === connection) {
                    connections.remove(action.deviceId)
                    connectedDeviceIds.value = connections.keys.toSet()
                }
            }
            emitPairingByActiveConnections()
            Result.failure(NotificationActionOutcomeUnknownException(action.deviceId, error))
        }
    }

    private suspend fun sendSnapshot(
        connection: ServerWebSocketConnection,
        knownCopiedDataIds: Set<Long>
    ) {
        if (settings?.getBoolean("setting.automaticSyncPaused", false) == true) return
        val selected = syncedCategories()
        val categories = localClipboardRepository.observeCategories().first().filter { selected == null || it.id in selected }
        categories.forEach { category ->
            sendPayload(
                connection = connection,
                secretKey = connection.keys.serverToClient,
                payload = SyncPayloadDto.CategoryPayload(
                    categoryId = category.id,
                    name = category.name
                )
            )
        }

        val allCopiedData = localClipboardRepository.getAllCopiedData()
            .filter { it.isSyncableText() }

        val copiedData = allCopiedData
            .filterNot { it.id in knownCopiedDataIds }
            .sortedBy { it.dateTime }

        copiedData.forEach { data ->
            sendPayload(
                connection = connection,
                secretKey = connection.keys.serverToClient,
                payload = SyncPayloadDto.HistoryCopiedDataPayload(data.toDto())
            )
        }

        // Bindings are idempotent and must also be sent for history the client already has.
        val syncedIds = allCopiedData.mapTo(mutableSetOf()) { it.id }
        categories.forEach { category ->
            localClipboardRepository.observeCopiedDataByCategory(category.id).first()
                .filter { it.id in syncedIds }
                .forEach { data ->
                    sendPayload(
                        connection = connection,
                        secretKey = connection.keys.serverToClient,
                        payload = SyncPayloadDto.CategoryBindingPayload(
                            categoryId = category.id,
                            copiedDataId = data.id
                        )
                    )
                }
        }

        systemClipboardRepository.getData()
            ?.takeIf { it.isSyncableText() }
            ?.let { currentClipboard ->
                sendPayload(
                    connection = connection,
                    secretKey = connection.keys.serverToClient,
                    payload = SyncPayloadDto.CurrentClipboardPayload(currentClipboard.toDto())
                )
            }
    }

    private suspend fun sendPayload(
        connection: ServerWebSocketConnection,
        secretKey: String,
        payload: SyncPayloadDto
    ) {
        val plain = json.encodeToString<SyncPayloadDto>(payload)
        val encrypted = cryptoEngine.encrypt(plain, secretKey)
        connection.session.sendSerialized(DataPackage(encrypted))
    }

    override fun observeServerState(): StateFlow<ServerState> {
        return serverState
    }

    override fun observeConnectedDeviceIds(): StateFlow<Set<String>> = connectedDeviceIds

    override fun observeServerEvent(): SharedFlow<ServerEvent> {
        return serverEvent
    }

    override fun observePairingState(): StateFlow<PairingState?> {
        return pairingState
    }

    override fun stop() {
        startJob?.cancel()
        cancelPairing()
        stopJob = coroutineScope.launch {
            lifecycleMutex.withLock {
                server?.stopSuspend(0, 1000)
                server = null
                boundPort = null
                connectionsMutex.withLock {
                    connections.clear()
                    connectedDeviceIds.value = emptySet()
                }
                serverState.value = ServerState.Stopped()
                pairingState.value = PairingState.Idle()
                requestedStart.value = false
            }
        }
    }

    override suspend fun stopAndJoin() {
        stop()
        stopJob?.join()
        coroutineScope.cancel()
        coroutineScope.coroutineContext[Job]?.join()
    }

    override fun cancelPairing() {
        pairingJob?.cancel()
        activeQrCodeJson = null
        actualQrCodeConfig = null
        coroutineScope.launch { emitPairingByActiveConnections() }
    }

    override suspend fun disconnectDevice(id: String) {
        val session = connectionsMutex.withLock {
            connections.remove(id).also {
                connectedDeviceIds.value = connections.keys.toSet()
            }
        }
        session?.session?.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Device unpaired"))
        emitPairingByActiveConnections()
    }

    override fun startPairing(): StateFlow<PairingState> {
        if (serverState.value is ServerState.Stopped) start()
        pairingJob?.cancel()
        pairingJob = coroutineScope.launch {
            val state = serverState.first { it !is ServerState.Starting }
            if (state is ServerState.Error) {
                pairingState.emit(PairingState.Error(state.message, state.throwable))
                return@launch
            }
            if (state !is ServerState.Started) {
                pairingState.emit(PairingState.Error("The sync server is not running.", IllegalStateException("Server is stopped")))
                return@launch
            }
            val qrConnectionConfig = generateQqCode()
            val jsonQrData = json.encodeToString(qrConnectionConfig)
            actualQrCodeConfig = qrConnectionConfig
            activeQrCodeJson = jsonQrData
            pairingState.emit(PairingState.QrCodeGenerated(jsonQrData))
        }

        return pairingState
    }


    fun generateQqCode(): QrConnectionConfig {
        val lanAddresses = network.addresses()
        val primaryIp = lanAddresses.firstOrNull() ?: network.addresses().firstOrNull() ?: "127.0.0.1"

        return QrConnectionConfig(
            ip = primaryIp,
            port = checkNotNull(boundPort) { "Server is not listening" },
            secretKey = cryptoEngine.generateKey(),
            pairingKey = (10000..99999).random().toString(),
            ipAddresses = lanAddresses
        )
    }

    private suspend fun emitPairingConnected(device: DeviceData) {
        pairingState.emit(PairingState.Connected(device))
    }

    private suspend fun emitPairingByActiveConnections() {
        val firstConnectedDeviceId = connectionsMutex.withLock { connections.keys.firstOrNull() }
        if (firstConnectedDeviceId != null) {
            val device = deviceRepository.getDeviceById(firstConnectedDeviceId)
            if (device != null) {
                pairingState.emit(PairingState.Connected(device))
                return
            }
        }

        val activeQr = activeQrCodeJson
        if (activeQr != null) {
            pairingState.emit(PairingState.QrCodeGenerated(activeQr))
        } else {
            pairingState.emit(PairingState.Idle())
        }
    }

    private companion object {
        const val MAX_DELIVERED_CLIPBOARD_EVENTS = 512
        const val DEFAULT_PORT = 33333
        const val SERVER_PORT_KEY = "sync.serverPort"
        const val SERVER_EVENT_BUFFER_SIZE = 64
    }
}

private fun CopiedData.isSyncableText(): Boolean {
    return this is CopiedData.Text || this is CopiedData.FormattedText
}

private fun Application.jsonInit(json: Json) {
    install(ContentNegotiation) { json(json) }
}

private fun Application.converterInit() {
    install(WebSockets) {
        contentConverter = KotlinxWebsocketSerializationConverter(Json)
    }
}
