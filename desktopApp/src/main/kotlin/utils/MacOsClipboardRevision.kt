package utils

import MacAccessibilityPermission
import com.sun.jna.Library
import com.sun.jna.Native
import notifications.macOsNotificationBridgeFile

internal object MacOsClipboardRevision {
    private val library: ClipboardRevisionLibrary? by lazy {
        if (!MacAccessibilityPermission.isMacOs) return@lazy null
        val file = macOsNotificationBridgeFile() ?: return@lazy null
        runCatching { Native.load(file.absolutePath, ClipboardRevisionLibrary::class.java) }.getOrNull()
    }

    fun writePrivate(text: String): Long? = runCatching { library?.crosssync_clipboard_write_private(text)?.takeIf { it >= 0 } }.getOrNull()
    fun isSensitive(): Boolean = runCatching { library?.crosssync_clipboard_is_sensitive() == 1 }.getOrDefault(false)
    fun current(): Long? = runCatching { library?.crosssync_clipboard_change_count() }.getOrNull()
}

private interface ClipboardRevisionLibrary : Library {
    fun crosssync_clipboard_change_count(): Long
    fun crosssync_clipboard_is_sensitive(): Int
    fun crosssync_clipboard_write_private(text: String): Long
}
