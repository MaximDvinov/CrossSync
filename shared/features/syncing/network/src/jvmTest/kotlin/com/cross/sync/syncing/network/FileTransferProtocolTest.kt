package com.cross.sync.syncing.network

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FileTransferProtocolTest {
    @Test
    fun repliesAreDeliveredToTheirRequest() = runTest {
        lateinit var exchange: FileFrameExchange
        exchange = FileFrameExchange { device, frame ->
            assertEquals("paired", device)
            assertEquals("offer", frame)
        }
        val request = async { exchange.receive("paired", "offer") }
        testScheduler.runCurrent()
        exchange.reply("paired", "ack")
        assertEquals("ack", request.await())
    }

    @Test
    fun outgoingRequestsRequireAnAttachedSession() = runTest {
        val exchange = FileClientExchange()
        assertFailsWith<IllegalStateException> { exchange.request("offer") }
        var sent: String? = null
        exchange.attach { sent = it }
        val request = async { exchange.request("offer") }
        testScheduler.runCurrent()
        assertEquals("offer", sent)
        exchange.acceptResponse("ack")
        assertEquals("ack", request.await())
        exchange.detach()
        assertEquals(false, exchange.isConnected.value)
    }

    @Test
    fun fileProofIsSeparatedByRoleAndNonce() {
        val crypto = com.cross.sync.syncing.network.crypto.AesGcmCryptoEngine()
        val key = crypto.generateKey()
        val client = FileTransferProtocol.proof(crypto, key, "client", "device", "server", "client")
        val server = FileTransferProtocol.proof(crypto, key, "server", "device", "server", "client")
        val changed = FileTransferProtocol.proof(crypto, key, "client", "device", "other", "client")
        kotlin.test.assertNotEquals(client, server)
        kotlin.test.assertNotEquals(client, changed)
    }
}
