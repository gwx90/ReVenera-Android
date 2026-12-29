package com.github.gwx90.revenera.feature.search.ui

import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.common.text.TagSuggestion
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.feature.details.data.call
import java.net.URI
import kotlinx.coroutines.CancellationException

data class DirectComic(val source: SearchSource, val id: String)

internal fun ComicSource.searchFeature(name: String) = (metadata["search"] as? Map<*, *>)?.get(name)

internal suspend fun List<ComicSource>.directComics(text: String): List<DirectComic> {
    val host = runCatching { URI(text) }.getOrNull()?.takeIf {
        it.scheme.equals("https", true) || it.scheme.equals("http", true)
    }?.host
    return mapNotNull { source ->
        val id = try {
            if (host != null) {
                val link = source.metadata["link"] as? Map<*, *> ?: return@mapNotNull null
                val domains = link["domains"] as? List<*> ?: return@mapNotNull null
                if (domains.none { host.equals(it as? String, true) }) return@mapNotNull null
                source.call("comic.link.linkToId", listOf(text)) { it?.toString() }
            } else {
                val pattern = source.metadata["idMatch"] as? String ?: return@mapNotNull null
                text.takeIf { pattern.isNotBlank() && Regex(pattern).containsMatchIn(it) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // A broken matcher must not hide other sources.
        }
        if (id.isNullOrBlank()) null else DirectComic(SearchSource(source.key, source.name), id)
    }
}

private val searchNamespaces = listOf(
    "female", "male", "parody", "character", "other", "mixed", "language", "artist", "group", "cosplayer",
)

internal fun EhTagTranslator.tagMatches(token: String): List<TagSuggestion> {
    val namespace = token.substringBefore(':', "").lowercase()
    val text = token.substringAfter(':')
    val matches = mutableListOf<TagSuggestion>()
    val spaces = searchNamespaces.filter { namespace.isEmpty() || it == namespace }
    for (ns in spaces) matches.addAll(suggest(text, ns, 100 - matches.size))
    for (ns in spaces) {
        if (matches.size >= 200) break
        for (row in search(text, ns, 200)) {
            // The substring index also contains prefixes. Never fill beyond the prefix cap with them.
            if (row.key.startsWith(text, true) || row.translation.startsWith(text, true)) continue
            matches.add(row)
            if (matches.size == 200) break
        }
    }
    return matches
}
