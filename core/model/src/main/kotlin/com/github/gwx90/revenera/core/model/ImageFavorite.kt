package com.github.gwx90.revenera.core.model

import kotlinx.serialization.json.JsonElement

/** Comic level row of the image favorites feature. */
data class ImageFavoriteComic(
    val comicId: String,
    val title: String,
    val sourceKey: String = SourceKeys.LOCAL,
    val subtitle: String = "",
    val author: String = "",
    val tags: List<String> = emptyList(),
    val translatedTags: List<String> = emptyList(),
    val updatedAtEpochMs: Long = 0L,
    val maxPage: Int = 0,
    /** Source specific extras kept verbatim for `.venera` round trips. */
    val other: Map<String, JsonElement> = emptyMap(),
)

/** Episode group of favorited images; [ep] is 1-based. */
data class ImageFavoriteEpisode(
    val eid: String,
    val ep: Int,
    val epName: String,
    val epMaxPage: Int = 0,
    /** Favorited page numbers (1-based), in ascending order. */
    val pages: List<Int> = emptyList(),
)

/** A favorite uses the global flat index. Reading history uses ep within group (all 1-based). */
data class FavoritePosition(val eid: String?, val flatEp: Int, val group: Int?, val ep: Int)

/** One favorited image. */
data class ImageFavoriteItem(
    val comicId: String,
    val sourceKey: String,
    val eid: String,
    val ep: Int,
    val epName: String,
    val page: Int,
    val imageKey: String,
    val epMaxPage: Int = 0,
    val isAutoFavorite: Boolean = false,
) {
    /** Resolve against the full source index, never the list of files left on disk. */
    fun positionIn(chapters: ComicChapters?): FavoritePosition? {
        if (chapters == null || chapters.isEmpty) {
            return if (ep == 1 && (eid.isBlank() || eid == "0" || eid == "1")) FavoritePosition(null, 1, null, 1)
            else null
        }
        // Legacy local favorites stored the original numeric chapter ID only in ep.
        val id = eid.ifBlank {
            if (sourceKey == SourceKeys.LOCAL) ep.toString() else chapters.chapterIds.getOrNull(ep - 1) ?: return null
        }
        if (chapters is ComicChapters.Grouped) {
            var before = 0
            chapters.groups.values.forEachIndexed { group, entries ->
                val index = entries.keys.indexOf(id)
                if (index >= 0) return FavoritePosition(id, before + index + 1, group + 1, index + 1)
                before += entries.size
            }
            return null
        }
        val index = chapters.chapterIds.indexOf(id)
        return if (index >= 0) FavoritePosition(id, index + 1, null, index + 1) else null
    }

    companion object {
        /** Groups flat item rows into the episode tree the favorites UI renders. */
        fun groupByEpisode(items: List<ImageFavoriteItem>): List<ImageFavoriteEpisode> =
            items.groupBy { Triple(it.comicId, it.sourceKey, it.eid) }
                .map { (key, rows) ->
                    val first = rows.first()
                    ImageFavoriteEpisode(
                        eid = key.third,
                        ep = first.ep,
                        epName = first.epName,
                        epMaxPage = first.epMaxPage,
                        pages = rows.map { it.page }.distinct().sorted(),
                    )
                }
                .sortedWith(compareBy({ it.ep }, { it.eid }))
    }
}
