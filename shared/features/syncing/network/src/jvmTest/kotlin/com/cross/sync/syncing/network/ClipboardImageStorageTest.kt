package com.cross.sync.syncing.network

import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull

@OptIn(ExperimentalEncodingApi::class)
class ClipboardImageStorageTest {
    @Test
    fun onlyBoundedPngDataIsAccepted() {
        val png = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 1, 2, 3)
        val encoded = Base64.encode(png)
        val path = assertNotNull(ClipboardImageStorage.save(encoded))
        try {
            assertEquals(encoded, ClipboardImageStorage.read(path))
            assertNull(ClipboardImageStorage.save(Base64.encode("not png".encodeToByteArray())))
            assertNull(ClipboardImageStorage.save("A".repeat(((MAX_CLIPBOARD_IMAGE_BYTES + 2) / 3) * 4 + 1)))
        } finally {
            File(path).delete()
        }
    }
}
