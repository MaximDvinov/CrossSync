package com.cross.sync

import android.content.ClipData
import android.content.Context
import androidx.core.content.FileProvider
import com.cross.sync.setting.domain.SettingPreferencesStore
import com.cross.sync.clipboard.domain.entity.ClipboardObservation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.util.UUID
import com.cross.sync.clipboard.data.ClipboardManager
import com.cross.sync.clipboard.domain.entity.CopiedData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Clock

class AndroidClipboardManager(
    private val context: Context,
    private val preferences: SettingPreferencesStore,
) : ClipboardManager {
    private val clipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

    private val state = MutableStateFlow<CopiedData?>(null)
    private val changes = MutableSharedFlow<ClipboardObservation>(extraBufferCapacity = 8)
    override fun observeChanges(): Flow<ClipboardObservation> = changes
    private var isInitialized = false
    private var skipNextClipboardCallback = false
    private var suppressClipboardEchoUntilMillis: Long = 0L
    private var suppressClipboardEchoText: String? = null

    private val clipboardListener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
        if (skipNextClipboardCallback) {
            skipNextClipboardCallback = false
            return@OnPrimaryClipChangedListener
        }
        val clipboardData = readClipboardData()
        if (clipboardData is CopiedData.Text && shouldSuppressEcho(clipboardData.text)) {
            return@OnPrimaryClipChangedListener
        }
        state.value = clipboardData
        if (clipboardData != null) changes.tryEmit(ClipboardObservation(clipboardData, null, null, null))
    }

    override fun observeData(): StateFlow<CopiedData?> {
        return state
    }

    override suspend fun setTransientData(data: CopiedData) {
        val text = when (data) {
            is CopiedData.Text -> data.text
            is CopiedData.FormattedText -> data.plainText
            else -> error("Only text can be written privately")
        }
        val clip = ClipData.newPlainText("CrossSync", text)
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        skipNextClipboardCallback = true
        clipboardManager.setPrimaryClip(clip)
        registerClipboardEchoSuppression(text)
    }

    override suspend fun setData(data: CopiedData) {
        skipNextClipboardCallback = true
        val text = when (data) {
            is CopiedData.Text -> data.text
            is CopiedData.FormattedText -> data.plainText
            is CopiedData.Image -> data.imagePath
            is CopiedData.File -> data.filePaths.joinToString("\n")
        }

        if (data is CopiedData.Image) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.received-files", File(data.imagePath))
            clipboardManager.setPrimaryClip(ClipData.newUri(context.contentResolver, "CrossSync", uri))
        } else {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("CrossSync", text))
        }

        registerClipboardEchoSuppression(text)
        state.value = data
    }

    override suspend fun getData(): CopiedData? {
        val data = readClipboardData()
        state.value = data
        return data
    }

    override fun init(): StateFlow<CopiedData?> {
        if (!isInitialized) {
            clipboardManager.addPrimaryClipChangedListener(clipboardListener)
            isInitialized = true
        }
        state.value = readClipboardData()
        return state
    }

    private fun readClipboardData(): CopiedData? {
        val primaryClip = clipboardManager.primaryClip ?: return null
        if (primaryClip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) return null
        if (primaryClip.itemCount <= 0) return null

        if (android.os.Build.VERSION.SDK_INT >= 24 &&
            primaryClip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) return null
        val item = primaryClip.getItemAt(0)
        val uri = item.uri
        if (uri != null && preferences.getClipboardImagesEnabled() &&
            context.contentResolver.getType(uri) == "image/png") {
            val image = runCatching {
                val directory = File(context.cacheDir, "crosssync-clipboard-images")
                check(directory.mkdirs() || directory.isDirectory)
                val file = File(directory, UUID.randomUUID().toString() + ".png")
                try {
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        file.outputStream().use { output ->
                            val buffer = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= 1024 * 1024)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    CopiedData.Image(file.name.hashCode().toLong(), file.absolutePath, applicationId = "android.system")
                } catch (error: Exception) {
                    file.delete()
                    throw error
                }
            }.getOrNull()
            if (image != null) return image
        }
        val text = item.text?.toString()?.takeIf { it.isNotBlank() }
            ?: item.coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
            ?: return null

        return CopiedData.Text(
            id = text.hashCode().toLong(),
            text = text,
            dateTime = Clock.System.now(),
            applicationId = "android.system"
        )
    }

    private fun registerClipboardEchoSuppression(text: String?) {
        suppressClipboardEchoText = text?.trim()?.takeIf { it.isNotEmpty() }
        suppressClipboardEchoUntilMillis = System.currentTimeMillis() + CLIPBOARD_ECHO_SUPPRESSION_MS
    }

    private fun shouldSuppressEcho(text: String): Boolean {
        val normalized = text.trim()
        if (normalized.isEmpty()) return false
        val suppressionText = suppressClipboardEchoText ?: return false
        if (System.currentTimeMillis() > suppressClipboardEchoUntilMillis) return false
        return normalized == suppressionText
    }

    private companion object {
        private const val CLIPBOARD_ECHO_SUPPRESSION_MS = 2500L
    }
}
