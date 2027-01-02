package com.github.gwx90.revenera.feature.search.ui

import androidx.lifecycle.ViewModel
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.TagSuggestion
import com.github.gwx90.revenera.core.common.text.TagVariant
import com.github.gwx90.revenera.core.network.CloudflareChallengeHandler
import com.github.gwx90.revenera.core.network.CloudflareException
import com.github.gwx90.revenera.feature.details.data.BrowseProgress
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.details.data.tagVariantFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ContentRules
import com.github.gwx90.revenera.core.model.LanguageFilter
import com.github.gwx90.revenera.feature.details.data.ComicMapping
import com.github.gwx90.revenera.feature.details.data.OptionGroup
import com.github.gwx90.revenera.feature.details.data.mergeSelection
import com.github.gwx90.revenera.feature.details.data.applyLanguageFilterKeyword
import com.github.gwx90.revenera.feature.details.data.searchDeclared
import com.github.gwx90.revenera.feature.details.data.searchNextPage
import com.github.gwx90.revenera.feature.details.data.searchOptionGroups
import com.github.gwx90.revenera.feature.details.data.searchPage
import com.github.gwx90.revenera.feature.details.data.searchSuggestions
import com.github.gwx90.revenera.feature.details.data.searchUsesLoadNext
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchSource(val key: String, val name: String)

const val AGGREGATED = "_aggregated_"

data class SearchSection(
    val source: SearchSource,
    val comics: List<Comic> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val challenge: String? = null,
)

private val jsChallenge = Regex("""CloudflareException:\s*(https?://[^\s]+)""")

internal fun SearchSource.failedSection(failure: Exception): SearchSection {
    val challenge = (failure as? CloudflareException)?.url
        ?: failure.message?.let { jsChallenge.find(it)?.groupValues?.get(1) }
    return SearchSection(
        source = this,
        loading = false,
        error = if (challenge != null) "需要 Cloudflare 验证" else failure.message ?: "搜索失败",
        challenge = challenge,
    )
}

data class SearchUiState(
    val sections: List<SearchSection> = emptyList(),
    val direct: List<DirectComic> = emptyList(),
    val suggestions: List<TagSuggestion> = emptyList(),
    val sources: List<SearchSource> = emptyList(),
    val sourceKey: String = "",
    val query: String = "",
    val optionSource: ComicSource? = null,
    val language: String = "system",
    val groups: List<OptionGroup> = emptyList(),
    val selection: List<String> = emptyList(),
    val results: List<Comic> = emptyList(),
    val history: List<String> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val page: Int = 0,
    val progress: BrowseProgress = BrowseProgress(),
    val error: String? = null,
    val submitted: Boolean = false,
) {
    val hasMore get() = progress.more
    val next get() = progress.next
    val maxPage get() = progress.maxPage
}

