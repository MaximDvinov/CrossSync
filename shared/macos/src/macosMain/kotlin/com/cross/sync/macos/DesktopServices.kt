package com.cross.sync.macos

/** OS operations only. History, filtering and synchronization remain in Kotlin. */
interface DesktopServices {
    fun readClipboard(): NativeClipboardContent?
    fun clipboardRevision(): Int
    /** Returns the exact pasteboard revision from the synchronous write operation. */
    fun writeClipboard(content: NativeClipboardContent): NativeClipboardWriteResult
    fun writeTransientClipboard(content: NativeClipboardContent): NativeClipboardWriteResult
    /** Prepares first, then compares and writes against one pasteboard revision. */
    fun writeClipboardIfRevision(content: NativeClipboardContent, expectedRevision: Int): NativeClipboardWriteResult
    fun installedApplications(): List<NativeApplication>
    fun lanAddresses(): List<String>
    fun screenFrame(frame: String)
    fun screenEnded()
    fun fileFrame(deviceId: String, frame: String)
    fun deviceName(): String
    fun autoStartEnabled(): Boolean
    /** null means success; otherwise return a user-visible error. */
    fun setAutoStart(enabled: Boolean): String?
}

data class NativeClipboardWriteResult(
    val revision: Int,
    val error: String?,
    val currentRevision: Int? = null,
)

data class NativeApplication(val id: String, val name: String, val icon: String?, val path: String)
data class NativeClipboardContent(
    val kind: String,
    val text: String,
    val plainText: String,
    val paths: List<String>,
    val applicationId: String?,
)

/** CryptoKit adapter; does not own tokens, protocol validation or device state. */
interface CryptoOperations {
    fun generateKey(): String
    fun seal(plainText: String, base64Key: String): String
    fun open(cipherText: String, base64Key: String): String?
    fun hmac(message: String, base64Key: String): String
}
