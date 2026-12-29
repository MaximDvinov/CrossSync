@file:OptIn(ExperimentalUuidApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.cross.sync.clipboard.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cross.sync.clipboard.domain.usecase.AddCopiedDataToCategoryUseCase
import com.cross.sync.clipboard.domain.usecase.AddCopiedDataUseCase
import com.cross.sync.clipboard.domain.usecase.ClearCopiedDataByIdUseCase
import com.cross.sync.clipboard.domain.usecase.ClearUncategorizedCopiedDataUseCase
import com.cross.sync.clipboard.domain.usecase.DeleteCopiedDataByIdUseCase
import com.cross.sync.clipboard.domain.usecase.GetApplicationsUseCase
import com.cross.sync.clipboard.domain.usecase.InitClipboardManagerUseCase
import com.cross.sync.clipboard.domain.usecase.ObserveCategoryUseCase
import com.cross.sync.clipboard.domain.usecase.ObserveCopiedDataByCategoryUseCase
import com.cross.sync.clipboard.domain.usecase.ObserveCopiedDataUseCase
import com.cross.sync.clipboard.domain.usecase.ObserveCurrentCopiedDataUseCase
import com.cross.sync.clipboard.domain.usecase.ObserveUncategorizedCopiedDataUseCase
import com.cross.sync.clipboard.presentation.model.CategoryStable
import com.cross.sync.clipboard.presentation.model.CopiedDataStable
import com.cross.sync.clipboard.presentation.model.toStable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.collections.map
import kotlin.uuid.ExperimentalUuidApi

data class ClipboardState(
    val copiedDataList: List<CopiedDataStable> = listOf(),
    val currentCopiedData: CopiedDataStable? = null,
    val categories: List<CategoryStable> = listOf(),
    val selectedCategory: CategoryStable? = null,
    val hasMoreCopiedData: Boolean = false,
    val historyQuery: String = "",
    val isHistoryLoading: Boolean = false,
)

class ClipboardViewModel(
    private val addCopiedDataUseCase: AddCopiedDataUseCase,
    private val initClipboardManagerUseCase: InitClipboardManagerUseCase,
    private val deleteCopiedDataByIdUseCase: DeleteCopiedDataByIdUseCase,
    private val observeCopiedDataUseCase: ObserveCopiedDataUseCase,
    observeCurrentCopiedDataUseCase: ObserveCurrentCopiedDataUseCase,
    observeCategoryUseCase: ObserveCategoryUseCase,
    private val observeCopiedDataByCategoryUseCase: ObserveCopiedDataByCategoryUseCase,
    private val observeUncategorizedCopiedDataUseCase: ObserveUncategorizedCopiedDataUseCase,
    private val getApplicationsUseCase: GetApplicationsUseCase,
    private val clearCopiedDataByIdUseCase: ClearCopiedDataByIdUseCase,
    private val clearUncategorizedCopiedDataUseCase: ClearUncategorizedCopiedDataUseCase,
    private val addCopiedDataToCategory: AddCopiedDataToCategoryUseCase,
    private val initializeClipboard: Boolean = true,
) : ViewModel() {
    private val copiedDataFlow = observeCurrentCopiedDataUseCase().map { it?.toStable() }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Lazily,
        initialValue = null
    )

    private val categories =
        observeCategoryUseCase().map { it.map { category -> category.toStable() } }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Lazily,
            initialValue = listOf()
        )

    private val _state = MutableStateFlow(ClipboardState(isHistoryLoading = true))
    val state = _state.asStateFlow()

    private data class HistoryRequest(
        val categoryId: Long? = null,
        val query: String = "",
        val limit: Int = COPIED_DATA_PAGE_SIZE,
        val revision: Int = 0,
    )

    private val historyRequest = MutableStateFlow(HistoryRequest())
    private val historyLimits = mutableMapOf<Pair<Long?, String>, Int>()

    init {
        if (initializeClipboard) {
            viewModelScope.launch { initClipboardManagerUseCase() }
        }

        viewModelScope.launch {
            historyRequest.flatMapLatest { request ->
                observeHistory(request).map { request to it }
            }.combine(getApplicationsUseCase()) { (request, data), applications ->
                val apps = applications.associateBy { it.id }
                val items = data.take(request.limit).map { it.toStable(apps[it.applicationId]) }
                Triple(request, items, data.size > request.limit)
            }.collect { (request, items, hasMore) ->
                if (request == historyRequest.value) {
                    _state.update {
                        it.copy(
                            copiedDataList = items,
                            historyQuery = request.query,
                            hasMoreCopiedData = hasMore,
                            isHistoryLoading = false,
                        )
                    }
                }
            }
        }

        viewModelScope.launch {
            copiedDataFlow.collect { current ->
                _state.update { it.copy(currentCopiedData = current) }
            }
        }

        viewModelScope.launch {
            categories.collect { categories ->
                val selected = _state.value.selectedCategory
                _state.update { it.copy(categories = categories) }
                if (selected != null && selected.id >= 0) {
                    val updated = categories.firstOrNull { it.id == selected.id }
                    if (updated == null) selectCategory()
                    else _state.update { it.copy(selectedCategory = updated) }
                }
            }
        }
    }

    fun selectCategory(category: CategoryStable? = null) {
        val categoryId = category?.id?.takeUnless { it == CategoryStable.ALL.id }
        val current = historyRequest.value
        if (current.categoryId == categoryId) {
            _state.update { it.copy(selectedCategory = category) }
            return
        }

        _state.update {
            it.copy(
                selectedCategory = category,
                copiedDataList = emptyList(),
                hasMoreCopiedData = false,
                isHistoryLoading = true,
            )
        }
        historyRequest.value = current.copy(
            categoryId = categoryId,
            limit = historyLimits[categoryId to current.query] ?: COPIED_DATA_PAGE_SIZE,
            revision = current.revision + 1,
        )
    }

    fun searchHistory(query: String) {
        val current = historyRequest.value
        val normalizedQuery = query.trim()
        if (current.query == normalizedQuery) return

        _state.update {
            it.copy(
                copiedDataList = emptyList(),
                historyQuery = normalizedQuery,
                hasMoreCopiedData = false,
                isHistoryLoading = true,
            )
        }
        historyLimits.keys.removeAll { (_, savedQuery) -> savedQuery.isNotEmpty() }
        historyRequest.value = current.copy(
            query = normalizedQuery,
            limit = historyLimits[current.categoryId to normalizedQuery] ?: COPIED_DATA_PAGE_SIZE,
            revision = current.revision + 1,
        )
    }

    fun loadMoreCopiedData() {
        val current = historyRequest.value
        val currentState = _state.value
        if (!currentState.hasMoreCopiedData || currentState.copiedDataList.size < current.limit) return

        val nextLimit = current.limit + COPIED_DATA_PAGE_SIZE
        historyLimits[current.categoryId to current.query] = nextLimit
        historyRequest.value = current.copy(limit = nextLimit)
    }

    suspend fun copyCopiedData(data: CopiedDataStable): Long? = addCopiedDataUseCase(data.id)

    fun addCopiedData(data: CopiedDataStable) {
        viewModelScope.launch {
            copyCopiedData(data)
        }
    }

    fun setPinned(id: Long, pinned: Boolean) {
        viewModelScope.launch { addCopiedDataToCategory.setPinned(id, pinned) }
    }

    fun addCopiedDataToCategory(categoryId: Long, data: CopiedDataStable) {
        viewModelScope.launch {
            addCopiedDataToCategory(categoryId, data.id)
        }
    }

    fun moveCopiedDataToCategory(categoryId: Long, data: CopiedDataStable) {
        val source = _state.value.selectedCategory?.id?.takeIf { it >= 0 }
        viewModelScope.launch { addCopiedDataToCategory.move(data.id, source, categoryId) }
    }


    fun deleteCopiedData(copiedData: CopiedDataStable) {
        viewModelScope.launch {
            deleteCopiedDataByIdUseCase(copiedData.id)
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            val selectedCategory = _state.value.selectedCategory
            if (selectedCategory?.id == CategoryStable.UNCATEGORIZED.id) {
                clearUncategorizedCopiedDataUseCase()
            } else {
                clearCopiedDataByIdUseCase(selectedCategory?.id)
            }
        }
    }

    private fun observeHistory(request: HistoryRequest) = with(request) {
        val queryFilter = query.ifEmpty { null }
        val fetchLimit = limit + 1
        when (val id = categoryId) {
            null -> observeCopiedDataUseCase.observePage(0, fetchLimit, null, false, queryFilter)
            CategoryStable.UNCATEGORIZED.id -> observeUncategorizedCopiedDataUseCase.observePage(0, fetchLimit, queryFilter)
            else -> observeCopiedDataByCategoryUseCase.observePage(id, 0, fetchLimit, queryFilter)
        }
    }

    private companion object {
        const val COPIED_DATA_PAGE_SIZE = 50
    }
}
