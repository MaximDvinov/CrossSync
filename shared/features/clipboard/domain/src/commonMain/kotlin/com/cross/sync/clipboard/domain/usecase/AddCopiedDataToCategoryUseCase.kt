package com.cross.sync.clipboard.domain.usecase

import com.cross.sync.clipboard.domain.entity.Category
import com.cross.sync.clipboard.domain.repository.LocalClipboardRepository

class AddCopiedDataToCategoryUseCase(
    private val localClipboardRepository: LocalClipboardRepository,
) {
    suspend operator fun invoke(categoryId: Long, copiedDataId: Long) {
        localClipboardRepository.addCopiedDataToCategory(copiedDataId, categoryId)
    }
    suspend fun setPinned(copiedDataId: Long, pinned: Boolean) {
        if (pinned) {
            localClipboardRepository.addCategory(Category(PINNED_CATEGORY_ID, "Pinned"))
            localClipboardRepository.addCopiedDataToCategory(copiedDataId, PINNED_CATEGORY_ID)
        } else {
            localClipboardRepository.removeCopiedDataFromCategory(copiedDataId, PINNED_CATEGORY_ID)
        }
    }

    suspend fun move(copiedDataId: Long, fromCategoryId: Long?, toCategoryId: Long) {
        localClipboardRepository.moveCopiedDataToCategory(copiedDataId, fromCategoryId, toCategoryId)
    }
}

const val PINNED_CATEGORY_ID = -3L
