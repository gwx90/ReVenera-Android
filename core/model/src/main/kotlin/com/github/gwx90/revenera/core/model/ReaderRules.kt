package com.github.gwx90.revenera.core.model

import com.github.gwx90.revenera.core.rustbridge.ReaderChapter
import com.github.gwx90.revenera.core.rustbridge.ReaderMark
import com.github.gwx90.revenera.core.rustbridge.RuleChapter as NativeChapter
import com.github.gwx90.revenera.core.rustbridge.readerAdjacent
import com.github.gwx90.revenera.core.rustbridge.readerBookmark
import com.github.gwx90.revenera.core.rustbridge.readerCurrent
import com.github.gwx90.revenera.core.rustbridge.readerIdentity
import com.github.gwx90.revenera.core.rustbridge.readerIsRead
import com.github.gwx90.revenera.core.rustbridge.readerMarkId
import com.github.gwx90.revenera.core.rustbridge.readerMarkRead
import com.github.gwx90.revenera.core.rustbridge.readerPage
import com.github.gwx90.revenera.core.rustbridge.readerPageNumber
import com.github.gwx90.revenera.core.rustbridge.readerPreferences
import com.github.gwx90.revenera.core.rustbridge.readerRepeatedIds
import com.github.gwx90.revenera.core.rustbridge.readerScreen
import com.github.gwx90.revenera.core.rustbridge.readerScreenStart
import com.github.gwx90.revenera.core.rustbridge.readerShelf
import com.github.gwx90.revenera.core.rustbridge.readerSpread
import com.github.gwx90.revenera.core.rustbridge.readerStep
import com.github.gwx90.revenera.core.rustbridge.readerTarget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Room and scripts use one-based pages. The shared directory and viewport use zero-based indices. */
object ReaderRules {
    fun identity(first: String, second: String) = readerIdentity(first, second)

    fun portableChapter(chapters: List<Pair<String, String>>, key: String): Int? =
        readerTarget(chapters.map { (group, id) -> ReaderChapter(group, id, "") },
            listOf(ReaderMark(key, 0)), true, null).index.takeIf { it >= 0 }

    fun bookmark(ids: List<String>, saved: String) = readerBookmark(ids, saved)

    internal fun repeatedIds(ids: List<String>) = readerRepeatedIds(ids).toSet()

    fun current(record: HistoryRecord, chapter: RuleChapter, repeated: Boolean) =
        readerCurrent(NativeChapter(record.eid, record.ep, record.chapterGroup), chapter.native(), repeated)

    fun locate(directory: ComicChapters?, saved: HistoryRecord): RuleChapter? {
        val id = saved.eid?.takeIf { it.isNotBlank() } ?: return null
        if (saved.groupName != null) {
            val item = ProgressDirectory(directory).match(listOf(identity(saved.groupName, id))).single() ?: return null
            return RuleChapter(item.id, item.ep, item.group)
        }
        val entries = when (directory) {
            is ComicChapters.Flat -> directory.chapterIds.mapIndexed { i, eid -> RuleChapter(eid, i + 1, null) }
            is ComicChapters.Grouped -> directory.groups.values.flatMapIndexed { group, chapters ->
                chapters.keys.mapIndexed { i, eid -> RuleChapter(eid, i + 1, group + 1) }
            }
            null -> return null
        }
        return ContentRules.locateChapter(entries, id, saved.ep, saved.chapterGroup)?.let(entries::get)
    }

    internal fun markId(id: String?, group: Int?, name: String? = null) = readerMarkId(id, group, name)

    internal fun isRead(
        record: HistoryRecord, chapter: RuleChapter, repeated: Boolean, stableMark: Boolean, savedMark: Boolean,
    ): Boolean {
        val ordinal = ReadEpisodesCodec.position(chapter.ep, chapter.group)
        return readerIsRead(
            NativeChapter(record.eid, record.ep, record.chapterGroup), chapter.native(), repeated,
            stableMark, ordinal in record.readEpisodes, savedMark,
        )
    }

    fun markRead(
        marks: Set<String>, chapter: RuleChapter, repeated: Boolean, preserveOnly: Boolean = false, name: String? = null,
    ): Set<String> = readerMarkRead(marks.toList(), chapter.native(), repeated, preserveOnly, name).toSet()

    private fun RuleChapter.native() = NativeChapter(id, ep, group)

    data class ShelfPosition(val index: Int, val page: Int)

    fun shelf(chapters: List<RuleChapter>, downloaded: List<Boolean>, saved: HistoryRecord?): ShelfPosition? =
        readerShelf(chapters.map { it.native() }, downloaded, saved?.let {
            NativeChapter(it.eid, it.ep, it.chapterGroup)
        }, saved?.page ?: 1)?.let { ShelfPosition(it.index, oneBased(it.page)) }

    fun adjacent(groups: List<Int?>, index: Int, delta: Int) = readerAdjacent(groups, index, delta)

    private fun zeroBased(page: Int) = readerPageNumber(page, true, false)
    private fun oneBased(index: Int) = readerPageNumber(index, false, true)

    fun pageIn(page: Int, count: Int) = oneBased(readerPage(zeroBased(page), count))

    /** A result outside 1..count requests a manual chapter change. */
    fun step(page: Int, count: Int, delta: Int, automatic: Boolean): Int? =
        readerStep(zeroBased(page), count, delta, automatic, true, true)?.let { it + 1 }

    fun screenFor(page: Int, columns: Int, single: Boolean) =
        oneBased(readerScreen(zeroBased(page), columns, single))

    fun images(screen: Int, count: Int, columns: Int, single: Boolean): IntRange {
        val start = readerScreenStart(zeroBased(screen), columns, single)
        val row = readerSpread(start, count, emptyList(), columns, single)
        return oneBased(row.first)..(row.first + row.count)
    }

    fun preference(global: JsonElement, device: JsonElement?, book: JsonElement?): JsonElement {
        if (device == null && book == null) return global
        val value = readerPreferences(listOf(global.toString()), listOf(device?.toString()), listOf(book?.toString()))
        return Json.parseToJsonElement(checkNotNull(value.single()))
    }
}
