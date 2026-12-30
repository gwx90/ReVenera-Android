package com.github.gwx90.revenera.feature.home.ui

import android.content.Context
import android.util.AtomicFile
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.model.Comic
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
private const val DISPLAY_COUNT = 10
private const val CANDIDATE_LIMIT = 24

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
            val allowed = sources.mapTo(mutableSetOf()) { it.key }
            if (previous.isEmpty()) {
                val hits = read(key).filter { it.sourceKey in allowed && eligible(it, prefs.blockedWords) }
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
            val candidates = linkedMapOf<Pair<String, String>, Comic>()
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
                for (item in pages.flatten().shuffled()) {
                    if (item.sourceKey !in allowed) continue
                    candidates.putIfAbsent(item.sourceKey to item.id, item)
                    if (candidates.size == CANDIDATE_LIMIT) break
                }
                if (candidates.size == CANDIDATE_LIMIT) break
            }
            val seen = previous.map { it.sourceKey to it.id }.toSet()
            val chosen = candidates.values.sortedBy { (it.sourceKey to it.id) in seen }
                .filter { eligible(it, prefs.blockedWords) }.take(DISPLAY_COUNT)
                .ifEmpty { previous.filter { it.sourceKey in allowed && eligible(it, prefs.blockedWords) } }
            ensureActive()
            if (chosen.isNotEmpty()) write(key, chosen) { ensureActive() }
            chosen
        }
    }

    private suspend fun eligible(comic: Comic, blocked: List<String>): Boolean {
        val values = listOf(comic.title, comic.subtitle.orEmpty(), comic.description) + comic.tags
        return comic.id.isNotBlank() && comic.title.isNotBlank() && !comic.isLocal &&
            blocked.none { word -> word.isNotBlank() && values.any { it.contains(word, ignoreCase = true) } } &&
            history.find(comic.id, comic.sourceKey) == null && local.find(comic.id, comic.sourceKey) == null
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
