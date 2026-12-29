package com.cross.sync.clipboard.domain.usecase

import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import kotlinx.coroutines.flow.Flow

class ObserveUncategorizedCopiedDataUseCase(
    private val repository: LocalClipboardRepository,
) {
    operator fun invoke(): Flow<List<CopiedData>> {
        return repository.observeUncategorizedCopiedData()
    }

    fun observePage(offset: Int, limit: Int, query: String? = null): Flow<List<CopiedData>> =
        repository.observeCopiedDataPage(offset, limit, categoryId = null, uncategorized = true, query = query)

    suspend fun getPage(offset: Int, limit: Int, query: String? = null): List<CopiedData> =
        repository.getCopiedDataPage(offset, limit, categoryId = null, uncategorized = true, query = query)
}
