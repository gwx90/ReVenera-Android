package com.github.gwx90.revenera.feature.explore.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.feature.details.data.CategoryItem
import com.github.gwx90.revenera.feature.details.data.CategoryPart
import com.github.gwx90.revenera.feature.details.data.CategoryPartType
import com.github.gwx90.revenera.feature.details.data.categoryData
import com.github.gwx90.revenera.feature.details.data.categoryItems
import com.github.gwx90.revenera.feature.details.data.rankingSpec
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CategoryPartState(
    val name: String,
    val type: CategoryPartType,
    val randomNumber: Int,
    /** Everything the source offers, kept for random re-sampling. */
    val allItems: List<CategoryItem> = emptyList(),
    val items: List<CategoryItem> = emptyList(),
    val loading: Boolean = false,
)

data class CategorySourceState(
    val sourceKey: String,
    val sourceName: String,
    val title: String,
    val parts: List<CategoryPartState>,
    val hasRanking: Boolean = false,
    val error: String? = null,
)

data class CategoriesUiState(
    val loading: Boolean = true,
    val sources: List<CategorySourceState> = emptyList(),
)

/** Category index: fixed, random and dynamic parts per source. */
@HiltViewModel
class CategoriesViewModel @Inject constructor(
    private val manager: ComicSourceManager,
) : ViewModel() {
    internal fun source(key: String) = manager.find(key)

    private val _state = MutableStateFlow(CategoriesUiState())
    val state: StateFlow<CategoriesUiState> = _state.asStateFlow()

    private var installed: List<ComicSource>? = null

    init {
        syncSources()
    }

    fun syncSources() {
        viewModelScope.launch {
            val snapshot = manager.initialize()
            // Manager keeps instances in order and replaces the instance even for same-key edits.
            if (snapshot == installed) return@launch
            installed = snapshot
            val sources = snapshot.mapNotNull { source ->
                val ranking = source.rankingSpec() != null
                val data = source.categoryData()
                if (data == null && !ranking) return@mapNotNull null
                CategorySourceState(
                    sourceKey = source.key,
                    sourceName = source.name,
                    title = data?.title ?: source.name,
                    hasRanking = ranking,
                    parts = data?.parts.orEmpty().map { part -> initialPart(part) },
                )
            }
            _state.update { it.copy(loading = false, sources = sources) }
            sources.forEach { loadDynamic(it.sourceKey) }
        }
    }

    /** Re-picks a random part, as the refresh button does in v1. */
    fun refreshRandom(sourceKey: String, partIndex: Int) {
        _state.update { state ->
            state.withPart(sourceKey, partIndex) { part ->
                if (part.type == CategoryPartType.RANDOM) {
                    part.copy(items = pickRandom(part.allItems, part.randomNumber))
                } else {
                    part
                }
            }
        }
    }

    private fun initialPart(part: CategoryPart) = CategoryPartState(
        name = part.name,
        type = part.type,
        randomNumber = part.randomNumber,
        allItems = part.items,
        items = if (part.type == CategoryPartType.RANDOM) pickRandom(part.items, part.randomNumber) else part.items,
    )

    fun loadDynamic(sourceKey: String) {
        val snapshot = installed ?: return
        val source = manager.find(sourceKey) ?: return
        if (source !in snapshot) return
        source.categoryData()?.parts.orEmpty().forEachIndexed { partIndex, part ->
            if (part.type != CategoryPartType.DYNAMIC) return@forEachIndexed
            _state.update { state -> state.withPart(sourceKey, partIndex) { it.copy(loading = true) } }
            viewModelScope.launch {
                try {
                    val items = source.categoryItems(part.index)
                    _state.update { state ->
                        if (installed !== snapshot) return@update state
                        state.withPart(sourceKey, partIndex) { current ->
                            current.copy(loading = false, allItems = items, items = items)
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _state.update { state ->
                        if (installed !== snapshot) return@update state
                        state.withPart(sourceKey, partIndex, error.message ?: "标签加载失败") {
                            it.copy(loading = false)
                        }
                    }
                }
            }
        }
    }

    private fun CategoriesUiState.withPart(
        sourceKey: String,
        partIndex: Int,
        error: String? = null,
        transform: (CategoryPartState) -> CategoryPartState,
    ): CategoriesUiState = copy(
        sources = sources.map { source ->
            if (source.sourceKey != sourceKey) {
                source
            } else {
                source.copy(error = error ?: source.error, parts = source.parts.mapIndexed { position, part ->
                    if (position == partIndex) transform(part) else part
                })
            }
        },
    )
}

/** Random categories are re-sampled without replacement. */
fun pickRandom(items: List<CategoryItem>, count: Int): List<CategoryItem> {
    if (count >= items.size) return items
    return items.shuffled().take(count.coerceAtLeast(1))
}
