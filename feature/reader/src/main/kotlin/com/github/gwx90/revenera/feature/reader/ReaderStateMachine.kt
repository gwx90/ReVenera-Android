package com.github.gwx90.revenera.feature.reader

import com.github.gwx90.revenera.core.model.ReaderRules
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ContentRules
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.LocalComic
import com.github.gwx90.revenera.core.model.ProgressDirectory
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.core.model.RuleChapter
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

    fun isRead(history: HistoryRecord) = history.isRead(id, ep, group, repeated, groupName)

    fun markRead(marks: Set<String>): Set<String> =
        ReaderRules.markRead(marks, RuleChapter(id, ep, group), repeated, name = groupName)
}

// A single-volume download has no eid. Never use chapter 1 of an old grouped book in its place.
internal fun LocalComic.hasDownload(eid: String?): Boolean =
    if (eid.isNullOrEmpty()) chapters?.isEmpty != false else eid in downloadedChapters

// Old archives index bytes by ID alone. A known different volume cannot
// satisfy the request, and two volumes on disk cannot share a single slot.
internal fun LocalComic.hasDownload(chapter: Chapter): Boolean {
    if (!hasDownload(chapter.id)) return false
    val id = chapter.id ?: return true
    val label = chapter.groupName ?: return true
    val groups = (chapters as? ComicChapters.Grouped)?.groups ?: return !chapter.repeated
    return groups.entries.singleOrNull { id in it.value }?.key == label
}

/** Positions in a group and history are one-based. The source receives its own opaque id. */
internal class ReaderStateMachine(chapters: ComicChapters?) {
    private val sourceOrder = chapters
    val progress by lazy { ProgressDirectory(sourceOrder) }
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

    private val directory = this.chapters.map { RuleChapter(it.id, it.ep, it.group) }

    fun byId(id: String, group: Int?, name: String? = null): Chapter? {
        val volume = if (name == null) group else
            progress.match(listOf(ReaderRules.identity(name, id))).single()?.group ?: return null
        return ContentRules.locateChapter(directory, id, 1, volume)?.let(chapters::get)
    }

    fun resolve(ep: Int, group: Int?): Chapter {
        val index = ContentRules.locateChapter(directory, null, ep, group)
        return chapters[checkNotNull(index)]
    }

    /** A missing shelf chapter must not donate its page number to a different download. */
    fun shelfTarget(saved: HistoryRecord?, local: LocalComic): Target {
        val current = if (saved?.groupName == null) saved else {
            ReaderRules.locate(sourceOrder, saved)?.let { saved.copy(chapterGroup = it.group, ep = it.ep) }
        }
        val point = checkNotNull(ReaderRules.shelf(directory, chapters.map { local.hasDownload(it) }, current)) {
            "没有已下载的章节"
        }
        return Target(chapters[point.index], point.page)
    }

    private val groups = this.chapters.map { it.group }

    /** Only an explicit directory selection can cross into another chapter group. */
    fun adjacent(chapter: Chapter, delta: Int): Target? =
        ReaderRules.adjacent(groups, chapters.indexOf(chapter), delta)?.let { Target(chapters[it], last = delta < 0) }

    data class Target(val chapter: Chapter, val page: Int = 1, val last: Boolean = false) {
        fun pageIn(count: Int): Int = if (last) count else ReaderRules.pageIn(page, count)
    }

    fun step(chapter: Chapter, page: Int, count: Int, delta: Int, auto: Boolean = false): Target? {
        val next = ReaderRules.step(page, count, delta, auto) ?: return null
        return when {
            next == 0 -> adjacent(chapter, -1)
            next > count -> adjacent(chapter, 1)
            else -> Target(chapter, next)
        }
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
