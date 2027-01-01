package com.github.gwx90.revenera.feature.home.ui

import android.content.Context
import android.util.AtomicFile
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ContentRules.Companion.CANDIDATE_LIMIT
import com.github.gwx90.revenera.core.model.ContentRules.Companion.DISPLAY_COUNT
import com.github.gwx90.revenera.core.model.RuleBookKey
import com.github.gwx90.revenera.core.model.ruleKey
import com.github.gwx90.revenera.core.model.withContentRules
import com.github.gwx90.revenera.feature.details.data.*
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private const val CACHE_LIMIT = 1024 * 1024

// Resolve login and source versions once, before deciding whether to touch the cache.
internal data class DailyFeed(val sources: List<ComicSource>, val prefs: AppSettings, val cacheKey: String)

internal suspend fun dailyFeed(
    installed: List<ComicSource>, prefs: AppSettings, day: LocalDate, disabled: Set<String> = emptySet(),
): DailyFeed {
    val selection = prefs.dailyRecommendations
    val sources = installed.filter {
        selection.enabled && it.key !in disabled && (selection.sources.isEmpty() || it.key in selection.sources)
    }
    val signature = JSONArray().put(day.toString()).put(JSONArray(selection.sources)).put(JSONArray(selection.tags))
        .put(effectiveLanguage(prefs.language)).put(prefs.autoAddLanguageFilter.key)
        .put(JSONArray(prefs.explorePages)).put(prefs.searchSources?.let { JSONArray(it) })
    for (source in sources) {
        currentCoroutineContext().ensureActive()
        val loggedIn = try {
            source.isLogged()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            // An unavailable login getter must not invalidate other sources or reuse a signed-in cache.
            JSONObject.NULL
        }
        signature.put(JSONArray().put(source.key).put(source.version).put(source.scriptDigest).put(loggedIn))
    }
    return DailyFeed(sources, prefs, signature.toString())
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
            val (sources, prefs, key) = feed
            val selection = prefs.dailyRecommendations
            if (!selection.enabled || sources.isEmpty()) return@withLock emptyList()
            val allowed = sources.map { it.key }
            if (previous.isEmpty()) {
                val hits = picks(read(key), allowed, prefs.blockedWords)
                if (hits.isNotEmpty()) return@withLock hits
                // Let the dashboard use local history before the first network request.
                onCacheMiss()
            }

            val pool = sources.shuffled()
            val tags = selection.tags.shuffled()
            val jobs = if (tags.isEmpty()) {
                pool.flatMap { source ->
                    val pages = source.exploreEntries()
                    val enabled = if (prefs.explorePages.isEmpty()) pages.take(1) else pages.filter {
                        "${source.key}#${it.index}" in prefs.explorePages || it.title in prefs.explorePages
                    }
                    enabled.take(2).map { entry -> suspend { source.firstPage(entry) } }
                }
            } else {
                val searches = tags.map { tag ->
                    val matches = pool.mapNotNull { source ->
                        val item = source.categoryData()?.parts?.asSequence()?.flatMap { it.items }
                            ?.firstOrNull { it.label.trim().equals(tag, true) } ?: return@mapNotNull null
                        source to parsePageJump(item.target, tag)
                    }
                    matches.ifEmpty {
                        pool.filter { it.searchDeclared() && prefs.searchSources?.contains(it.key) != false }
                            .map { it to TagJump(TagJump.Kind.SEARCH, tag) }
                    }.map { (source, target) -> suspend { source.firstTagged(target, prefs) } }
                }
                searches.mapNotNull { it.firstOrNull() } + searches.flatMap { it.drop(1) }
            }
            // A second wave is useful only when the first did not fill the candidate pool.
            val candidates = mutableListOf<Comic>()
            for (batch in jobs.take(6).chunked(3)) {
                val pages = batch.map { action ->
                    async {
                        try {
                            withTimeoutOrNull(7_000) { action().shuffled().take(CANDIDATE_LIMIT) }.orEmpty()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            ensureActive()
                            emptyList()
                        }
                    }
                }.awaitAll()
                val wave = pages.flatten()
                val seed = Random.nextInt()
                val additions = withContentRules {
                    dailyCandidates(wave.map { it.ruleKey }, candidates.map { it.ruleKey }, allowed, seed)
                }
                additions.mapTo(candidates) { wave[it] }
                if (candidates.size == CANDIDATE_LIMIT) break
            }
            val chosen = picks(candidates, allowed, prefs.blockedWords, previous.map { it.ruleKey })
                .ifEmpty { picks(previous, allowed, prefs.blockedWords) }
            ensureActive()
            if (chosen.isNotEmpty()) write(key, chosen) { ensureActive() }
            chosen
        }
    }

    private suspend fun picks(
        comics: List<Comic>, allowed: List<String>, blocked: List<String>,
        previous: List<RuleBookKey> = emptyList(),
    ): List<Comic> {
        if (comics.isEmpty()) return emptyList()
        val order = withContentRules { dailyEligible(comics, allowed, blocked, previous) }
        val keys = order.map { comics[it].ruleKey }
        // Ask Room only about allowed, unblocked titles. No storage crosses the native boundary.
        val read = mutableListOf<RuleBookKey>()
        val downloaded = mutableListOf<RuleBookKey>()
        for (key in keys) {
            if (history.find(key.id, key.sourceKey) != null) read += key
            else if (local.find(key.id, key.sourceKey) != null) downloaded += key
        }
        return withContentRules { dailyPicks(keys, read, downloaded) }.map { comics[order[it]] }
    }

    private fun read(key: String): List<Comic> = runCatching {
        val bytes = cache.openRead().use { it.readNBytes(CACHE_LIMIT + 1) }
        if (bytes.size > CACHE_LIMIT) return emptyList()
        val data = JSONObject(bytes.decodeToString())
        if (data.getString("key") != key) return emptyList()
        val rows = data.getJSONArray("books")
        List(minOf(rows.length(), DISPLAY_COUNT)) { i ->
            val row = rows.getJSONObject(i)
            val tags = row.getJSONArray("tags")
            Comic(row.getString("id"), row.getString("title"), row.getString("source"), row.getString("cover"),
                subtitle = row.opt("subtitle") as? String, description = row.optString("description"),
                tags = List(tags.length()) { tags.getString(it) })
        }
    }.getOrDefault(emptyList())

    private fun write(key: String, comics: List<Comic>, checkActive: () -> Unit) {
        val rows = JSONArray()
        comics.forEach { book ->
            rows.put(JSONObject().put("id", book.id).put("source", book.sourceKey).put("title", book.title)
                .put("cover", book.cover).put("subtitle", book.subtitle).put("description", book.description)
                .put("tags", JSONArray(book.tags)))
        }
        val bytes = JSONObject().put("key", key).put("books", rows).toString().encodeToByteArray()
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
