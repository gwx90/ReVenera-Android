package com.github.gwx90.revenera.feature.home.ui

import android.content.Context
import android.util.AtomicFile
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ContentRules
import com.github.gwx90.revenera.core.model.ContentRules.CANDIDATE_LIMIT
import com.github.gwx90.revenera.core.model.ContentRules.DISPLAY_COUNT
import com.github.gwx90.revenera.core.model.RuleBookKey
import com.github.gwx90.revenera.core.model.ruleKey
import com.github.gwx90.revenera.core.rustbridge.DailyConfig
import com.github.gwx90.revenera.core.rustbridge.DailyEndpoint
import com.github.gwx90.revenera.core.rustbridge.DailyOrigin
import com.github.gwx90.revenera.core.rustbridge.RuleBookKey as NativeKey
import com.github.gwx90.revenera.core.rustbridge.RuleComic
import com.github.gwx90.revenera.core.rustbridge.dailyCacheKey
import com.github.gwx90.revenera.core.rustbridge.dailyRefresh
import com.github.gwx90.revenera.core.rustbridge.dailyRequests
import com.github.gwx90.revenera.core.rustbridge.dailySample
import com.github.gwx90.revenera.core.rustbridge.dailySources
import com.github.gwx90.revenera.core.rustbridge.homeOnline
import com.github.gwx90.revenera.core.rustbridge.mediaScopeKey
import com.github.gwx90.revenera.feature.details.data.*
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private const val CACHE_LIMIT = 1024 * 1024

// Resolve login and source versions once, before deciding whether to touch the cache.
internal data class DailyFeed(
    val sources: List<ComicSource>, val prefs: AppSettings, val cacheKey: String, val config: DailyConfig,
)

private fun Comic.row() = RuleComic(NativeKey(sourceKey, id), title, subtitle.orEmpty(), description, tags)
private fun RuleBookKey.native() = NativeKey(sourceKey, id)

internal fun rankedBooks(items: List<Comic>, source: String, blocked: List<String> = emptyList()): List<Comic> {
    if (items.isEmpty()) return emptyList()
    val plan = homeOnline(items.map { it.row() }, listOf(source), blocked, emptyList(), emptyList(),
        ranking = true, day = 0, seed = 0, limit = items.size, batch = 0)
    return plan.indices.map(items::get)
}

internal suspend fun dailyFeed(
    installed: List<ComicSource>, prefs: AppSettings, day: LocalDate, disabled: Set<String> = emptySet(),
): DailyFeed {
    val selection = prefs.dailyRecommendations
    val config = DailyConfig(selection.enabled, selection.sources, selection.tags, prefs.explorePages,
        prefs.searchSources, effectiveLanguage(prefs.language), prefs.autoAddLanguageFilter.key, day.toEpochDay().toInt(), 0)
    val sources = dailySources(installed.map { it.key }, disabled.toList(), config).map(installed::get)
    val origins = sources.map { source ->
        currentCoroutineContext().ensureActive()
        val loggedIn = try {
            source.isLogged()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            // An unavailable login getter must not invalidate other sources or reuse a signed-in cache.
            null
        }
        DailyOrigin(source.key, source.version,
            mediaScopeKey(source.key, source.scriptDigest, source.mediaSession), loggedIn)
    }
    return DailyFeed(sources, prefs, dailyCacheKey(config, origins), config)
}

