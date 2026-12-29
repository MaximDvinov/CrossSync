package com.cross.sync.syncing.network

import com.cross.sync.syncing.network.crypto.CryptoEngine
import kotlinx.serialization.Serializable

internal const val SYNC_PROOF_TIMEOUT_MS = 5_000L

internal fun normalizeDnsSdServiceType(serviceType: String): String = serviceType.trimEnd('.').lowercase()

@Serializable
data class SyncProofChallenge(val serverNonce: String)

@Serializable
data class SyncProofResponse(
    val deviceId: String,
    val clientNonce: String,
    val proof: String,
)

@Serializable
data class SyncProofAccepted(val proof: String)

data class SyncSessionKeys(
    val clientToServer: String,
    val serverToClient: String,
)

data class DiscoveredServerEndpoint(
    val host: String,
    val port: Int,
)

enum class MacServerDiscoveryFailure {
    PermissionDenied,
    Unavailable,
}

class MacServerDiscoveryException(
    val failure: MacServerDiscoveryFailure,
    cause: Throwable? = null,
) : Exception(
    when (failure) {
        MacServerDiscoveryFailure.PermissionDenied -> "Local network permission is required to find the paired Mac"
        MacServerDiscoveryFailure.Unavailable -> "Mac discovery is unavailable on this network"
    },
    cause,
)

internal object SyncProofProtocol {
    const val ROUTE = "/sync/proof"
    const val DELIVERY_ACK_ROUTE = "/sync/proof/delivery-ack"

    fun clientProof(
        cryptoEngine: CryptoEngine,
        secretKey: String,
        deviceId: String,
        serverNonce: String,
        clientNonce: String,
    ): String = cryptoEngine.hmac(
        transcript("client-proof", deviceId, serverNonce, clientNonce),
        secretKey,
    )

    fun serverProof(
        cryptoEngine: CryptoEngine,
        secretKey: String,
        deviceId: String,
        serverNonce: String,
        clientNonce: String,
    ): String = cryptoEngine.hmac(
        transcript("server-proof", deviceId, serverNonce, clientNonce),
        secretKey,
    )

    fun sessionKeys(
        cryptoEngine: CryptoEngine,
        secretKey: String,
        deviceId: String,
        serverNonce: String,
        clientNonce: String,
    ): SyncSessionKeys {
        val pseudorandomKey = cryptoEngine.hmac(secretKey, serverNonce)
        fun derive(direction: String): String = cryptoEngine.hmac(
            transcript("session-key/$direction", deviceId, serverNonce, clientNonce),
            pseudorandomKey,
        )

        return SyncSessionKeys(
            clientToServer = derive("client-to-server"),
            serverToClient = derive("server-to-client"),
        )
    }

    fun matches(expected: String, actual: String): Boolean {
        if (expected.length != actual.length) return false
        var difference = 0
        for (index in expected.indices) difference = difference or (expected[index].code xor actual[index].code)
        return difference == 0
    }

    fun allowsLegacyFallback(
        endpoint: DiscoveredServerEndpoint,
        proofOnlyEndpoints: Set<Pair<String, Int>>,
        savedLegacyEndpoints: List<DiscoveredServerEndpoint>,
    ): Boolean = (endpoint.host to endpoint.port) !in proofOnlyEndpoints && endpoint in savedLegacyEndpoints

    private fun transcript(
        purpose: String,
        deviceId: String,
        serverNonce: String,
        clientNonce: String,
    ): String = "CrossSync/sync-proof/v1\u0000$purpose\u0000$deviceId\u0000$serverNonce\u0000$clientNonce"
}
