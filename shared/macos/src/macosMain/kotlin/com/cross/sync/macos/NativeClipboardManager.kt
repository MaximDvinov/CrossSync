package com.cross.sync.macos

import com.cross.sync.clipboard.data.ClipboardManager
import com.cross.sync.clipboard.domain.entity.ClipboardObservation
import com.cross.sync.clipboard.domain.entity.ClipboardWriteOutcome
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.setting.domain.SettingPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal class NativeClipboardManager(
    private val desktop: DesktopServices,
    private val preferences: SettingPreferencesStore,
    private val scope: CoroutineScope,
) : ClipboardManager {
    private val data = MutableStateFlow<CopiedData?>(null)
    private val changes = MutableSharedFlow<ClipboardObservation>(replay = 1, extraBufferCapacity = 1)
    private var monitor: Job? = null
    private var revision: Int? = desktop.clipboardRevision()
    override fun init(): StateFlow<CopiedData?> {
        if (monitor == null) monitor = scope.launch(Dispatchers.Main) {
            while (true) {
                val nextRevision = desktop.clipboardRevision()
                if (revision != nextRevision) {
                    revision = nextRevision
                    val content = desktop.readClipboard()
                    if (content != null && !preferences.isApplicationExcluded(content.applicationId.orEmpty())) {
                        val copiedData = content.toDomain()
                        data.value = copiedData
                        changes.emit(
                            ClipboardObservation(
                                data = copiedData,
                                revision = nextRevision.toLong(),
                                eventId = newClipboardEventId(),
                                sourceDeviceId = null,
                            ),
                        )
                    }
                }
                delay(750)
            }
        }
        return data
    }
    override fun observeData(): StateFlow<CopiedData?> = data
    override fun observeChanges(): Flow<ClipboardObservation> = changes
    override suspend fun clipboardRevision(): Long? = revision?.toLong()
    override suspend fun getData(): CopiedData? = withContext(Dispatchers.Main) {
        desktop.readClipboard()?.toDomain()
    }
    override suspend fun setTransientData(data: CopiedData) = withContext(Dispatchers.Main) {
        val result = desktop.writeTransientClipboard(data.toNative())
        result.error?.let { error(it) }
        check(result.revision >= 0)
        revision = result.revision
    }

    override suspend fun setData(data: CopiedData) {
        writeClipboard(data, null, null, isRemote = false, shouldSync = true)
    }

    override suspend fun setData(data: CopiedData, shouldSync: Boolean) {
        writeClipboard(data, null, null, isRemote = false, shouldSync = shouldSync)
    }

    override suspend fun setData(data: CopiedData, sourceDeviceId: String?, eventId: String?) {
        writeClipboard(data, sourceDeviceId, eventId, isRemote = true, shouldSync = false)
    }

    override suspend fun setDataWithRevision(data: CopiedData): Long =
        writeClipboard(data, null, null, isRemote = false, shouldSync = true).toLong()

    override suspend fun setDataIfRevision(
        data: CopiedData,
        expectedRevision: Long,
    ): ClipboardWriteOutcome = withContext(Dispatchers.Main) {
        val result = desktop.writeClipboardIfRevision(data.toNative(), expectedRevision.toInt())
        result.currentRevision?.let { return@withContext ClipboardWriteOutcome.RevisionChanged(it.toLong()) }
        result.error?.let { return@withContext ClipboardWriteOutcome.Failed(it) }
        check(result.revision >= 0) { "Clipboard write returned no revision." }
        recordWrite(data, result.revision, sourceDeviceId = null, eventId = null, isRemote = false, shouldSync = false)
        ClipboardWriteOutcome.Written(result.revision.toLong())
    }

    private suspend fun writeClipboard(data: CopiedData, sourceDeviceId: String?, eventId: String?, isRemote: Boolean, shouldSync: Boolean): Int = withContext(Dispatchers.Main) {
        val result = desktop.writeClipboard(data.toNative())
        result.error?.let { error(it) }
        check(result.revision >= 0) { "Clipboard write returned no revision." }
        recordWrite(data, result.revision, sourceDeviceId, eventId, isRemote, shouldSync)
        result.revision
    }

    private suspend fun recordWrite(
        data: CopiedData,
        writtenRevision: Int,
        sourceDeviceId: String?,
        eventId: String?,
        isRemote: Boolean,
        shouldSync: Boolean,
    ) {
        revision = writtenRevision
        this@NativeClipboardManager.data.value = data
        changes.emit(
            ClipboardObservation(
                data = data,
                revision = writtenRevision.toLong(),
                eventId = eventId ?: newClipboardEventId(),
                sourceDeviceId = sourceDeviceId,
                isRemote = isRemote,
                shouldSync = shouldSync,
            ),
        )
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun newClipboardEventId(): String = Uuid.random().toString()
}

internal fun NativeClipboardContent.toDomain(): CopiedData {
    val id = (kind + text + paths.joinToString("\u0000")).hashCode().toLong()
    return when (kind) {
        "html", "rtf" -> CopiedData.FormattedText(id, text, "text/$kind", plainText, applicationId = applicationId)
        "image" -> CopiedData.Image(id, paths.first(), applicationId = applicationId)
        "files" -> CopiedData.File(id, paths, applicationId = applicationId)
        else -> CopiedData.Text(id, text, applicationId = applicationId)
    }
}

internal fun CopiedData.toNative(): NativeClipboardContent = when (this) {
    is CopiedData.Text -> NativeClipboardContent("text", text, text, emptyList(), applicationId)
    is CopiedData.FormattedText -> NativeClipboardContent(mimeType.substringAfter('/'), text, plainText, emptyList(), applicationId)
    is CopiedData.Image -> NativeClipboardContent("image", "", "", listOf(imagePath), applicationId)
    is CopiedData.File -> NativeClipboardContent("files", "", "", filePaths, applicationId)
}