/** One cache file for this device. Serialize publication with foreground checks and manual refresh. */
@Singleton
class DailyRecommendations @Inject constructor(
    @ApplicationContext context: Context,
    private val history: HistoryRepository,
    private val local: LocalComicDao,
) {
    private val cache = AtomicFile(context.cacheDir.resolve("daily-picks.json"))
    private val mutex = Mutex()

    internal suspend fun load(
        feed: DailyFeed,
        previous: List<Comic> = emptyList(),
        onCacheMiss: suspend () -> Unit = {},
    ): List<Comic> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val (sources, prefs, key, config) = feed
            if (sources.isEmpty()) return@withLock emptyList()
            val allowed = sources.map { it.key }
            val cached = read(key)
            if (previous.isEmpty()) {
                val hits = picks(cached.books, allowed, prefs.blockedWords)
                if (hits.isNotEmpty()) return@withLock hits
                // Let the dashboard use local history before the first network request.
                onCacheMiss()
            }

            val batch = if (previous.isEmpty()) 0 else (cached.batch + 1).coerceAtLeast(1)
            val pages = sources.map { if (config.tags.isEmpty()) it.exploreEntries() else emptyList() }
            val categories = sources.map { source ->
                if (config.tags.isEmpty()) emptyList() else source.categoryData()?.parts?.flatMap { it.items }.orEmpty()
            }
            val endpoints = sources.mapIndexed { i, source ->
                DailyEndpoint(source.key, pages[i].map { it.index }, pages[i].map { it.title },
                    categories[i].map { it.label }, source.searchDeclared())
            }
            val jobs = dailyRequests(endpoints, config, batch)
            // Execute bounded waves in plan order even if callbacks finish out of order.
            val candidates = mutableListOf<Comic>()
            for (wave in jobs.chunked(3)) {
                val results = wave.map { request ->
                    async {
                        try {
                            withTimeoutOrNull(7_000) {
                                val source = sources[request.source]
                                val books = request.explore?.let { source.firstPage(pages[request.source][it]) } ?: run {
                                    val tag = config.tags[checkNotNull(request.tag)]
                                    val target = request.category?.let {
                                        parsePageJump(categories[request.source][it].target, tag)
                                    } ?: TagJump(TagJump.Kind.SEARCH, tag)
                                    source.firstTagged(target, prefs)
                                }
                                val valid = books.filter { it.sourceKey == source.key }
                                dailySample(valid.size, config.day, config.seed, batch).map(valid::get)
                            }.orEmpty()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            ensureActive()
                            emptyList()
                        }
                    }
                }.awaitAll()
                val rows = results.flatten()
                val additions = ContentRules.dailyCandidates(
                    rows.map { it.ruleKey }, candidates.map { it.ruleKey }, allowed, config.day xor config.seed xor batch,
                )
                additions.sorted().mapTo(candidates) { rows[it] }
                if (candidates.size == CANDIDATE_LIMIT) break
            }
            val chosen = picks(candidates, allowed, prefs.blockedWords, previous.map { it.ruleKey }, config, batch)
                .ifEmpty { picks(previous, allowed, prefs.blockedWords) }
            ensureActive()
            if (chosen.isNotEmpty()) write(key, chosen, batch) { ensureActive() }
            chosen
        }
    }

    private suspend fun picks(
        comics: List<Comic>, allowed: List<String>, blocked: List<String>,
        previous: List<RuleBookKey> = emptyList(), config: DailyConfig? = null, batch: Int = 0,
    ): List<Comic> {
        if (comics.isEmpty()) return emptyList()
        val order = ContentRules.dailyEligible(comics, allowed, blocked, previous)
        val keys = order.map { comics[it].ruleKey }
        // Ask Room only about allowed, unblocked titles. No storage crosses the native boundary.
        val read = mutableListOf<RuleBookKey>()
        val downloaded = mutableListOf<RuleBookKey>()
        for (key in keys) {
            if (history.find(key.id, key.sourceKey) != null) read += key
            else if (local.find(key.id, key.sourceKey) != null) downloaded += key
        }
        // Revalidate disk hits without shuffling the saved page again.
        if (config == null) return ContentRules.dailyPicks(keys, read, downloaded).map { comics[order[it]] }
        val selection = dailyRefresh(comics.map { it.row() }, allowed, blocked, read.map { it.native() },
            downloaded.map { it.native() }, false, config.day, config.seed, DISPLAY_COUNT, batch, previous.map { it.native() })
        return selection.indices.map(comics::get)
    }

    private data class Cached(val batch: Int = 0, val books: List<Comic> = emptyList())

    private fun read(key: String): Cached = runCatching {
        val bytes = cache.openRead().use { it.readNBytes(CACHE_LIMIT + 1) }
        if (bytes.size > CACHE_LIMIT) return Cached()
        val data = JSONObject(bytes.decodeToString())
        if (data.getString("key") != key) return Cached()
        val rows = data.getJSONArray("books")
        val books = List(minOf(rows.length(), DISPLAY_COUNT)) { i ->
            val row = rows.getJSONObject(i)
            val tags = row.getJSONArray("tags")
            Comic(row.getString("id"), row.getString("title"), row.getString("source"), row.getString("cover"),
                subtitle = row.opt("subtitle") as? String, description = row.optString("description"),
                tags = List(tags.length()) { tags.getString(it) })
        }
        Cached(data.optInt("batch", 0).coerceAtLeast(0), books)
    }.getOrDefault(Cached())

    private fun write(key: String, comics: List<Comic>, batch: Int, checkActive: () -> Unit) {
        val rows = JSONArray()
        comics.forEach { book ->
            rows.put(JSONObject().put("id", book.id).put("source", book.sourceKey).put("title", book.title)
                .put("cover", book.cover).put("subtitle", book.subtitle).put("description", book.description)
                .put("tags", JSONArray(book.tags)))
        }
        val bytes = JSONObject().put("key", key).put("batch", batch).put("books", rows).toString().encodeToByteArray()
        if (bytes.size > CACHE_LIMIT) return
        try {
            val output = cache.startWrite()
            try {
                output.write(bytes)
                checkActive()
                cache.finishWrite(output)
            } catch (failure: Throwable) {
                cache.failWrite(output)
                throw failure
            }
        } catch (_: java.io.IOException) {
            // An unavailable cache must not hide the current batch.
        }
    }
}

private suspend fun ComicSource.firstPage(entry: ExploreEntry): List<Comic> = when (entry.kind) {
    ExploreKind.MULTI_PAGE_LIST -> if (exploreUsesLoadNext(entry.index)) exploreNext(entry.index, null).comics
        else explorePage(entry.index, 1).comics
    ExploreKind.MIXED -> exploreMixed(entry.index, 1).blocks.flatMap { it.comics }
    else -> exploreBlocks(entry.index).flatMap { it.comics }
}

private suspend fun ComicSource.firstTagged(target: TagJump, prefs: AppSettings): List<Comic> {
    val name = target.keyword
    if (target.kind == TagJump.Kind.CATEGORY && categoryComicsDeclared()) {
        val groups = if (categoryComicsHasOptionLoader()) categoryComicsOptions(name, target.param)
            else categoryComicsOptionGroups().orEmpty()
        val defaults = ComicMapping.defaultSelection(groups.filter { ComicMapping.visible(it, name) })
        return categoryComics(name, target.param, mergeSelection(defaults, target.options), 1).comics
    }
    if (!searchDeclared() || prefs.searchSources?.contains(key) == false) return emptyList()
    val query = applyLanguageFilterKeyword(key, name, prefs.autoAddLanguageFilter)
    val options = mergeSelection(ComicMapping.defaultSelection(searchOptionGroups()), target.options)
    return if (searchUsesLoadNext()) searchNextPage(query, options, null).comics else searchPage(query, options, 1).comics
}