/** Draft input and submitted results have independent lifetimes. */
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val manager: ComicSourceManager,
    private val settings: AppSettingsStore,
    private val tags: EhTagAssetLoader,
    private val cloudflare: CloudflareChallengeHandler,
    implicit: ImplicitDataStore,
) : ViewModel() {
    private data class SearchSnapshot(
        val sourceKey: String,
        val keyword: String,
        val selection: List<String>,
        val revisions: Map<String, String>,
    )

    /** Never pass a query or a cursor to a different account or replacement script. */
    private fun SearchSnapshot.current(key: String): ComicSource {
        val source = manager.find(key) ?: error("源不存在")
        check(revisions[key] == source.browseRevision) { "漫画源或账号已变更，请重新搜索" }
        return source
    }

    private var variant = TagVariant.SIMPLIFIED
    private var suggestionJob: Job? = null
    private var startJob: Job? = null
    private val permits = Semaphore(4)
    private val retries = mutableMapOf<String, Job>()
    private var aggregateSources = emptyList<SearchSource>()
    private var snapshot: SearchSnapshot? = null

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()
    private val disabledSources = implicit.disabledComicSources.catch { failure ->
        if (failure !is IOException) throw failure
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(error = "无法读取漫画源设置") }
        // A failed read must not turn an aggregate request into a request to every source.
        emit(manager.all().mapTo(mutableSetOf()) { it.key })
    }

    private var blocked = emptyList<String>()
    private var languageFilter: LanguageFilter = LanguageFilter.NONE
    private var requestJob: Job? = null
    private var requestNumber = 0
    private var startArgs: Triple<String?, String, List<String>>? = null

    init {
        viewModelScope.launch {
            settings.searchHistory.collect { history -> _state.update { it.copy(history = history) } }
        }
        viewModelScope.launch {
            disabledSources.collect { disabled ->
                ensureActive()
                _state.update { state ->
                    state.copy(sections = state.sections.filterNot { it.source.key in disabled })
                }
            }
        }
    }

    fun start(
        initialSourceKey: String?,
        initialQuery: String,
        initialOptions: List<String> = emptyList(),
    ) {
        val args = Triple(initialSourceKey, initialQuery, initialOptions)
        if (startArgs == args) return
        startArgs = args
        startJob?.cancel()
        cancelRequests()
        startJob = viewModelScope.launch {
            manager.initialize()
            val preferences = settings.current()
            val sources = manager.all()
                .filter { it.searchDeclared() }
                .map { SearchSource(it.key, it.translate(it.name, preferences.language)) }
            blocked = preferences.blockedWords
            languageFilter = preferences.autoAddLanguageFilter
            ensureActive()
            variant = tagVariantFor(preferences.language)
            val byKey = sources.associateBy { it.key }
            aggregateSources = ContentRules.searchSources(byKey.keys.toList(), preferences.searchSources)
                .mapNotNull(byKey::get)
            fun available(key: String) = key == AGGREGATED || sources.any { it.key == key }
            if (!initialSourceKey.isNullOrBlank() && !available(initialSourceKey)) {
                _state.update {
                    SearchUiState(sources = sources, language = preferences.language, query = initialQuery,
                        history = it.history, error = "指定的漫画源不可用，请选择搜索源")
                }
                return@launch
            }
            val preferred = initialSourceKey?.takeIf(::available)
                ?: preferences.defaultSearchTarget?.takeIf(::available)
                ?: sources.firstOrNull()?.key.orEmpty()
            _state.update {
                it.copy(sources = sources, query = initialQuery, language = preferences.language)
            }
            selectSource(preferred, initialOptions)
            if (initialQuery.isNotBlank()) submit()
        }
    }

    fun selectSource(sourceKey: String, initialOptions: List<String> = emptyList()) {
        val source = if (sourceKey == AGGREGATED) null else manager.find(sourceKey) ?: return
        val groups = source?.searchOptionGroups().orEmpty()
        val selection = mergeSelection(ComicMapping.defaultSelection(groups), initialOptions)
        cancelRequests()
        _state.update {
            it.copy(
                sections = emptyList(), direct = emptyList(), suggestions = emptyList(),
                progress = BrowseProgress(),
                sourceKey = sourceKey,
                optionSource = source,
                groups = groups,
                selection = selection,
                results = emptyList(),
                page = 0,
                error = null,
                submitted = false,
                loading = false,
                loadingMore = false,
            )
        }
        if (state.value.query.isNotBlank()) setQuery(state.value.query)
    }

    private fun cancelRequests() {
        requestNumber++
        requestJob?.cancel()
        suggestionJob?.cancel()
        retries.values.forEach { it.cancel() }
        retries.clear()
        snapshot = null
    }

    fun setQuery(query: String) = suggest(query, submittedLink = false)

    private fun suggest(query: String, submittedLink: Boolean) {
        suggestionJob?.cancel()
        _state.update { it.copy(query = query, direct = emptyList(), suggestions = emptyList()) }
        if (query.isBlank()) return
        val key = state.value.sourceKey
        suggestionJob = viewModelScope.launch {
            if (!submittedLink) withContext(Dispatchers.Default) { delay(150) }
            disabledSources.collectLatest { disabled ->
                // A specifically chosen source keeps its own link and tag capabilities.
                val sources = manager.all().filter { it.key == key || it.key !in disabled }
                _state.update { it.copy(direct = emptyList(), suggestions = emptyList()) }
                val direct = withContext(Dispatchers.Default) { sources.directComics(query.trim()) }
                currentCoroutineContext().ensureActive()
                if (direct.isNotEmpty()) {
                    _state.update { it.copy(direct = direct) }
                    return@collectLatest
                }
                if (ContentRules.isSourceLink(query)) {
                    if (submittedLink) _state.update { it.copy(error = "没有可打开此链接的漫画源") }
                    return@collectLatest
                }
                val token = query.substringAfterLast(' ')
                if (token.isBlank()) return@collectLatest
                // Only the selected source receives a draft. Aggregate and private
                // search can still use the on-device bilingual dictionary.
                val source = sources.firstOrNull { it.key == key && it.capabilities["suggest"] == true }
                if (source != null && key != AGGREGATED && !settings.current().privateReading) {
                    val revision = source.browseRevision
                    val hints = try {
                        source.searchSuggestions(query)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                    currentCoroutineContext().ensureActive()
                    if (manager.find(key)?.browseRevision != revision) return@collectLatest
                    if (hints.isNotEmpty()) {
                        _state.update { it.copy(suggestions = hints.map { text -> TagSuggestion(null, text, text) }) }
                        return@collectLatest
                    }
                }
                val allowTags = sources.any { source ->
                    source.searchFeature("enableTagsSuggestions") == true &&
                        (source.key == key || key == AGGREGATED && aggregateSources.any { it.key == source.key })
                }
                if (!allowTags) return@collectLatest
                val index = tags.peek(variant) ?: tags.prewarm(this, variant).await().getOrNull() ?: return@collectLatest
                val rows = withContext(Dispatchers.Default) { index.tagMatches(token) }
                currentCoroutineContext().ensureActive()
                _state.update { it.copy(suggestions = rows) }
            }
        }
    }

    fun useTag(tag: TagSuggestion) {
        val draft = state.value
        val source = manager.find(draft.sourceKey)
        suggestionJob?.cancel()
        suggestionJob = viewModelScope.launch {
            val value = if (tag.namespace != null && source?.searchFeature("onTagSuggestionSelected") != null) {
                try {
                    source.call("search.onTagSuggestionSelected", listOf(tag.namespace, tag.key)) { it as? String }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            } else null
            val query = ContentRules.tagQuery(draft.query, tag.namespace, tag.key, value)
            ensureActive()
            _state.update { it.copy(query = "$query ", suggestions = emptyList()) }
        }
    }

    fun selectOption(index: Int, value: String) {
        _state.update { state ->
            state.copy(selection = state.selection.mapIndexed { position, current ->
                if (position == index) value else current
            })
        }
    }

    fun submit() {
        val state = _state.value
        val query = state.query.trim()
        if (query.isEmpty()) return
        if (ContentRules.isSourceLink(query)) {
            // A share intent can submit before the debounced suggestion returns.
            // A malformed or unsupported URL must never become a keyword.
            cancelRequests()
            _state.update { it.copy(loading = false, loadingMore = false, submitted = false,
                sections = emptyList(), results = emptyList(), page = 0, progress = BrowseProgress(), error = null) }
            suggest(query, submittedLink = true)
            return
        }
        if (state.sourceKey.isEmpty()) return
        cancelRequests()
        _state.update { it.copy(direct = emptyList(), suggestions = emptyList()) }
        viewModelScope.launch { settings.addSearchHistory(query) }
        // Paging follows the submitted query and filters, even while the user edits a draft.
        val keyword = applyLanguageFilterKeyword(state.sourceKey, query, languageFilter)
        val committed = SearchSnapshot(state.sourceKey, keyword, state.selection,
            manager.all().associate { it.key to it.browseRevision })
        snapshot = committed
        if (state.sourceKey != AGGREGATED) return requestPage(committed, page = 1, cursor = null)
        val request = requestNumber
        _state.update { it.copy(submitted = false, loading = true, sections = emptyList(), error = null) }
        requestJob = viewModelScope.launch {
            val disabled = disabledSources.first()
            ensureActive()
            if (request != requestNumber) return@launch
            val sections = aggregateSources.filterNot { it.key in disabled }.map { SearchSection(it) }
            _state.update { it.copy(submitted = true, loading = false, sections = sections) }
            supervisorScope {
                sections.forEach { row -> launch { preview(row, committed, request) } }
            }
        }
    }

    fun retry(row: SearchSection) {
        val committed = snapshot?.takeIf { it.sourceKey == AGGREGATED } ?: return
        if (row.error == null || state.value.sections.none { it == row }) return
        val request = requestNumber
        val key = row.source.key
        if (retries[key]?.isActive == true) return
        retries[key] = viewModelScope.launch { preview(row, committed, request) }
    }

    fun expand(sourceKey: String) {
        val committed = snapshot ?: return
        val source = manager.find(sourceKey)
        if (source == null || source.browseRevision != committed.revisions[sourceKey]) {
            _state.update { it.copy(error = "漫画源已变更，请重新搜索") }
            return
        }
        selectSource(sourceKey)
        _state.update { it.copy(query = committed.keyword) }
        submit()
    }

    private suspend fun preview(row: SearchSection, search: SearchSnapshot, request: Int) {
        val key = row.source.key
        fun publish(next: SearchSection) {
            if (request != requestNumber) return
            _state.update { state ->
                state.copy(sections = state.sections.map { if (it.source.key == key) next else it })
            }
        }
        suspend fun available(): Boolean {
            val disabled = disabledSources.first()
            currentCoroutineContext().ensureActive()
            if (request != requestNumber) return false
            if (key !in disabled) return state.value.sections.any { it.source.key == key }
            _state.update { it.copy(sections = it.sections.filterNot { item -> item.source.key == key }) }
            return false
        }
        try {
            if (row.error != null) {
                if (!available()) return
                search.current(key)
                publish(SearchSection(row.source))
            }
            row.challenge?.let {
                val solved = cloudflare.solve(it)
                currentCoroutineContext().ensureActive()
                if (solved == null) return publish(row)
            }
            val result = permits.withPermit {
                if (!available()) return
                val source = search.current(key)
                val options = ComicMapping.defaultSelection(source.searchOptionGroups())
                val keyword = applyLanguageFilterKeyword(key, search.keyword, languageFilter)
                if (source.searchUsesLoadNext()) source.searchNextPage(keyword, options, null)
                else source.searchPage(keyword, options, 1)
            }
            currentCoroutineContext().ensureActive()
            val source = search.current(key)
            val visible = ContentRules.visibleBooks(result.comics, blocked, source.labels(_state.value.language))
            publish(SearchSection(row.source, visible.take(20), loading = false))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            publish(row.source.failedSection(failure))
        }
    }

    fun loadMore() {
        val state = _state.value
        val committed = snapshot ?: return
        if (state.loading || state.loadingMore || !state.hasMore || state.page == 0) return
        if (committed.sourceKey != state.sourceKey) return
        requestPage(committed, state.page + 1, state.next)
    }

    private fun requestPage(search: SearchSnapshot, page: Int, cursor: String?) {
        val request = ++requestNumber
        requestJob?.cancel()
        val first = page == 1
        _state.update {
            if (first) {
                it.copy(
                    loading = true, loadingMore = false, submitted = true, results = emptyList(),
                    error = null, page = 0, progress = BrowseProgress(),
                )
            } else {
                it.copy(loadingMore = true, error = null)
            }
        }
        requestJob = viewModelScope.launch {
            try {
                val source = search.current(search.sourceKey)
                val cursorPaged = source.searchUsesLoadNext()
                val result = if (cursorPaged) {
                    source.searchNextPage(search.keyword, search.selection, cursor, page)
                } else {
                    source.searchPage(search.keyword, search.selection, page)
                }
                currentCoroutineContext().ensureActive()
                if (request != requestNumber || search.sourceKey != _state.value.sourceKey) return@launch
                search.current(search.sourceKey)
                val visible = ContentRules.visibleBooks(result.comics, blocked, source.labels(_state.value.language))
                _state.update {
                    it.copy(
                        loading = false,
                        loadingMore = false,
                        results = if (first) visible else it.results + visible,
                        page = page,
                        progress = it.progress.accept(page, cursorPaged, result),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request != requestNumber) return@launch
                val message = error.message ?: if (first) "搜索失败" else "加载失败"
                val changed = manager.find(search.sourceKey)?.browseRevision != search.revisions[search.sourceKey]
                _state.update {
                    val result = if (changed) it.copy(results = emptyList(), progress = BrowseProgress()) else it
                    result.copy(loading = false, loadingMore = false, error = message)
                }
            }
        }
    }

    fun useHistory(keyword: String) {
        setQuery(keyword)
        submit()
    }

    fun deleteHistory(keyword: String) {
        viewModelScope.launch { settings.removeSearchHistory(keyword) }
    }

    fun clearHistory() {
        viewModelScope.launch { settings.clearSearchHistory() }
    }

    fun dismissError() = _state.update { it.copy(error = null) }
}
