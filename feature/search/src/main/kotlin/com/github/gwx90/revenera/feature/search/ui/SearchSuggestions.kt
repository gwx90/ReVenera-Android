package com.github.gwx90.revenera.feature.search.ui

import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.common.text.TagSuggestion
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.feature.details.data.directComicId
import kotlinx.coroutines.CancellationException

data class DirectComic(val source: SearchSource, val id: String)

internal fun ComicSource.searchFeature(name: String) = (metadata["search"] as? Map<*, *>)?.get(name)

internal suspend fun List<ComicSource>.directComics(text: String): List<DirectComic> {
    return mapNotNull { source ->
        val id = try {
            source.directComicId(text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // A broken matcher must not hide other sources.
        }
        id?.let { DirectComic(SearchSource(source.key, source.name), it) }
    }
}

internal fun EhTagTranslator.tagMatches(token: String): List<TagSuggestion> = matches(token)
