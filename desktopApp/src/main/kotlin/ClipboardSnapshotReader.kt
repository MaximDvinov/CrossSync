import com.cross.sync.clipboard.domain.entity.CopiedData

/** Avoids decoding unchanged images/RTF on every poll; unavailable revisions use full reads. */
internal class ClipboardSnapshotReader(private val revision: () -> Long?) {
    private var lastRevision: Long? = null
    private var snapshot: CopiedData? = null

    @Synchronized
    fun read(load: () -> CopiedData?): CopiedData? = readWithRevision(load).data

    @Synchronized
    fun readWithRevision(load: () -> CopiedData?): ClipboardSnapshot {
        val beforeRead = revision()
        if (beforeRead != null && beforeRead == lastRevision && snapshot != null) {
            return ClipboardSnapshot(snapshot, beforeRead)
        }
        snapshot = null
        lastRevision = null
        val data = load()
        val afterRead = revision()
        // A failed read or a clipboard change during decoding must be retried next time.
        if (data != null && beforeRead != null && beforeRead == afterRead) {
            lastRevision = beforeRead
            snapshot = data
            return ClipboardSnapshot(data, beforeRead)
        }
        return ClipboardSnapshot(data, null)
    }
}

internal data class ClipboardSnapshot(
    val data: CopiedData?,
    val revision: Long?,
)
