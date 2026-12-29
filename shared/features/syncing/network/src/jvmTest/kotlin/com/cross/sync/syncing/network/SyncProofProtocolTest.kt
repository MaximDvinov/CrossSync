package com.cross.sync.syncing.network

import com.cross.sync.syncing.network.crypto.AesGcmCryptoEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SyncProofProtocolTest {
    private val cryptoEngine = AesGcmCryptoEngine()

    @Test
    fun proofBindsDeviceAndBothNonces() {
        val secretKey = cryptoEngine.generateKey()
        val serverNonce = cryptoEngine.generateKey()
        val clientNonce = cryptoEngine.generateKey()
        val proof = SyncProofProtocol.clientProof(
            cryptoEngine,
            secretKey,
            "pixel-1",
            serverNonce,
            clientNonce,
        )

        assertTrue(
            SyncProofProtocol.matches(
                proof,
                SyncProofProtocol.clientProof(
                    cryptoEngine,
                    secretKey,
                    "pixel-1",
                    serverNonce,
                    clientNonce,
                ),
            )
        )
        assertFalse(
            SyncProofProtocol.matches(
                proof,
                SyncProofProtocol.clientProof(
                    cryptoEngine,
                    secretKey,
                    "pixel-2",
                    serverNonce,
                    clientNonce,
                ),
            )
        )
        assertFalse(
            SyncProofProtocol.matches(
                proof,
                SyncProofProtocol.clientProof(
                    cryptoEngine,
                    secretKey,
                    "pixel-1",
                    cryptoEngine.generateKey(),
                    clientNonce,
                ),
            )
        )
    }

    @Test
    fun sessionKeysAreFreshAndDirectionSeparated() {
        val secretKey = cryptoEngine.generateKey()
        val serverNonce = cryptoEngine.generateKey()
        val clientNonce = cryptoEngine.generateKey()
        val keys = SyncProofProtocol.sessionKeys(
            cryptoEngine,
            secretKey,
            "pixel-1",
            serverNonce,
            clientNonce,
        )
        val nextSessionKeys = SyncProofProtocol.sessionKeys(
            cryptoEngine,
            secretKey,
            "pixel-1",
            cryptoEngine.generateKey(),
            cryptoEngine.generateKey(),
        )

        assertNotEquals(keys.clientToServer, keys.serverToClient)
        assertNotEquals(keys.clientToServer, nextSessionKeys.clientToServer)
        assertNotEquals(keys.serverToClient, nextSessionKeys.serverToClient)
    }

    @Test
    fun discoveredAndPreviouslyVerifiedEndpointsNeverDowngradeToLegacyBearer() {
        val savedLegacy = DiscoveredServerEndpoint("192.168.1.10", 33333)
        val discovered = DiscoveredServerEndpoint("192.168.1.20", 41000)
        val storedVerified = DiscoveredServerEndpoint("192.168.1.30", 41000)

        assertTrue(
            SyncProofProtocol.allowsLegacyFallback(
                savedLegacy,
                proofOnlyEndpoints = setOf(discovered.host to discovered.port, storedVerified.host to storedVerified.port),
                savedLegacyEndpoints = listOf(savedLegacy),
            )
        )
        assertFalse(
            SyncProofProtocol.allowsLegacyFallback(
                discovered,
                proofOnlyEndpoints = setOf(discovered.host to discovered.port),
                savedLegacyEndpoints = emptyList(),
            )
        )
        assertFalse(
            SyncProofProtocol.allowsLegacyFallback(
                storedVerified,
                proofOnlyEndpoints = setOf(storedVerified.host to storedVerified.port),
                savedLegacyEndpoints = listOf(storedVerified),
            )
        )
    }

    @Test
    fun dnsSdServiceTypeNormalizationHandlesCaseDotAndLocalDomain() {
        assertTrue(
            normalizeDnsSdServiceType("_crosssync._tcp") ==
                normalizeDnsSdServiceType("_CrossSync._TCP.")
        )
        assertFalse(
            normalizeDnsSdServiceType("_other._tcp.") ==
                normalizeDnsSdServiceType("_crosssync._tcp.")
        )
        assertEquals("_crosssync._tcp.local", normalizeDnsSdServiceType("_CrossSync._TCP.local."))
    }
}
