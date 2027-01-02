package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.datastore.HomeInstanceConfig
import com.github.gwx90.revenera.core.datastore.HomePackageStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.feature.details.data.RankingSpec
import com.github.gwx90.revenera.feature.details.data.rankingPage
import com.github.gwx90.revenera.feature.details.data.rankingSpec
import com.github.gwx90.revenera.core.rustbridge.ModuleAccess
import com.github.gwx90.revenera.core.rustbridge.homePermits
import kotlinx.serialization.json.Json
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal data class RankingSource(val key: String, val name: String, val digest: String, val spec: RankingSpec) {
    // A reload may replace the JS object without changing installedScripts. Never keep its old callbacks.
    fun current(manager: ComicSourceManager): ComicSource? =
        manager.find(key)?.takeIf { it.scriptDigest == digest && it.rankingSpec() == spec }

    // A2 grants did not record a period. Never silently replace a weekly query with a different chart.
    fun period(config: HomeInstanceConfig): String? = (config.period ?: "week").takeIf { it in spec.periods }
}

/** Rendering choices are deliberately absent. A change of view reuses the same result and page. */
internal data class RankingQuery(
    val slot: String, val version: String, val provider: String, val origin: RankingSource, val period: String,
)

// Use the signed provider and this instance's configuration, not the global
// transaction ID. Editing a sibling must not invalidate an unchanged card.
private fun PackageHomeModule.access() = ModuleAccess(
    instanceId, Json.encodeToString(listOf(pluginId, installed.fingerprint, version, config.providerId,
        config.componentId, config.period)), provider.capability, config.sourceKey.orEmpty(),
    provider.actions, installed.enabled, granted,
)

internal fun PackageHomeModule.query(active: Map<String, RankingSource>): RankingQuery? {
    val snapshot = access()
    if (!homePermits(snapshot, snapshot, false, "query-ranking", true)) return null
    val source = active[config.sourceKey] ?: return null
    val period = source.period(config) ?: return null
    return RankingQuery(slot, version, provider.providerId, source, period)
}

internal enum class RankingFailure(val label: String, val account: Boolean = false) {
    LOGIN("请先登录漫画源", true),
    EXPIRED("登录已过期", true),
    OFFLINE("网络不可用，请检查连接"),
    OTHER("排行加载失败"),
}

// Android's ranking adapter preserves original script exceptions. Only classify
// known markers here. Never display the raw exception or its request URL.
private fun rankingFailure(error: Exception): RankingFailure {
    val message = error.message.orEmpty()
    return when {
        message.contains("Login expired", true) -> RankingFailure.EXPIRED
        message.contains("Login required", true) -> RankingFailure.LOGIN
        error is java.io.IOException || listOf("Unable to resolve host", "Failed to connect", "Network is unreachable",
            "No address associated", "网络请求失败", "offline").any { message.contains(it, true) } -> RankingFailure.OFFLINE
        else -> RankingFailure.OTHER
    }
}

internal data class RankingFeed(
    val query: RankingQuery,
    val items: List<Comic> = emptyList(),
    val page: Int = 0,
    val maxPage: Int? = null,
    val next: String? = null,
    val cursors: Set<String> = emptySet(),
    val hasMore: Boolean = true,
    val loading: Boolean = false,
    val failure: RankingFailure? = null,
) {
    val failed: Boolean get() = failure != null
}

