package com.cross.sync.clipboard.domain.entity

sealed interface ClipboardWriteOutcome {
    data class Written(val revision: Long?) : ClipboardWriteOutcome
    data class RevisionChanged(val currentRevision: Long) : ClipboardWriteOutcome
    data class Failed(val message: String) : ClipboardWriteOutcome
}
