package com.github.gwx90.revenera.feature.explore.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ContentRules
import com.github.gwx90.revenera.feature.details.data.BrowseProgress
import com.github.gwx90.revenera.feature.details.data.PageResult
import com.github.gwx90.revenera.feature.details.data.ExploreBlock
import com.github.gwx90.revenera.feature.details.data.ExploreKind
import com.github.gwx90.revenera.feature.details.data.exploreBlocks
import com.github.gwx90.revenera.feature.details.data.exploreMixed
import com.github.gwx90.revenera.feature.details.data.exploreNext
import com.github.gwx90.revenera.feature.details.data.explorePage
import com.github.gwx90.revenera.feature.details.data.exploreUsesLoadNext
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ExploreTabState(
    val tab: ExploreTab,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val blocks: List<ExploreBlock> = emptyList(),
    val page: Int = 0,
    val progress: BrowseProgress = BrowseProgress(),
    val loadingMore: Boolean = false,
    val hasMore: Boolean = progress.more,
    val browseRevision: String? = null,
) {
    val next get() = progress.next
    val comics: List<Comic> get() = blocks.flatMap { it.comics }
}

data class ExploreUiState(
    val loading: Boolean = true,
    val tabs: List<ExploreTabState> = emptyList(),
    val selected: Int = 0,
    val message: String? = null,
)