/** Scope is HomeViewModel's main scope. Jobs live across lazy-list disposal, never across removal or revocation. */
internal class HomePackageRuntime(
    private val manager: ComicSourceManager,
    private val implicit: ImplicitDataStore,
    private val store: HomePackageStore,
    private val layout: StateFlow<HomeLayoutState>,
    private val scope: CoroutineScope,
) {
    private val current = MutableStateFlow<Map<String, RankingFeed>>(emptyMap())
    val rankings = current.asStateFlow()
    private val blocked = MutableStateFlow<List<String>>(emptyList())
    val blockedWords = blocked.asStateFlow()

    fun updateBlockedWords(words: List<String>) { blocked.value = words }

    fun visibleBooks(feed: RankingFeed, words: List<String> = blocked.value): List<Comic> =
        if (words.isEmpty()) feed.items else rankedBooks(feed.items, feed.query.origin.key, words)

    private val jobs = mutableMapOf<String, Job>()
    private val visible = layout.distinctUntilChangedBy { it.registry to it.saved }
        .map { it.visiblePackages }.distinctUntilChanged()

    // Only enumerate ranking metadata when a visible package can use it. This flow never loads a page.
    @OptIn(ExperimentalCoroutinesApi::class)
    val sources = visible.map { modules ->
        modules.values.any { module -> module.installed.manifest.providers.any { it.needsSource } }
    }.distinctUntilChanged().flatMapLatest { needed ->
        if (!needed) flowOf(emptyMap()) else manager.installedScripts.combine(implicit.disabledComicSources) { _, disabled ->
            buildMap {
                for (source in manager.all()) {
                    if (source.key in disabled) continue
                    source.rankingSpec()?.let { put(source.key, RankingSource(source.key, source.name, source.scriptDigest, it)) }
                }
            }
        }.catch { emit(emptyMap()) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    init {
        scope.launch {
            visible.combine(sources) { modules, active ->
                modules.values.mapNotNull { it.query(active) }.associateBy { it.slot }
            }.distinctUntilChanged().collect { queries ->
                for ((slot, feed) in current.value) {
                    if (queries[slot] != feed.query) {
                        jobs.remove(slot)?.cancel()
                        current.update { it - slot }
                    }
                }
                for ((slot, query) in queries) {
                    if (slot !in current.value) request(RankingFeed(query))
                }
            }
        }
    }

    private fun active(slot: String) = layout.value.visiblePackages[slot]

    fun permits(module: PackageHomeModule, capability: String, action: String): Boolean {
        val live = layout.value
        return module.provider.capability == capability && homePermits(module.access(),
            live.visiblePackages[module.slot]?.access(), live.draft != null, action, true)
    }

    suspend fun configure(module: PackageHomeModule, config: HomeInstanceConfig) {
        check(layout.value.draft == null && active(module.slot) == module)
        val keys = sources.value.filterValues { it.current(manager) != null }.keys
        if (config.granted && config.sourceKey != null) {
            check(sources.value[config.sourceKey]?.period(config) != null)
            check(config.sourceKey !in implicit.disabledComicSources.first())
        }
        withContext(Dispatchers.IO) { store.configureInstance(module.installed, module.instanceId, config, keys) }
    }

    private fun resolve(query: RankingQuery): ComicSource? =
        if (active(query.slot)?.query(sources.value) == query) query.origin.current(manager) else null

    fun book(module: PackageHomeModule, feed: RankingFeed, key: Pair<String, String>): Comic? {
        if (!permits(module, "data.source-ranking", "open-details") ||
            current.value[module.slot] !== feed || resolve(feed.query) == null) return null
        return visibleBooks(feed).firstOrNull { it.sourceKey == key.first && it.id == key.second }
    }

    private var awaitingAccount: RankingFeed? = null

    fun accountFor(feed: RankingFeed): String? {
        if (feed.failure?.account != true || layout.value.draft != null ||
            current.value[feed.query.slot] !== feed || resolve(feed.query) == null) return null
        awaitingAccount = feed
        return feed.query.origin.key
    }

    suspend fun resumeAccount() {
        val feed = awaitingAccount ?: return
        awaitingAccount = null
        val source = resolve(feed.query) ?: return
        val logged = try {
            source.isLogged()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        // loadMore rechecks the instance, including revocations and source changes.
        if (logged) loadMore(feed)
    }

    fun loadMore(feed: RankingFeed) = scope.launch {
        if (layout.value.draft == null && feed.hasMore && !feed.loading &&
            current.value[feed.query.slot] === feed) request(feed)
    }

    fun refresh(feed: RankingFeed) = scope.launch {
        if (layout.value.draft == null && !feed.loading &&
            current.value[feed.query.slot] === feed) request(RankingFeed(feed.query))
    }

    private fun request(before: RankingFeed) {
        val query = before.query
        val slot = query.slot
        val pending = before.copy(loading = true, failure = null)
        current.update { it + (slot to pending) }
        jobs[slot] = scope.launch {
            val source = resolve(query) ?: return@launch
            val page = before.page + 1
            val result = try {
                val data = source.rankingPage(query.period, page, before.next)
                ensureActive()
                val all = before.items + data.comics
                val books = rankedBooks(all, source.key)
                val next = data.next?.takeUnless { it in before.cursors }
                val limit = data.maxPage ?: before.maxPage
                val more = when {
                    query.origin.spec.cursorPaging -> next != null
                    data.comics.isEmpty() -> false
                    limit != null -> page < limit
                    else -> books.size > before.items.size
                }
                before.copy(items = books, page = page, maxPage = limit, next = next, hasMore = more,
                    cursors = if (next == null) before.cursors else before.cursors + next, failure = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                before.copy(failure = rankingFailure(error))
            }
            ensureActive()
            if (resolve(query) != null) current.update { if (it[slot] === pending) it + (slot to result) else it }
        }
    }
}
