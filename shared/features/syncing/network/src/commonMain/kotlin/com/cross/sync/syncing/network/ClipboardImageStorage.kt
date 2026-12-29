package com.cross.sync.syncing.network

/** Transfers only bounded PNG data, never a path from another device. */
internal const val MAX_CLIPBOARD_IMAGE_BYTES = 1024 * 1024

internal expect object ClipboardImageStorage {
    fun read(path: String): String?
    fun save(base64: String): String?
}

internal fun com.cross.sync.clipboard.domain.entity.CopiedData.Image.toImagePayload():
    com.cross.sync.syncing.network.model.SyncPayloadDto.ClipboardImagePayload? {
    val encoded = ClipboardImageStorage.read(imagePath) ?: return null
    return com.cross.sync.syncing.network.model.SyncPayloadDto.ClipboardImagePayload(id, dateTime, applicationId, encoded)
}

internal fun com.cross.sync.syncing.network.model.SyncPayloadDto.ClipboardImagePayload.toImage():
    com.cross.sync.clipboard.domain.entity.CopiedData.Image? {
    val path = ClipboardImageStorage.save(base64) ?: return null
    return com.cross.sync.clipboard.domain.entity.CopiedData.Image(id, path, dateTime, applicationId)
}
