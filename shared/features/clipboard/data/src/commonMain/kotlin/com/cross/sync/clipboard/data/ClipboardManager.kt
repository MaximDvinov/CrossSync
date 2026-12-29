package com.cross.sync.clipboard.data

import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.entity.ClipboardObservation
import com.cross.sync.clipboard.domain.entity.ClipboardWriteOutcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect

interface ClipboardManager {
    fun observeData(): StateFlow<CopiedData?>
    fun observeChanges(): Flow<ClipboardObservation> = kotlinx.coroutines.flow.flow {
        observeData().collect { data ->
            if (data != null) emit(ClipboardObservation(data, null, null, null))
        }
    }
    suspend fun setData(data: CopiedData)
    suspend fun setTransientData(data: CopiedData) {
        error("Private clipboard delivery is unavailable on this platform")
    }
    suspend fun setData(data: CopiedData, shouldSync: Boolean) = setData(data)
    suspend fun setData(data: CopiedData, sourceDeviceId: String?, eventId: String?) = setData(data)
    suspend fun clipboardRevision(): Long? = null
    suspend fun setDataWithRevision(data: CopiedData): Long? {
        setData(data)
        return null
    }
    suspend fun setDataIfRevision(data: CopiedData, expectedRevision: Long): ClipboardWriteOutcome {
        return ClipboardWriteOutcome.Failed("Conditional clipboard writes are unavailable.")
    }
    suspend fun getData(): CopiedData?
    fun init() : StateFlow<CopiedData?>
}
