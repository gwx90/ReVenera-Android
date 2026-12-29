package com.github.gwx90.revenera.feature.explore.ui

import androidx.lifecycle.ViewModel
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.feature.details.data.call
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.feature.details.data.ComicMapping
import com.github.gwx90.revenera.feature.details.data.OptionGroup
import com.github.gwx90.revenera.feature.details.data.categoryComics
import com.github.gwx90.revenera.feature.details.data.categoryComicsDeclared
import com.github.gwx90.revenera.feature.details.data.categoryComicsHasOptionLoader
import com.github.gwx90.revenera.feature.details.data.categoryComicsOptionGroups
import com.github.gwx90.revenera.feature.details.data.categoryComicsOptions
import com.github.gwx90.revenera.feature.details.data.mergeSelection
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun ComicSource.ranking() = (metadata["categoryComics"] as? Map<*, *>)?.get("ranking") as? Map<*, *>

data class CategoryComicsUiState(
    val periods: Map<String, String> = emptyMap(),
    val next: String? = null,
    val cursorPaging: Boolean = false,
    val loading: Boolean = true,
    val error: String? = null,
    val groups: List<OptionGroup> = emptyList(),
    val selection: List<String> = emptyList(),
    val comics: List<Comic> = emptyList(),
    val page: Int = 1,
    val maxPage: Int? = null,
    val loadingMore: Boolean = false,
    val message: String? = null,
) {
    val hasMore: Boolean get() = if (cursorPaging) next != null else maxPage == null || page < maxPage
}

/** Comics of one category with its option chips and paging. */
@HiltViewModel
class CategoryComicsViewModel @Inject constructor(
    private val manager: ComicSourceManager,
) : ViewModel() {
    internal fun source(key: String) = manager.find(key)

    private val _state = MutableStateFlow(CategoryComicsUiState())
    val state: StateFlow<CategoryComicsUiState> = _state.asStateFlow()

    private var sourceKey: String = ""
    private var category: String = ""
    private var param: String? = null
    private var pendingOptions: List<String>? = null
    private var job: Job? = null
    private var requestNumber = 0

    fun loadRanking(sourceKey: String) {
        if (sourceKey == this.sourceKey && state.value.periods.isNotEmpty()) return
        load(sourceKey, RANKING_TITLE, RANKING_PARAM)
    }

    fun load(
        sourceKey: String,
        category: String,
        param: String?,
        initialOptions: List<String> = emptyList(),
    ) {
        this.sourceKey = sourceKey
        this.category = category
        this.param = param
        pendingOptions = initialOptions
        job?.cancel()
        val request = ++requestNumber
        job = viewModelScope.launch {
            _state.update { CategoryComicsUiState() }
            manager.initialize()
            val source = manager.find(sourceKey)
            if (source == null || !source.categoryComicsDeclared()) {
                if (request == requestNumber) {
                    _state.update { it.copy(loading = false, error = "该源不支持分类漫画") }
                }
                return@launch
            }
            try {
                if (category == RANKING_TITLE && param == RANKING_PARAM) {
                    val rank = source.ranking() ?: error("该源不支持排行榜")
                    val periods = ComicMapping.optionGroups(listOf(rank)).firstOrNull()?.options
                        ?: error("没有可用的排行周期")
                    if (request != requestNumber) return@launch
                    pendingOptions = null
                    _state.update {
                        it.copy(periods = periods, selection = listOf(periods.keys.first()), cursorPaging = rank["load"] == null)
                    }
                    fetch(page = 1, append = false, request = request)
                    return@launch
                }
                val groups = if (source.categoryComicsHasOptionLoader()) {
                    source.categoryComicsOptions(category, param)
                } else {
                    source.categoryComicsOptionGroups().orEmpty().filter { ComicMapping.visible(it, category) }
                }
                if (request != requestNumber) return@launch
                pendingOptions = null
                _state.update {
                    it.copy(
                        groups = groups,
                        selection = mergeSelection(ComicMapping.defaultSelection(groups), initialOptions),
                    )
                }
                fetch(page = 1, append = false, request = request)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request == requestNumber) {
                    _state.update { it.copy(loading = false, error = error.message ?: "加载失败") }
                }
            }
        }
    }

    fun selectOption(index: Int, value: String) {
        _state.update { state ->
            state.copy(
                selection = state.selection.mapIndexed { position, current ->
                    if (position == index) value else current
                },
            )
        }
        reload()
    }

    fun reload() {
        pendingOptions?.let { return load(sourceKey, category, param, it) }
        job?.cancel()
        val request = ++requestNumber
        job = viewModelScope.launch {
            _state.update { it.copy(loading = true, loadingMore = false, comics = emptyList(), page = 1, next = null, maxPage = null, error = null) }
            try {
                fetch(page = 1, append = false, request = request)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request == requestNumber) {
                    _state.update { it.copy(loading = false, error = error.message ?: "加载失败") }
                }
            }
        }
    }

    fun loadMore() {
        val state = _state.value
        if (state.loading || state.loadingMore || state.error != null || !state.hasMore) return
        val request = ++requestNumber
        _state.update { it.copy(loadingMore = true) }
        job = viewModelScope.launch {
            try {
                fetch(page = state.page + 1, append = true, request = request)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request == requestNumber) {
                    _state.update { it.copy(loadingMore = false) }
                    notify(error.message ?: "加载失败")
                }
            }
        }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private suspend fun fetch(page: Int, append: Boolean, request: Int) {
        val source = manager.find(sourceKey) ?: error("源不存在")
        val current = _state.value
        val result = if (current.periods.isEmpty()) {
            source.categoryComics(category, param, current.selection, page)
        } else {
            val method = if (current.cursorPaging) "loadWithNext" else "load"
            val args = listOf(current.selection.single(), if (current.cursorPaging) current.next else page)
            source.call("categoryComics.ranking.$method", args) { ComicMapping.page(it, source.key) }
        }
        if (request != requestNumber) return
        _state.update {
            it.copy(
                loading = false,
                loadingMore = false,
                error = null,
                comics = if (append) it.comics + result.comics else result.comics,
                page = page,
                next = result.next?.takeIf { cursor -> cursor.isNotBlank() && cursor != current.next },
                maxPage = result.maxPage ?: it.maxPage ?: page.takeIf { result.comics.isEmpty() },
            )
        }
    }

    private fun notify(text: String) = _state.update { it.copy(message = text) }
}
