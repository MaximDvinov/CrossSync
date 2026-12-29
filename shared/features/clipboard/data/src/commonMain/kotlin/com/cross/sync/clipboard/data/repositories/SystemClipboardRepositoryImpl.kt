package com.cross.sync.clipboard.data.repositories

import com.cross.sync.clipboard.data.ClipboardManager
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.entity.ClipboardObservation
import com.cross.sync.clipboard.domain.entity.ClipboardWriteOutcome
import com.cross.sync.clipboard.domain.repository.SystemClipboardRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

class SystemClipboardRepositoryImpl(
    private val clipboardManager: ClipboardManager
) : SystemClipboardRepository {
    override suspend fun setTransientData(copiedData: CopiedData) = clipboardManager.setTransientData(copiedData)

    override suspend fun setData(copiedData: CopiedData) {
        clipboardManager.setData(copiedData)
    }

    override suspend fun setData(copiedData: CopiedData, shouldSync: Boolean) {
        clipboardManager.setData(copiedData, shouldSync)
    }

    override suspend fun setData(copiedData: CopiedData, sourceDeviceId: String?, eventId: String?) {
        clipboardManager.setData(copiedData, sourceDeviceId, eventId)
    }

    override suspend fun clipboardRevision(): Long? = clipboardManager.clipboardRevision()

    override suspend fun setDataWithRevision(copiedData: CopiedData): Long? =
        clipboardManager.setDataWithRevision(copiedData)

    override suspend fun setDataIfRevision(copiedData: CopiedData, expectedRevision: Long): ClipboardWriteOutcome =
        clipboardManager.setDataIfRevision(copiedData, expectedRevision)

    override suspend fun getData(): CopiedData? {
        return clipboardManager.getData()
    }

    override fun observeData(): StateFlow<CopiedData?> {
        return clipboardManager.observeData()
    }

    override fun observeChanges(): Flow<ClipboardObservation> = clipboardManager.observeChanges()

    override fun initClipboardManager(): StateFlow<CopiedData?>{
        return clipboardManager.init()
    }
}
