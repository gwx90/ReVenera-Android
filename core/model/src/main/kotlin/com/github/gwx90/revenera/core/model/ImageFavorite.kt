package com.github.gwx90.revenera.core.model

import com.github.gwx90.revenera.core.rustbridge.ReaderChapter
import com.github.gwx90.revenera.core.rustbridge.RuleBookKey as NativeKey
import com.github.gwx90.revenera.core.rustbridge.favoriteEpisode
import com.github.gwx90.revenera.core.rustbridge.favoriteLocation
import com.github.gwx90.revenera.core.rustbridge.favoritePictureKey
import com.github.gwx90.revenera.core.rustbridge.favoriteSourceId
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
    /** Keep the group only when IDs repeat. The script receives the original ID. */
    fun forGroup(group: String?) = copy(eid = favoriteEpisode(eid, group))
    val sourceEpisode: String? get() = favoriteSourceId(eid).ifBlank { null }

    fun pictureKey(number: Int = page) =
        favoritePictureKey(NativeKey(sourceKey, comicId), eid, ep, number)

    /** Resolve against the full source index, never the list of files left on disk. */
    fun positionIn(chapters: ComicChapters?): FavoritePosition? {
        val directory = when (chapters) {
            is ComicChapters.Flat -> chapters.chapters.keys.map { ReaderChapter("", it, "") }
            is ComicChapters.Grouped -> chapters.groups.flatMap { (group, entries) ->
                entries.keys.map { ReaderChapter(group, it, "") }
            }
            null -> emptyList()
        }
        val target = favoriteLocation(directory, eid, ep, sourceKey == SourceKeys.LOCAL) ?: return null
        val chapter = directory.getOrNull(target.index)
        // The reader also counts empty groups, which have no rows in the flat directory.
        val group = if (chapters is ComicChapters.Grouped && chapter != null) {
            chapters.groups.keys.indexOf(chapter.group) + 1
        } else null
        return FavoritePosition(chapter?.id, target.index + 1, group, target.ep)
    }

    companion object {
        /** Groups flat item rows into the episode tree the favorites UI renders. */
        fun groupByEpisode(items: List<ImageFavoriteItem>): List<ImageFavoriteEpisode> =
            items.groupBy { it.pictureKey(0) }
                .map { (_, rows) ->
                    val first = rows.first()
                    ImageFavoriteEpisode(
                        eid = first.eid,
                        ep = first.ep,
                        epName = first.epName,
                        epMaxPage = first.epMaxPage,
                        pages = rows.map { it.page }.distinct().sorted(),
                    )
                }
                .sortedWith(compareBy({ it.ep }, { it.eid }))
    }
}
