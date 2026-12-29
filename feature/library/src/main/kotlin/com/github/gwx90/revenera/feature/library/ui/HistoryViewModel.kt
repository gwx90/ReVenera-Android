package com.github.gwx90.revenera.feature.library.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.ComicDisplayMode
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.details.data.loadDetails
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val HistoryRecord.key: String get() = "${sourceKey.length}:$sourceKey$comicId"

data class HistoryUiState(
    val loading: Boolean = true,
    val records: List<HistoryRecord> = emptyList(),
    val displayMode: ComicDisplayMode = ComicDisplayMode.DETAILED,
    val tileScale: Float = 1f,
    val confirmClear: Boolean = false,
    val selected: Set<String> = emptySet(),
    val refreshing: String? = null,
    val message: String? = null,
)

@HiltViewModel
class HistoryViewModel internal constructor(
    private val history: HistoryRepository,
    private val settings: AppSettingsStore,
    private val load: suspend (HistoryRecord) -> ComicDetails?,
) : ViewModel() {
    @Inject constructor(
        history: HistoryRepository,
        settings: AppSettingsStore,
        manager: ComicSourceManager,
    ) : this(history, settings, { record ->
        manager.initialize()
        manager.find(record.sourceKey)?.loadDetails(record.comicId)
    })

    val removals = RemovalController()
    private val _state = MutableStateFlow(HistoryUiState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(history.observeAll(), settings.settings, removals.hidden) { records, app, hidden ->
                HistoryUiState(
                    loading = false,
                    records = if (hidden.isEmpty()) records else records.filterNot { it.key in hidden },
                    displayMode = app.comicDisplayMode,
                    tileScale = app.comicTileScale,
                )
            }.flowOn(Dispatchers.Default).collect { next ->
                _state.update { old ->
                    old.copy(
                        loading = false,
                        records = next.records,
                        displayMode = next.displayMode,
                        tileScale = next.tileScale,
                        selected = if (old.selected.isEmpty()) emptySet() else
                            next.records.mapNotNullTo(mutableSetOf()) { it.key.takeIf(old.selected::contains) },
                    )
                }
            }
        }
    }

    internal fun setDisplayMode(mode: ComicDisplayMode) = viewModelScope.launch {
        try {
            settings.update { it.copy(comicDisplayMode = mode) }
        } catch (_: java.io.IOException) {
            _state.update { it.copy(message = "显示模式保存失败") }
        }
    }

    fun toggle(record: HistoryRecord) = _state.update {
        val key = record.key
        it.copy(selected = if (key in it.selected) it.selected - key else it.selected + key)
    }

    fun selectAll() = _state.update { it.copy(selected = it.records.mapTo(mutableSetOf()) { row -> row.key }) }
    fun deselect() = _state.update { it.copy(selected = emptySet()) }
    fun requestClear() = _state.update { it.copy(confirmClear = true) }
    fun dismissClear() = _state.update { it.copy(confirmClear = false) }
    fun dismissMessage() = _state.update { it.copy(message = null) }

    fun clear(timeout: Long, onlyUnfavorited: Boolean) {
        dismissClear()
        val snapshot = state.value.records
        if (!onlyUnfavorited) return delete(snapshot, timeout)
        viewModelScope.launch {
            try {
                val keys = withContext(Dispatchers.Default) { history.unfavorited().mapTo(hashSetOf()) { it.key } }
                val rows = snapshot.filter { it.key in keys }
                if (rows.isEmpty()) _state.update { it.copy(message = "没有未收藏的记录") }
                else delete(rows, timeout, onlyUnfavorited = true)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                _state.update { it.copy(message = "无法读取收藏状态") }
            }
        }
    }

    fun delete(records: List<HistoryRecord>, timeout: Long, onlyUnfavorited: Boolean = false, anchor: UndoAnchor? = null) {
        val rows = records.filterNot { it.key in removals.hidden.value }
        val repository = history
        removals.stage(rows.mapTo(mutableSetOf()) { it.key }, timeout, anchor = anchor) {
            repository.deleteSnapshot(rows, onlyUnfavorited)
        }
        deselect()
    }

    fun refresh(record: HistoryRecord? = null) {
        if (state.value.refreshing != null) return
        val rows = record?.let { listOf(it) } ?: state.value.records
        _state.update { it.copy(refreshing = "0/${rows.size}", message = null) }
        viewModelScope.launch {
            var failed = 0
            var skipped = 0
            rows.forEachIndexed { index, row ->
                if (row.isLocal || row.key in removals.hidden.value) skipped++
                else if (!refreshOne(row)) failed++
                _state.update { it.copy(refreshing = "${index + 1}/${rows.size}") }
            }
            _state.update {
                it.copy(refreshing = null, message = "已刷新 ${rows.size - failed - skipped} 本，失败 $failed 本，跳过 $skipped 本")
            }
        }
    }

    private suspend fun refreshOne(row: HistoryRecord): Boolean = withContext(Dispatchers.IO) {
        repeat(3) { attempt ->
            try {
                val info = load(row) ?: return@withContext false
                return@withContext history.refreshInfo(
                    row.comicId, row.sourceKey, info.title, info.subtitle.orEmpty(), info.cover,
                )
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (attempt < 2) delay(2_000)
            }
        }
        false
    }
}
