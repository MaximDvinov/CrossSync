package com.cross.sync.clipboard.domain.repository

import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.entity.ClipboardObservation
import com.cross.sync.clipboard.domain.entity.ClipboardWriteOutcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect

interface SystemClipboardRepository {
    suspend fun setData(copiedData: CopiedData)
    suspend fun setTransientData(copiedData: CopiedData) {
        error("Private clipboard delivery is unavailable on this platform")
    }
    suspend fun setData(copiedData: CopiedData, shouldSync: Boolean) = setData(copiedData)
    suspend fun setData(copiedData: CopiedData, sourceDeviceId: String?, eventId: String?) = setData(copiedData)
    suspend fun clipboardRevision(): Long? = null
    suspend fun setDataWithRevision(copiedData: CopiedData): Long? {
        setData(copiedData)
        return null
    }
    suspend fun setDataIfRevision(copiedData: CopiedData, expectedRevision: Long): ClipboardWriteOutcome {
        return ClipboardWriteOutcome.Failed("Conditional clipboard writes are unavailable.")
    }
    suspend fun getData(): CopiedData?
    fun observeData(): StateFlow<CopiedData?>
    fun observeChanges(): Flow<ClipboardObservation> = kotlinx.coroutines.flow.flow {
        observeData().collect { data ->
            if (data != null) emit(ClipboardObservation(data, null, null, null))
        }
    }
    fun initClipboardManager(): StateFlow<CopiedData?>
}
