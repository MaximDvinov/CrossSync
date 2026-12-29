package com.cross.sync.syncing.network

import java.io.File
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
internal actual object ClipboardImageStorage {
    actual fun read(path: String): String? = runCatching {
        val file = File(path)
        require(file.isFile && file.length() in 1..MAX_CLIPBOARD_IMAGE_BYTES.toLong())
        val bytes = file.readBytes()
        require(bytes.size <= MAX_CLIPBOARD_IMAGE_BYTES && isPng(bytes))
        Base64.encode(bytes)
    }.getOrNull()

    actual fun save(base64: String): String? = runCatching {
        require(base64.length <= ((MAX_CLIPBOARD_IMAGE_BYTES + 2) / 3) * 4)
        val bytes = Base64.decode(base64)
        require(bytes.size <= MAX_CLIPBOARD_IMAGE_BYTES && isPng(bytes))
        val directory = File(System.getProperty("java.io.tmpdir"), "crosssync-clipboard-images")
        check(directory.mkdirs() || directory.isDirectory)
        File(directory, UUID.randomUUID().toString() + ".png").apply { writeBytes(bytes) }.absolutePath
    }.getOrNull()

    private fun isPng(bytes: ByteArray): Boolean =
        bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
}
