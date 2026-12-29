package com.cross.sync.clipboard.domain.repository

import com.cross.sync.clipboard.domain.entity.Category
import com.cross.sync.clipboard.domain.entity.CopiedData
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

interface LocalClipboardRepository {
    suspend fun addCopiedData(copiedData: CopiedData)
    suspend fun getLastCopiedData(): CopiedData?
    suspend fun getCopiedDataById(id: Long): CopiedData?
    suspend fun deleteCopiedDataById(id: Long)

    suspend fun addCategory(category: Category)
    suspend fun updateCategory(category: Category)
    suspend fun getCategoryById(id: Long): Category?
    suspend fun deleteCategoryById(id: Long)

    suspend fun replaceCategoryBindings(categoryId: Long, copiedDataIds: List<Long>) {}
    suspend fun removeCopiedDataFromCategory(copiedDataId: Long, categoryId: Long) {}
    suspend fun addCopiedDataToCategory(copiedDataId: Long, categoryId: Long)
    suspend fun moveCopiedDataToCategory(copiedDataId: Long, fromCategoryId: Long?, toCategoryId: Long)

    suspend fun getAllCopiedData(): List<CopiedData>
    suspend fun getAllCopiedDataIds(): List<Long> = getAllCopiedData().map { it.id }
    suspend fun clearAllCopiedDataInCategory(categoryId: Long?)
    suspend fun clearUncategorizedCopiedData()
    suspend fun clearCopiedDataOlderThan(olderThanEpochMillis: Long)

    fun observeCopiedData(): Flow<List<CopiedData>>
    fun observeCopiedDataByCategory(categoryId: Long): Flow<List<CopiedData>>
    fun observeUncategorizedCopiedData(): Flow<List<CopiedData>>
    fun observeCategories(): Flow<List<Category>>

    fun observeCopiedDataPage(
        offset: Int,
        limit: Int,
        categoryId: Long?,
        uncategorized: Boolean,
        query: String? = null,
    ): Flow<List<CopiedData>> {
        val source = when {
            uncategorized -> observeUncategorizedCopiedData()
            categoryId != null -> observeCopiedDataByCategory(categoryId)
            else -> observeCopiedData()
        }
        if (!query.isNullOrBlank()) {
            return source.map { data ->
                data.filter { copiedData ->
                    val content = when (copiedData) {
                        is CopiedData.Text -> copiedData.text
                        is CopiedData.FormattedText -> copiedData.plainText
                        is CopiedData.Image -> copiedData.imagePath
                        is CopiedData.File -> copiedData.filePaths.joinToString("\n")
                    }
                    content.contains(query, ignoreCase = true) ||
                        copiedData.applicationId.orEmpty().contains(query, ignoreCase = true)
                }.drop(offset).take(limit)
            }
        }
        return source.map { it.drop(offset).take(limit) }
    }

    suspend fun getCopiedDataPage(
        offset: Int,
        limit: Int,
        categoryId: Long?,
        uncategorized: Boolean,
        query: String? = null,
    ): List<CopiedData> = observeCopiedDataPage(offset, limit, categoryId, uncategorized, query).first()
}
