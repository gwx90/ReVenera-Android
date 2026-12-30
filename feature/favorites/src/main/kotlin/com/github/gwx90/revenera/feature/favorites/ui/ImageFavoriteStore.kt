package com.github.gwx90.revenera.feature.favorites.ui

import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.designsystem.sourceDisplayName
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.feature.library.ui.RemovalController
import com.github.gwx90.revenera.feature.library.ui.UndoAnchor
import javax.inject.Inject
import kotlinx.coroutines.flow.combine

class ImageFavoriteStore @Inject constructor(private val dao: ImageFavoriteDao) {
    val removal = RemovalController(RemovalController.Target.IMAGES)

    /** Pages and episodes are 1-based. A missing cover key is resolved from the chapter on demand. */
    suspend fun add(comic: ImageFavoriteComic, item: ImageFavoriteItem, firstPageKey: String? = null) {
        require(item.sourceKey == comic.sourceKey && item.comicId == comic.comicId)
        require(item.page > 0 && item.ep > 0)
        val cover = if (item.page == 1) null else item.copy(
            page = 1, imageKey = firstPageKey.orEmpty(), isAutoFavorite = true,
        )
        removal.replace {
            val addedCover = dao.addPage(
                comic.copy(updatedAtEpochMs = System.currentTimeMillis()).toEntity(),
                item.copy(isAutoFavorite = false).toEntity(),
                cover?.toEntity(),
            )
            if (addedCover) setOf(item.key, checkNotNull(cover).key) else setOf(item.key)
        }
    }

    fun stageRemoval(items: List<ImageFavoriteItem>, timeout: Long, anchor: UndoAnchor? = null) {
        removal.stage(items.mapTo(mutableSetOf()) { it.key }, timeout, anchor = anchor) { remaining ->
            remove(items.filter { it.key in remaining })
        }
    }

    internal val groups = combine(dao.observeComics(), dao.observeAllItems()) { comics, items ->
        val pages = items.groupBy { it.sourceKey to it.comicId }
        comics.mapNotNull { comic ->
            pages[comic.sourceKey to comic.comicId]?.let { rows ->
                val unique = rows.map { it.toModel() }.distinctBy { it.key }
                ImageGroup(comic.toModel(), unique)
            }
        }
    }

    internal suspend fun remove(items: List<ImageFavoriteItem>) = dao.removePages(items.map { it.toEntity() })
}

private val ImageFavoriteItem.chapterKey: String
    get() = "${eid.length}:$eid:${if (eid.isBlank()) ep else 0}"

val ImageFavoriteItem.key: String
    get() = "${sourceKey.length}:$sourceKey${comicId.length}:$comicId$chapterKey:$page"

internal data class ImageGroup(val comic: ImageFavoriteComic, val pages: List<ImageFavoriteItem>) {
    val key = "${comic.sourceKey.length}:${comic.sourceKey}${comic.comicId}"
    val total = pages.distinctBy { it.chapterKey }.sumOf { it.epMaxPage }.takeIf { it > 0 } ?: comic.maxPage
    val ratio get() = if (total > 0) pages.size.toDouble() / total else 0.0
    val tags = comic.tags.map { it.substringAfterLast(':').trim() }.filter { it.isNotEmpty() }.distinct()
}

internal enum class ImageOrder(val code: String, val label: String) {
    Title("Title", "标题"), Oldest("Time Asc", "最早收藏"), Newest("Time Desc", "最近收藏"),
    Count("Favorite Num", "数量"), Ratio("Favorite Num Compare Comic Pages", "占比"),
}

internal enum class ImageMetric(val label: String) { Tag("标签"), Author("作者"), Comic("漫画") }

internal data class ImageBar(val metric: ImageMetric, val id: String, val label: String, val count: Int) {
    fun matches(group: ImageGroup) = when (metric) {
        ImageMetric.Tag -> id in group.tags
        ImageMetric.Author -> id == group.comic.author
        ImageMetric.Comic -> id == group.key
    }
}

internal fun imageBars(
    groups: List<ImageGroup>, metric: ImageMetric, translator: EhTagTranslator? = null,
    names: Map<String, String> = emptyMap(),
): List<ImageBar> {
    val counts = mutableMapOf<String, Int>()
    val labels = mutableMapOf<String, String>()
    for (group in groups) {
        when (metric) {
            ImageMetric.Tag -> {
                group.tags.forEach { counts[it] = (counts[it] ?: 0) + 1 }
                if (translator != null) for (raw in group.comic.tags) {
                    val id = raw.substringAfterLast(':').trim()
                    if (id !in labels) {
                        val label = translator.translateTag(raw)
                        if (label != raw) labels[id] = label
                    }
                }
            }
            ImageMetric.Author -> group.comic.author.takeIf { it.isNotBlank() }?.let {
                counts[it] = (counts[it] ?: 0) + group.pages.size
            }
            ImageMetric.Comic -> {
                counts[group.key] = group.pages.size
                labels[group.key] = "${group.comic.title} · ${sourceDisplayName(group.comic.sourceKey, names)}"
            }
        }
    }
    return counts.map { (id, n) -> ImageBar(metric, id, labels[id] ?: id, n) }.sortedByDescending { it.count }
}

internal data class ImageFilter(
    val order: ImageOrder = ImageOrder.Title,
    val minimum: Int = 0,
    val range: String = "",
    val query: String = "",
    val drill: ImageBar? = null,
) {
    fun apply(
        groups: List<ImageGroup>, hidden: Set<String>, now: Long, normalize: (String) -> String,
    ): List<ImageGroup> {
        val end = range.substringBefore(':').toLongOrNull() ?: now
        val duration = range.substringAfter(':', "").toLongOrNull() ?: 0L
        val search = query.trim().let { if (it.isBlank()) "" else normalize(it) }
        val result = groups.mapNotNull { group ->
            val comic = group.comic
            if (duration > 0 && comic.updatedAtEpochMs !in (end - duration + 1)..end) return@mapNotNull null
            if (drill?.matches(group) == false) return@mapNotNull null
            if (search.isNotEmpty() && (listOf(comic.title, comic.subtitle, comic.author, comic.comicId) +
                    comic.tags + comic.translatedTags).none { normalize(it).contains(search, ignoreCase = true) }
            ) return@mapNotNull null
            val visible = if (hidden.isEmpty()) group else group.copy(pages = group.pages.filterNot { it.key in hidden })
            visible.takeIf { it.pages.size > minimum.coerceAtLeast(0) }
        }
        return when (order) {
            ImageOrder.Title -> result.sortedBy { it.comic.title }
            ImageOrder.Oldest -> result.sortedBy { it.comic.updatedAtEpochMs }
            ImageOrder.Newest -> result.sortedByDescending { it.comic.updatedAtEpochMs }
            ImageOrder.Count -> result.sortedByDescending { it.pages.size }
            ImageOrder.Ratio -> result.sortedByDescending { it.ratio }
        }
    }
}