/** Explore page: configured source tabs, their content and paging. */
@HiltViewModel
class ExploreViewModel @Inject constructor(
    private val manager: ComicSourceManager,
    private val settings: AppSettingsStore,
) : ViewModel() {
    internal fun source(key: String) = manager.find(key)

    private val _state = MutableStateFlow(ExploreUiState())
    val state: StateFlow<ExploreUiState> = _state.asStateFlow()

    /** Tab identity plus request numbers; a reorder or a newer request invalidates old work. */
    private var blocked = emptyList<String>()
    private var language = "system"
    private var epoch = 0
    private val requests = mutableMapOf<String, Int>()

    init {
        viewModelScope.launch {
            manager.initialize()
            val configured = settings.settings.map { Triple(it.explorePages, it.blockedWords, it.language) }.distinctUntilChanged()
            configured.combine(manager.installedScripts) { (ids, words, locale), _ ->
                Triple(resolveExploreTabs(ids, manager.all()), words, locale)
            }.collect { (tabs, words, locale) ->
                val previous = _state.value
                val changed = blocked != words || language != locale
                if (!changed && !previous.loading && previous.tabs.map { it.tab } == tabs) return@collect
                blocked = words
                language = locale
                val previousId = previous.tabs.getOrNull(previous.selected)?.tab?.id
                val selected = tabs.indexOfFirst { it.id == previousId }.coerceAtLeast(0)
                val retained = previous.tabs.filter { !changed && it.loaded && !it.refreshing && !it.loadingMore }
                    .associateBy { it.tab.id }
                val next = tabs.map { tab ->
                    retained[tab.id]?.takeIf { it.tab == tab } ?: ExploreTabState(tab)
                }
                epoch++
                requests.clear()
                _state.update { it.copy(loading = false, tabs = next, selected = selected) }
                if (next.getOrNull(selected)?.loaded == false) load(selected)
            }
        }
    }

    fun select(index: Int, tabIds: List<String>) {
        val state = _state.value
        if (index !in state.tabs.indices || state.tabs.map { it.tab.id } != tabIds) return
        _state.update { it.copy(selected = index) }
        if (!state.tabs[index].loaded && !state.tabs[index].loading) load(index)
    }

    /** Pull to refresh; a failure keeps the shown blocks and reports through the snackbar. */
    fun refresh(index: Int) = load(index, refreshing = true)

    fun retry(index: Int) = load(index)

    fun loadMore(index: Int) {
        val tab = _state.value.tabs.getOrNull(index) ?: return
        val entry = tab.tab.entry
        if (tab.loading || tab.refreshing || tab.loadingMore || !tab.hasMore) return
        if (entry.kind != ExploreKind.MULTI_PAGE_LIST && entry.kind != ExploreKind.MIXED) return
        val source = manager.find(tab.tab.sourceKey)?.takeIf { it.scriptDigest == tab.tab.scriptDigest } ?: return
        if (source.browseRevision != tab.browseRevision) {
            _state.update { it.copy(tabs = it.tabs.replace(index) { ExploreTabState(tab.tab) }) }
            return load(index)
        }
        val cursorPaged = entry.kind == ExploreKind.MULTI_PAGE_LIST && source.exploreUsesLoadNext(entry.index)
        val tabId = tab.tab.id
        val request = nextRequest(tabId)
        val requestEpoch = epoch
        _state.update { it.copy(tabs = it.tabs.replace(index) { tab -> tab.copy(loadingMore = true, error = null) }) }
        viewModelScope.launch {
            try {
                val result = when {
                    entry.kind == ExploreKind.MIXED -> source.exploreMixed(entry.index, tab.page + 1)
                    cursorPaged -> source.exploreNext(entry.index, tab.next, tab.page + 1)
                    else -> source.explorePage(entry.index, tab.page + 1)
                }
                check(tab.browseRevision == source.browseRevision) { "漫画源或账号已变更，请刷新" }
                val pageBlocks = visibleBlocks(result, entry.kind, source.labels(language))
                val nextPage = tab.page + 1
                val progress = tab.progress.accept(nextPage, cursorPaged, result)
                val target = targetIndex(tabId, request, requestEpoch) ?: return@launch
                _state.update {
                    it.copy(
                        tabs = it.tabs.replace(target) { current ->
                            current.copy(
                                loadingMore = false,
                                blocks = current.blocks + pageBlocks,
                                page = nextPage,
                                progress = progress,
                                hasMore = progress.more,
                            )
                        },
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val target = targetIndex(tabId, request, requestEpoch) ?: return@launch
                _state.update { it.copy(tabs = it.tabs.replace(target) { tab -> tab.copy(loadingMore = false) }) }
                notify(error.message ?: "加载失败")
            }
        }
    }

    private fun visibleBlocks(page: PageResult, kind: ExploreKind, label: (String) -> String): List<ExploreBlock> {
        // A list always has a section, including an empty page with a footer.
        val blocks = if (page.blocks.isEmpty() && (kind == ExploreKind.MULTI_PAGE_LIST || page.comics.isNotEmpty())) {
            listOf(ExploreBlock("", page.comics))
        } else page.blocks
        return blocks.map { it.copy(comics = ContentRules.visibleBooks(it.comics, blocked, label)) }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    /** The settings collector is the only writer of tab order, including changes from Settings. */
    fun saveTabs(tabs: List<ExploreTab>) {
        val ids = tabs.map { it.id }.ifEmpty { clearedExploreTabs }
        // Even a same-order save retires in-flight pages, without reloading page one.
        val pending = _state.value.tabs.filter { it.loadingMore }
        if (pending.isNotEmpty()) {
            pending.forEach { nextRequest(it.tab.id) }
            _state.update { state ->
                state.copy(tabs = state.tabs.map { if (it.loadingMore) it.copy(loadingMore = false) else it })
            }
        }
        viewModelScope.launch {
            settings.update { it.copy(explorePages = ids) }
        }
    }

    /** A request is current only while its tab id still exists and nothing newer ran. */
    private fun targetIndex(tabId: String, request: Int, requestEpoch: Int): Int? {
        if (requestEpoch != epoch || requests[tabId] != request) return null
        val index = _state.value.tabs.indexOfFirst { it.tab.id == tabId }
        val tab = _state.value.tabs.getOrNull(index)?.tab ?: return null
        return index.takeIf { manager.find(tab.sourceKey)?.scriptDigest == tab.scriptDigest }
    }

    private fun nextRequest(tabId: String): Int {
        val next = (requests[tabId] ?: 0) + 1
        requests[tabId] = next
        return next
    }

    /** Every tab the installed sources could offer, for the tab manager. */
    fun availableTabs(): List<ExploreTab> = allExploreTabs(manager.all())

    private fun load(index: Int, refreshing: Boolean = false) {
        val current = _state.value.tabs.getOrNull(index) ?: return
        if (current.loading || current.refreshing || current.loadingMore) return
        val source = manager.find(current.tab.sourceKey)?.takeIf { it.scriptDigest == current.tab.scriptDigest } ?: return
        val hasContent = current.blocks.isNotEmpty()
        val tabId = current.tab.id
        val request = nextRequest(tabId)
        val requestEpoch = epoch
        _state.update {
            it.copy(
                tabs = it.tabs.replace(index) { tab ->
                    tab.copy(
                        loading = !hasContent,
                        refreshing = refreshing && hasContent,
                        error = null,
                    )
                },
            )
        }
        viewModelScope.launch {
            try {
                val revision = source.browseRevision
                val entry = current.tab.entry
                val cursorPaged = entry.kind == ExploreKind.MULTI_PAGE_LIST && source.exploreUsesLoadNext(entry.index)
                val result = when (entry.kind) {
                    ExploreKind.MULTI_PART_PAGE, ExploreKind.SINGLE_PAGE_MULTI_PART ->
                        PageResult(blocks = source.exploreBlocks(entry.index), maxPage = 1)
                    ExploreKind.MULTI_PAGE_LIST ->
                        if (cursorPaged) source.exploreNext(entry.index, null) else source.explorePage(entry.index, 1)
                    ExploreKind.MIXED -> source.exploreMixed(entry.index, 1)
                }
                check(source.browseRevision == revision) { "漫画源或账号已变更，请刷新" }
                val blocks = visibleBlocks(result, entry.kind, source.labels(language))
                val terminal = entry.kind == ExploreKind.MULTI_PART_PAGE || entry.kind == ExploreKind.SINGLE_PAGE_MULTI_PART
                val progress = BrowseProgress().accept(1, cursorPaged, result)
                val target = targetIndex(tabId, request, requestEpoch) ?: return@launch
                _state.update {
                    it.copy(
                        tabs = it.tabs.replace(target) { tab ->
                            tab.copy(
                                loading = false,
                                refreshing = false,
                                loaded = true,
                                error = null,
                                blocks = blocks,
                                browseRevision = revision,
                                page = if (terminal) 0 else 1,
                                progress = progress,
                                hasMore = progress.more,
                            )
                        },
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = error.message ?: "加载失败"
                val target = targetIndex(tabId, request, requestEpoch) ?: return@launch
                _state.update {
                    it.copy(
                        tabs = it.tabs.replace(target) { tab ->
                            tab.copy(
                                loading = false,
                                refreshing = false,
                                loaded = tab.loaded || tab.blocks.isNotEmpty(),
                                error = message,
                            )
                        },
                    )
                }
                if (refreshing && current.blocks.isNotEmpty()) notify(message)
            }
        }
    }

    private fun notify(text: String) = _state.update { it.copy(message = text) }

    private fun List<ExploreTabState>.replace(index: Int, transform: (ExploreTabState) -> ExploreTabState): List<ExploreTabState> =
        mapIndexed { position, tab -> if (position == index) transform(tab) else tab }
}
