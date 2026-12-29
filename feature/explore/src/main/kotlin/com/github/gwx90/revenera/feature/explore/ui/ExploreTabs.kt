package com.github.gwx90.revenera.feature.explore.ui

import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.feature.details.data.ExploreEntry
import com.github.gwx90.revenera.feature.details.data.exploreEntries

// DataStore defaults to []. A real id always has a nonempty source key and numeric index.
internal val clearedExploreTabs = listOf("#none")

/** One configured explore tab: a source plus one of its explore pages. */
data class ExploreTab(val sourceKey: String, val sourceName: String, val entry: ExploreEntry) {
    val id: String get() = sourceKey + "#" + entry.index
}

/**
 * Resolves the stored "sourceKey#index" tab ids against the installed sources.
 * An empty configuration means every source that declares explore, first page.
 */
fun resolveExploreTabs(configured: List<String>, sources: List<ComicSource>): List<ExploreTab> {
    if (configured == clearedExploreTabs) return emptyList()
    val available = sources.mapNotNull { source ->
        val entries = source.exploreEntries()
        if (entries.isEmpty()) null else source.key to (source.name to entries)
    }.toMap()
    if (available.isEmpty()) return emptyList()
    if (configured.isEmpty()) {
        return available.map { (key, value) ->
            ExploreTab(key, value.first, value.second.first())
        }
    }
    return configured.distinct().mapNotNull { id ->
        val separator = id.lastIndexOf('#')
        if (separator <= 0) return@mapNotNull null
        val sourceKey = id.substring(0, separator)
        val index = id.substring(separator + 1).toIntOrNull() ?: return@mapNotNull null
        val value = available[sourceKey] ?: return@mapNotNull null
        val entry = value.second.firstOrNull { it.index == index } ?: return@mapNotNull null
        ExploreTab(sourceKey, value.first, entry)
    }
}

/** Every explore page of every installed source, used by the tab manager. */
fun allExploreTabs(sources: List<ComicSource>): List<ExploreTab> = sources.flatMap { source ->
    source.exploreEntries().map { entry -> ExploreTab(source.key, source.name, entry) }
}

/** Hidden pages follow the current visible order and keep their place while toggled. */
internal data class ExploreTabDraft(val order: List<ExploreTab>, val checked: Set<String>) {
    fun toggle(id: String) = copy(checked = if (id in checked) checked - id else checked + id)

    fun move(id: String, step: Int): ExploreTabDraft {
        val from = order.indexOfFirst { it.id == id }
        val to = from + step
        if (from < 0 || to !in order.indices) return this
        return copy(order = order.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun visible() = order.filter { it.id in checked }
}

internal fun exploreTabDraft(current: List<ExploreTab>, available: List<ExploreTab>): ExploreTabDraft {
    val byId = available.associateBy { it.id }
    val visible = current.mapNotNull { byId[it.id] }
    return ExploreTabDraft((visible + available).distinctBy { it.id }, visible.map { it.id }.toSet())
}
