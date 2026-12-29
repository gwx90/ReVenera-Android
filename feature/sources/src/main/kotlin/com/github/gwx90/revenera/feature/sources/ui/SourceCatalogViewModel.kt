package com.github.gwx90.revenera.feature.sources.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.jsengine.SourceCatalogEntry
import com.github.gwx90.revenera.feature.sources.data.BuiltInCatalog
import com.github.gwx90.revenera.feature.sources.data.SourceCatalogRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SourceCatalogUiState(
    val address: String = "",
    val title: String = "",
    val entries: List<SourceCatalogEntry> = emptyList(),
    val installed: Map<String, String> = emptyMap(),
    val updates: Map<String, String> = emptyMap(),
    val loading: Boolean = true,
    val error: String? = null,
    val busyKey: String? = null,
    val message: String? = null,
)

@HiltViewModel
class SourceCatalogViewModel @Inject constructor(
    private val repository: SourceCatalogRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(SourceCatalogUiState())
    val state: StateFlow<SourceCatalogUiState> = _state.asStateFlow()

    fun open(address: String) {
        val trimmed = address.trim()
        if (trimmed.isEmpty() || (trimmed == _state.value.address && !_state.value.loading)) return
        val bundled = BuiltInCatalog.forAddress(trimmed)
        _state.update {
            it.copy(
                address = trimmed,
                title = bundled?.label ?: "自定义目录",
                loading = true,
                error = null,
            )
        }
        viewModelScope.launch {
            if (bundled != null) {
                val entries = repository.builtIn(bundled)
                if (_state.value.entries.isEmpty()) publish(entries)
            }
            refresh()
        }
    }

    fun refresh() {
        val address = _state.value.address
        if (address.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                publish(repository.refresh(address))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(error = "目录获取失败：" + (error.message ?: "网络错误")) }
            } finally {
                _state.update { it.copy(loading = false) }
            }
        }
    }

    fun install(entry: SourceCatalogEntry) {
        if (_state.value.busyKey != null) return
        _state.update { it.copy(busyKey = entry.key) }
        viewModelScope.launch {
            try {
                val source = repository.install(entry)
                publish(_state.value.entries)
                notify("已安装 " + source.translate(source.name))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify("安装失败：" + (error.message ?: entry.name))
            } finally {
                _state.update { it.copy(busyKey = null) }
            }
        }
    }

    fun update(entry: SourceCatalogEntry) {
        if (_state.value.busyKey != null) return
        val source = repository.find(entry.key) ?: return notify("源不存在")
        _state.update { it.copy(busyKey = entry.key) }
        viewModelScope.launch {
            try {
                repository.update(source, entry)
                publish(_state.value.entries)
                notify("已更新 " + source.translate(source.name))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify("更新失败：" + (error.message ?: source.translate(source.name)))
            } finally {
                _state.update { it.copy(busyKey = null) }
            }
        }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private fun publish(entries: List<SourceCatalogEntry>) {
        val installed = repository.sources()
        _state.update {
            it.copy(
                entries = entries,
                installed = installed.associate { source -> source.key to source.version },
                updates = repository.availableUpdates(entries).mapValues { (_, entry) -> entry.version },
            )
        }
    }

    private fun notify(text: String) = _state.update { it.copy(message = text) }
}
