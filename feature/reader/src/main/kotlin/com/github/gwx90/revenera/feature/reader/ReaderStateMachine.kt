package com.github.gwx90.revenera.feature.reader

import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.LocalComic
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.core.model.repeatedChapterIds

internal val ReaderMode.vertical: Boolean
    get() = this == ReaderMode.GALLERY_TOP_TO_BOTTOM || this == ReaderMode.CONTINUOUS_TOP_TO_BOTTOM

internal val ReaderMode.rtl: Boolean
    get() = this == ReaderMode.GALLERY_RIGHT_TO_LEFT || this == ReaderMode.CONTINUOUS_RIGHT_TO_LEFT

internal val ReaderMode.zoomLimit: Float get() = if (isGallery) 10f else 2.5f

internal enum class ReaderCanvas {
    COMPOSE_TELEPHOTO, NATIVE_RECYCLER_SUBSAMPLING;

    companion object {
        fun defaultFor(mode: ReaderMode) = if (mode == ReaderMode.CONTINUOUS_TOP_TO_BOTTOM) {
            NATIVE_RECYCLER_SUBSAMPLING
        } else {
            COMPOSE_TELEPHOTO
        }
    }
}

internal data class Chapter(
    val id: String?,
    val title: String,
    val ep: Int,
    val group: Int? = null,
    val groupName: String? = null,
    val repeated: Boolean = false,
) {
    val readKey = ReadEpisodesCodec.position(ep, group)

    fun isRead(history: HistoryRecord) = history.isRead(id, ep, group, repeated)

    fun markRead(marks: Set<String>): Set<String> {
        val key = ReadEpisodesCodec.idKey(id, group.takeIf { repeated }) ?: return marks + readKey
        return marks - readKey + key
    }
}

// A single-volume download has no eid. Never use chapter 1 of an old grouped book in its place.
internal fun LocalComic.hasDownload(eid: String?): Boolean =
    if (eid.isNullOrEmpty()) chapters?.isEmpty != false else eid in downloadedChapters

/** Positions in a group and history are one-based. The source receives its own opaque id. */
internal class ReaderStateMachine(chapters: ComicChapters?) {
    val repeatedIds = chapters.repeatedChapterIds()
    val chapters = buildList {
        when (chapters) {
            is ComicChapters.Flat -> chapters.chapters.entries.forEachIndexed { i, (id, name) ->
                add(Chapter(id, name.ifBlank { id }, i + 1))
            }
            is ComicChapters.Grouped -> chapters.groups.entries.forEachIndexed { g, (label, items) ->
                items.entries.forEachIndexed { i, (id, name) ->
                    add(Chapter(id, name.ifBlank { id }, i + 1, g + 1, label, id in repeatedIds))
                }
            }
            null -> Unit
        }
        if (isEmpty()) add(Chapter(null, "全一话", 1))
    }

    fun byId(id: String, group: Int?): Chapter? =
        chapters.firstOrNull { it.id.orEmpty() == id && (!it.repeated || it.group == group) }

    fun resolve(ep: Int, group: Int?): Chapter {
        val index = ep.coerceAtLeast(1) - 1
        if (group == null) return chapters[index.coerceAtMost(chapters.lastIndex)]
        // Prefer group-local numbering. Older history can contain a flat position.
        return chapters.firstOrNull { it.group == group && it.ep == index + 1 }
            ?: chapters.getOrNull(index)?.takeIf { it.group == group }
            ?: chapters.lastOrNull { it.group == group } ?: chapters.first()
    }

    /** A missing shelf chapter must not donate its page number to a different download. */
    fun shelfTarget(saved: HistoryRecord?, local: LocalComic): Target {
        if (saved != null) {
            val id = saved.eid
            val chapter = when {
                !id.isNullOrBlank() -> byId(id, saved.chapterGroup)
                saved.chapterGroup == null -> chapters.getOrNull(saved.ep - 1)
                else -> chapters.firstOrNull { it.group == saved.chapterGroup && it.ep == saved.ep }
            }
            if (chapter != null && local.hasDownload(chapter.id)) return Target(chapter, saved.page)
        }
        return Target(checkNotNull(chapters.firstOrNull { local.hasDownload(it.id) }) { "没有已下载的章节" })
    }

    /** Only an explicit directory selection can cross into another chapter group. */
    fun adjacent(chapter: Chapter, delta: Int): Target? =
        chapters.getOrNull(chapters.indexOf(chapter) + delta)
            ?.takeIf { it.group == chapter.group }
            ?.let { Target(it, last = delta < 0) }

    data class Target(val chapter: Chapter, val page: Int = 1, val last: Boolean = false) {
        fun pageIn(count: Int): Int = if (last) count else page.coerceIn(1, count)
    }

    fun step(chapter: Chapter, page: Int, count: Int, delta: Int, auto: Boolean = false): Target? {
        if (page + delta in 1..count) return Target(chapter, page + delta)
        return if (auto) null else adjacent(chapter, delta)
    }

    companion object {
        const val PULL_PX = 160f
        const val HOLD_MS = 250L
        const val ZOOM = 1.75f

        /** -1 / +1 are page steps, zero toggles the controls. */
        fun tap(mode: ReaderMode, x: Float, y: Float, reverse: Boolean): Int {
            val fraction = if (mode.vertical) y else x
            val step = when {
                fraction < 0.3f -> -1
                fraction > 0.7f -> 1
                else -> 0
            }
            return if (mode.rtl xor reverse) -step else step
        }

        fun pullStep(px: Float, mode: ReaderMode): Int {
            val threshold = if (mode.isGallery) 36f else PULL_PX
            return when {
                px >= threshold -> 1
                px <= -threshold -> -1
                else -> 0
            }
        }

        fun preloadWindow(page: Int, count: Int, radius: Int = 4): Set<Int> = buildSet {
            for (offset in 1..radius.coerceIn(1, 16)) {
                if (page + offset <= count) add(page + offset)
                if (page > offset) add(page - offset)
            }
        }
    }
}
