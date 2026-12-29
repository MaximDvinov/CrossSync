package com.cross.sync.syncing.network

import com.cross.sync.syncing.network.crypto.CryptoEngine
import kotlinx.serialization.Serializable

/** Separate proof purposes prevent a sync handshake from authorizing screen capture. */
internal object ScreenMirrorProtocol {
    const val ROUTE = "/screen/v1"
    const val RECOVERY_PREFIX = "recovery:"
    const val REQUEST_KEY_FRAME = "request-key-frame"

    fun proof(crypto: CryptoEngine, key: String, role: String, id: String, server: String, client: String): String =
        crypto.hmac("CrossSync/screen/v1\u0000$role\u0000$id\u0000$server\u0000$client", key)
}

@Serializable
internal data class ScreenProofAccepted(
    val proof: String,
    val screenInput: Boolean = false,
    val keyFrameRecovery: Boolean = false,
)

data class ScreenStreamFrame(val bytes: ByteArray, val viewport: Int? = null)

@Serializable
enum class ScreenInputKind { Gesture, Back, Home }

@Serializable
data class ScreenInput(
    val viewport: Int,
    val kind: ScreenInputKind,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val endX: Double = 0.0,
    val endY: Double = 0.0,
    val durationMillis: Int = 0,
) {
    internal fun isValid(): Boolean = viewport > 0 && when (kind) {
        ScreenInputKind.Gesture -> durationMillis in 40..1000 &&
            x in 0.0..1.0 && y in 0.0..1.0 && endX in 0.0..1.0 && endY in 0.0..1.0
        ScreenInputKind.Back, ScreenInputKind.Home -> true
    }
}

@Serializable
internal data class ScreenInputMessage(val sequence: Long, val input: ScreenInput)
