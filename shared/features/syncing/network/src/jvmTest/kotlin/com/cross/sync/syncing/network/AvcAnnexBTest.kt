package com.cross.sync.syncing.network

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class AvcAnnexBTest {
    @Test
    fun normalizesSamplesAndConfiguration() {
        val annex = byteArrayOf(0, 0, 0, 1, 0x65, 0x11)
        assertContentEquals(annex, AvcAnnexB.normalize(annex))
        assertContentEquals(annex, AvcAnnexB.normalize(byteArrayOf(0, 0, 0, 2, 0x65, 0x11)))
        val config = byteArrayOf(1, 100, 0, 31, -1, -31, 0, 2, 0x67, 1, 1, 0, 2, 0x68, 2)
        assertContentEquals(
            byteArrayOf(0, 0, 0, 1, 0x67, 1, 0, 0, 0, 1, 0x68, 2),
            AvcAnnexB.normalize(config, configuration = true),
        )
        assertFailsWith<IllegalArgumentException> { AvcAnnexB.normalize(byteArrayOf(0, 0, 0, 9, 0x65)) }
    }
}
