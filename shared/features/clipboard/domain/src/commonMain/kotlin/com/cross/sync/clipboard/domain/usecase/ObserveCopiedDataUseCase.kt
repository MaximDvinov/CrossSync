package com.cross.sync.clipboard.domain.usecase

import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository
import kotlinx.coroutines.flow.Flow

class ObserveCopiedDataUseCase(
    private val repository: LocalClipboardRepository,
) {
    operator fun invoke(): Flow<List<CopiedData>> {
        return repository.observeCopiedData()
    }

    fun observePage(
        offset: Int,
        limit: Int,
        categoryId: Long?,
        uncategorized: Boolean,
        query: String? = null,
    ): Flow<List<CopiedData>> = repository.observeCopiedDataPage(offset, limit, categoryId, uncategorized, query)

    suspend fun getPage(
        offset: Int,
        limit: Int,
        categoryId: Long?,
        uncategorized: Boolean,
        query: String? = null,
    ): List<CopiedData> = repository.getCopiedDataPage(offset, limit, categoryId, uncategorized, query)
}
