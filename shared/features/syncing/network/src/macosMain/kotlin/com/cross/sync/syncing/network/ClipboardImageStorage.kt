package com.cross.sync.syncing.network

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalForeignApi::class, ExperimentalUuidApi::class)
internal actual object ClipboardImageStorage {
    actual fun read(path: String): String? = runCatching {
        val handle = NSFileHandle.fileHandleForReadingAtPath(path) ?: return null
        val data = try { handle.readDataOfLength((MAX_CLIPBOARD_IMAGE_BYTES + 1).toULong()) }
            finally { handle.closeFile() }
        require(data.length in 8uL..MAX_CLIPBOARD_IMAGE_BYTES.toULong())
        val encoded = data.base64EncodedStringWithOptions(0u)
        require(encoded.startsWith("iVBORw0KGgo"))
        encoded
    }.getOrNull()

    actual fun save(base64: String): String? = runCatching {
        require(base64.length <= ((MAX_CLIPBOARD_IMAGE_BYTES + 2) / 3) * 4 && base64.startsWith("iVBORw0KGgo"))
        val data = NSData.create(base64EncodedString = base64, options = 0u) ?: return null
        require(data.length <= MAX_CLIPBOARD_IMAGE_BYTES.toULong())
        val directory = NSHomeDirectory() + "/Library/Application Support/CrossSyncNative/Images"
        check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null))
        val path = "$directory/${Uuid.random()}.png"
        require(data.writeToFile(path, atomically = true))
        path
    }.getOrNull()
}
