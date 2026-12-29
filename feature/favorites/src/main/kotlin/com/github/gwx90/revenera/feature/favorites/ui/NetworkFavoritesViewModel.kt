package com.github.gwx90.revenera.feature.favorites.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.feature.library.ui.RemovalController
import com.github.gwx90.revenera.feature.library.ui.UndoAnchor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
internal class NetworkFavoritesViewModel @Inject constructor(
    private val manager: ComicSourceManager,
) : ViewModel() {
    var sources by mutableStateOf<List<RemoteFavorites>>(emptyList())
        private set
    var selected by mutableStateOf<RemoteFavorites?>(null)
        private set
    var folders by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var folder by mutableStateOf<String?>(null)
        private set
    var comics by mutableStateOf<List<Comic>>(emptyList())
        private set
    var more by mutableStateOf(false)
        private set

    private enum class Request { IDLE, REFRESH, OTHER }
    private var requestState by mutableStateOf(Request.IDLE)
    val busy get() = requestState != Request.IDLE
    val isRefreshing get() = requestState == Request.REFRESH
    var failure by mutableStateOf<String?>(null)
        private set
    private var page = 0
    private var token: String? = null
    private val seen = mutableSetOf<String>()

    init {
        reload()
    }

    private fun request(manual: Boolean = false, block: suspend () -> Unit) {
        if (busy) return
        viewModelScope.launch {
            requestState = if (manual) Request.REFRESH else Request.OTHER
            failure = null
            try {
                block()
            } catch (error: Exception) {
                failure = error.favoriteMessage()
            } finally {
                requestState = Request.IDLE
            }
        }
    }

    fun refresh() = reload(manual = true)

    private fun reload(manual: Boolean = false) = request(manual) {
        val available = withContext(Dispatchers.IO) {
            manager.initialize().map(::RemoteFavorites).filter { it.supported }
        }
        val current = available.find { it.source.key == selected?.source?.key }
        // Keep other sources accessible even if the initial source is offline.
        if (selected == null) sources = available
        open(current ?: available.firstOrNull(), if (current != null) folder else null)
        sources = available
    }

    fun select(api: RemoteFavorites) = request { open(api, null) }

    private suspend fun open(api: RemoteFavorites?, preferred: String?) {
        val options = if (api?.multi == true) api.folders() else emptyMap()
        val target = preferred?.takeIf { it in options } ?: options.keys.firstOrNull()
        val canLoad = api != null && (!api.multi || target != null)
        // Refresh swaps in a complete page. On initial load expose the folder picker even if page one fails.
        val keepCurrent = canLoad && isRefreshing && selected != null
        if (keepCurrent) fetch(api, target, replace = true) else reset(target)
        selected = api
        folders = options
        if (canLoad && !keepCurrent) fetch(api, target, replace = false)
    }

    private fun reset(id: String?) {
        folder = id
        comics = emptyList()
        page = 0
        token = null
        seen.clear()
        more = false
    }

    fun selectFolder(id: String) = request {
        require(id in folders)
        fetch(requireNotNull(selected), id, replace = true)
    }

    fun next() = request { if (more) fetch(requireNotNull(selected), folder, replace = false) }

    private suspend fun fetch(api: RemoteFavorites, id: String?, replace: Boolean) {
        check(manager.find(api.source.key) === api.source)
        val number = if (replace) 1 else page + 1
        val result = api.page(id, number, if (replace) null else token)
        currentCoroutineContext().ensureActive()
        check(manager.find(api.source.key) === api.source)
        // A failed or cancelled first page must leave the previous cursor and rows usable.
        if (replace) reset(id)
        val hasMore = result.hasMore(api.cursor, number)
        if (api.cursor && hasMore) check(seen.add(requireNotNull(result.next)))
        page = number
        token = result.next
        more = hasMore
        comics = (comics + result.comics).distinctBy { it.id }
    }

    fun create(name: String) = request {
        val api = current()
        api.create(name)
        open(api, folder)
    }

    fun delete() = request {
        val api = current()
        api.delete(requireNotNull(folder))
        open(api, null)
    }

    val removal = RemovalController(RemovalController.Target.NETWORK)

    fun itemKey(comic: Comic): String {
        val id = folder.orEmpty()
        return "${comic.sourceKey.length}:${comic.sourceKey}${id.length}:$id${comic.id}"
    }

    fun remove(comic: Comic, timeout: Long, anchor: UndoAnchor? = null) {
        val api = selected ?: return
        val from = folder
        removal.stage(setOf(itemKey(comic)), timeout, anchor = anchor) {
            check(manager.find(api.source.key) === api.source)
            api.remove(from, comic)
            if (selected?.source === api.source && folder == from) {
                comics = comics.filterNot { it.id == comic.id }
                // Deletion can shift numbered pages or invalidate a cursor.
                if (more) reload()
            }
        }
    }

    private fun current(): RemoteFavorites = requireNotNull(selected).also {
        check(manager.find(it.source.key) === it.source)
    }
}
