package com.cross.sync.syncing.network

import com.cross.sync.syncing.network.crypto.AesGcmCryptoEngine
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ScreenMirrorProtocolTest {
    private val crypto = AesGcmCryptoEngine()

    @Test
    fun proofIsBoundToScreenRoleDeviceAndNonces() {
        val key = crypto.generateKey()
        val server = crypto.generateKey()
        val client = crypto.generateKey()
        val proof = ScreenMirrorProtocol.proof(crypto, key, "client", "phone", server, client)
        assertNotEquals(proof, ScreenMirrorProtocol.proof(crypto, key, "server", "phone", server, client))
        assertNotEquals(proof, ScreenMirrorProtocol.proof(crypto, key, "client", "other", server, client))
        assertNotEquals(proof, ScreenMirrorProtocol.proof(crypto, key, "client", "phone", server, crypto.generateKey()))
        assertNotEquals(proof, SyncProofProtocol.clientProof(crypto, key, "phone", server, client))
        val session = SyncProofProtocol.sessionKeys(crypto, key, "phone", server, client)
        val encrypted = crypto.encrypt("frame", session.clientToServer)
        assertTrue(crypto.decrypt(encrypted, session.clientToServer).getOrThrow() == "frame")
        assertTrue(crypto.decrypt(encrypted, session.serverToClient).isFailure)
    }
}
