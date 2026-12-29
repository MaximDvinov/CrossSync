package com.cross.sync.syncing.network

import com.cross.sync.syncing.network.crypto.CryptoEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable

@Serializable
data class FileFrame(
    val kind: String,
    val id: String,
    val name: String? = null,
    val size: Long? = null,
    val sha256: String? = null,
    val offset: Long? = null,
    val chunk: String? = null,
    val error: String? = null,
)

object FileTransferProtocol {
    const val ROUTE = "/files/v1"
    const val MAX_CHUNK_BYTES = 256 * 1024
    const val MAX_FRAME_CHARS = 400_000
    // AES-GCM adds a nonce and tag before the outer base64 encoding.
    const val MAX_ENCRYPTED_FRAME_CHARS = 540_000

    fun proof(crypto: CryptoEngine, key: String, role: String, id: String, server: String, client: String): String =
        crypto.hmac("CrossSync/files/v1\u0000$role\u0000$id\u0000$server\u0000$client", key)
}

/** Bridges file requests to native storage and routes replies for outgoing transfers. */
class FileFrameExchange(private val onFrame: (String, String) -> Unit) {
    private val mutex = Mutex()
    private val pending = mutableMapOf<String, CompletableDeferred<String>>()
    private val outbound = mutableMapOf<String, CompletableDeferred<String>>()
    private val sessions = mutableMapOf<String, suspend (String) -> Unit>()

    suspend fun attach(deviceId: String, send: suspend (String) -> Unit): Boolean = mutex.withLock {
        if (deviceId in sessions) false else {
            sessions[deviceId] = send
            true
        }
    }

    suspend fun detach(deviceId: String) = mutex.withLock {
        sessions.remove(deviceId)
        outbound.remove(deviceId)?.completeExceptionally(IllegalStateException("File session closed"))
        pending.remove(deviceId)?.completeExceptionally(IllegalStateException("File session closed"))
        Unit
    }

    suspend fun receive(deviceId: String, frame: String): String {
        val reply = CompletableDeferred<String>()
        mutex.withLock {
            check(deviceId !in pending) { "File request already pending" }
            pending[deviceId] = reply
        }
        return try {
            onFrame(deviceId, frame)
            withTimeout(60_000) { reply.await() }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                mutex.withLock { if (pending[deviceId] === reply) pending.remove(deviceId) }
            }
        }
    }

    suspend fun send(deviceId: String, frame: String): String {
        val response = CompletableDeferred<String>()
        val send = mutex.withLock {
            check(deviceId !in outbound) { "File request already pending" }
            val session = sessions[deviceId] ?: error("File session unavailable")
            outbound[deviceId] = response
            session
        }
        return try {
            send(frame)
            withTimeout(60_000) { response.await() }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                mutex.withLock { if (outbound[deviceId] === response) outbound.remove(deviceId) }
            }
        }
    }

    suspend fun acceptResponse(deviceId: String, frame: String) {
        mutex.withLock { outbound[deviceId]?.complete(frame) }
    }

    suspend fun reply(deviceId: String, frame: String) {
        mutex.withLock { pending[deviceId]?.complete(frame) }
    }
}

/** One authenticated file connection, independent of clipboard traffic. */
class FileClientExchange {
    private val mutex = Mutex()
    private val connected = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isConnected: kotlinx.coroutines.flow.StateFlow<Boolean> = connected
    private var sendFrame: (suspend (String) -> Unit)? = null
    private var pending: CompletableDeferred<String>? = null

    suspend fun attach(send: suspend (String) -> Unit) = mutex.withLock {
        check(sendFrame == null) { "File session already active" }
        sendFrame = send
        connected.value = true
    }

    suspend fun detach() = mutex.withLock {
        sendFrame = null
        connected.value = false
        pending?.completeExceptionally(IllegalStateException("File session closed"))
        pending = null
    }

    suspend fun request(frame: String): String {
        val response = CompletableDeferred<String>()
        val send = mutex.withLock {
            check(pending == null) { "File request already pending" }
            val session = sendFrame ?: error("File session unavailable")
            pending = response
            session
        }
        return try {
            send(frame)
            withTimeout(60_000) { response.await() }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                mutex.withLock { if (pending === response) pending = null }
            }
        }
    }

    suspend fun acceptResponse(frame: String) = mutex.withLock { pending?.complete(frame); Unit }
}

object CollectionSyncProtocol {
    const val ROUTE = "/sync/proof/collections-v1"
}
