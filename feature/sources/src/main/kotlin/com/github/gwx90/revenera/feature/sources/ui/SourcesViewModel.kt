package com.github.gwx90.revenera.feature.sources.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.datastore.OFFICIAL_CATALOG_URL
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.SourceCatalogEntry
import com.github.gwx90.revenera.feature.sources.data.BuiltInCatalog
import com.github.gwx90.revenera.feature.sources.data.SourceCatalogRepository
import com.github.gwx90.revenera.feature.sources.data.SourceChange
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.InputStream
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_SCRIPT_BYTES = 4 * 1024 * 1024

internal fun readSourceScript(input: InputStream?): String {
    val bytes = checkNotNull(input) { "无法打开源脚本" }.use { it.readNBytes(MAX_SCRIPT_BYTES + 1) }
    require(bytes.size <= MAX_SCRIPT_BYTES) { "请选择不超过 4 MiB 的源脚本" }
    return bytes.decodeToString(throwOnInvalidSequence = true).also {
        require(it.isNotBlank()) { "源脚本为空" }
    }
}

internal fun SourceChange<ComicSource>.installMessage() =
    "已安装 " + value.translate(value.name) + warning?.let { "，$it" }.orEmpty()

internal fun SourceChange<Boolean>.removalMessage() =
    if (value) "已删除" + warning?.let { "，$it" }.orEmpty() else "源不存在"

data class InstalledSource(
    val key: String,
    val name: String,
    val version: String,
    val updateVersion: String?,
)

data class SourceStoreUiState(
    val loading: Boolean = true,
    val sources: List<InstalledSource> = emptyList(),
    val catalogAddress: String = OFFICIAL_CATALOG_URL,
    val customAddress: String = "",
    val catalogCounts: Map<BuiltInCatalog, Int> = emptyMap(),
    val busy: Boolean = false,
    val progress: Pair<Int, Int>? = null,
    val pendingUpdates: List<SourceCatalogEntry> = emptyList(),
    val message: String? = null,
)

@HiltViewModel
class SourcesViewModel @Inject constructor(
    private val repository: SourceCatalogRepository,
) : ViewModel() {
    private val actions = Mutex()
    private val _state = MutableStateFlow(SourceStoreUiState())
    val state: StateFlow<SourceStoreUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repository.selection.collect { selection ->
                _state.update {
                    it.copy(catalogAddress = selection.address, customAddress = selection.customAddress)
                }
            }
        }
    }

    fun reload() = act(reloading = true) {
        val counts = withContext(Dispatchers.IO) {
            repository.initialize()
            BuiltInCatalog.entries.associateWith { repository.builtIn(it).size }
        }
        refreshList()
        _state.update { it.copy(catalogCounts = counts) }
    }

    fun selectCatalog(address: String) = act {
        repository.selectCatalog(address)
        notify("已切换到该目录")
    }

    fun checkUpdates() = act {
        val entries = repository.refresh(_state.value.catalogAddress)
        val updates = repository.availableUpdates(entries).values.toList()
        if (updates.isEmpty()) {
            notify("没有可用更新")
        } else {
            _state.update { it.copy(pendingUpdates = updates) }
        }
    }

    fun dismissUpdates() = _state.update { it.copy(pendingUpdates = emptyList()) }

    fun updateAll() {
        val targets = _state.value.pendingUpdates
        if (targets.isEmpty()) return
        _state.update { it.copy(pendingUpdates = emptyList(), progress = 0 to targets.size) }
        act {
            val failures = mutableListOf<String>()
            targets.forEachIndexed { index, entry ->
                val source = repository.find(entry.key)
                if (source != null) {
                    try {
                        repository.update(source, entry)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        failures += source.translate(source.name) + "：" + (error.message ?: "更新失败")
                    }
                }
                _state.update { it.copy(progress = index + 1 to targets.size) }
            }
            _state.update { it.copy(progress = null) }
            refreshList()
            if (failures.isEmpty()) notify("更新完成") else notify(failures.joinToString("\n"))
        }
    }

    fun updateSource(key: String) = act {
        val source = repository.find(key) ?: error("源不存在")
        val entry = repository.builtInUpdates().getValue(key)
        repository.update(source, entry)
        refreshList()
        notify("已更新 " + source.translate(source.name))
    }

    fun addByUrl(url: String) = act {
        val source = repository.installFromAddress(url)
        refreshList()
        notify(source.installMessage())
    }

    internal fun importScript(resolver: ContentResolver, uri: Uri) = act {
        val (fileName, text) = withContext(Dispatchers.IO) {
            val script = readSourceScript(resolver.openInputStream(uri))
            val name = try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            (name ?: "source.js") to script
        }
        val source = repository.installScript(fileName, text)
        refreshList()
        notify(source.installMessage())
    }

    fun deleteSource(key: String) = act {
        notify(repository.remove(key).removalMessage())
        refreshList()
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private suspend fun refreshList() {
        val updates = withContext(Dispatchers.Default) { repository.builtInUpdates() }
        val entries = repository.sources().map {
            InstalledSource(it.key, it.translate(it.name), it.version, updates[it.key]?.version)
        }.sortedBy { it.name.lowercase() }
        _state.update { it.copy(sources = entries) }
    }

    private fun notify(text: String) = _state.update { it.copy(message = text) }

    private fun act(reloading: Boolean = false, block: suspend () -> Unit) {
        viewModelScope.launch {
            if (reloading && _state.value.busy) return@launch
            // Coalesce pulls, but keep explicit actions such as catalog selection in order.
            actions.withLock {
                _state.update { it.copy(busy = true, loading = reloading) }
                try {
                    block()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    notify(error.message?.let { "操作失败：$it" } ?: "操作失败")
                } finally {
                    _state.update { it.copy(busy = false, loading = false) }
                }
            }
        }
    }
}
