import com.cross.sync.clipboard.domain.entity.ClipboardObservation
import com.cross.sync.clipboard.domain.entity.CopiedData
import java.util.UUID

/** Tracks content on platforms without a revision and exact revisions where available. */
internal class DesktopClipboardRevisionTracker(
    private val createEventId: () -> String = { UUID.randomUUID().toString() },
) {
    private var lastRevision: Long? = null
    private var lastData: CopiedData? = null

    @Synchronized
    fun initialObservation(data: CopiedData?, revision: Long?): ClipboardObservation? {
        if (data == null) return null
        lastData = data
        lastRevision = revision
        return observation(data, revision)
    }

    @Synchronized
    fun observe(data: CopiedData?, revision: Long?): ClipboardObservation? {
        if (data == null) return null
        val changed = if (revision != null) revision != lastRevision else data != lastData
        if (!changed) return null
        lastData = data
        lastRevision = revision
        return observation(data, revision)
    }

    @Synchronized
    fun recordWrite(
        data: CopiedData,
        revision: Long?,
        sourceDeviceId: String?,
        eventId: String?,
        shouldSync: Boolean,
        isRemote: Boolean,
    ): ClipboardObservation? {
        if (revision != null) {
            if (revision == lastRevision) return null
            lastRevision = revision
            lastData = data
            return ClipboardObservation(
                data = data,
                revision = revision,
                eventId = eventId ?: createEventId(),
                sourceDeviceId = sourceDeviceId,
                isRemote = isRemote,
                shouldSync = shouldSync,
            )
        }

        val change = observe(data, null) ?: return null
        return change.copy(shouldSync = shouldSync)
    }

    private fun observation(data: CopiedData, revision: Long?) = ClipboardObservation(
        data = data,
        revision = revision,
        eventId = revision?.let { createEventId() },
        sourceDeviceId = null,
    )
}
