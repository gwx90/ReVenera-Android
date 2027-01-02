package com.github.gwx90.revenera.core.model

import com.github.gwx90.revenera.core.rustbridge.ReaderChapter
import com.github.gwx90.revenera.core.rustbridge.readerChapterMarks
import com.github.gwx90.revenera.core.rustbridge.readerPositions

/** Source order only. Display sorting and the disk order of downloads are unrelated. */
class ProgressDirectory(chapters: ComicChapters?) {
    data class Item(val id: String?, val ep: Int, val group: Int?, val name: String?)

    val items = buildList {
        when (chapters) {
            is ComicChapters.Grouped -> chapters.groups.entries.forEachIndexed { g, (name, ids) ->
                ids.keys.forEachIndexed { i, id -> add(Item(id, i + 1, g + 1, name)) }
            }
            is ComicChapters.Flat -> chapters.chapters.keys.forEachIndexed { i, id -> add(Item(id, i + 1, null, null)) }
            null -> Unit
        }
        if (isEmpty()) add(Item(null, 1, null, null))
    }

    private val directory = items.map {
        // A v3 ID with a known group ordinal is stronger than a bare ID.
        val legacy = it.group?.let { group -> "group:$group:${it.id}" }.orEmpty()
        ReaderChapter(it.name.orEmpty(), it.id.orEmpty(), legacy)
    }

    fun match(keys: List<String>, complete: Boolean = true): List<Item?> =
        readerPositions(directory, keys, complete).map(items::getOrNull)

    fun preferred(keys: List<String>, complete: Boolean): Map<Item, Int> {
        val marks = readerChapterMarks(directory, keys, complete)
        return buildMap {
            marks.forEachIndexed { i, mark -> if (mark >= 0) put(items[i], mark) }
        }
    }

    private val legacyGroups = directory.mapTo(hashSetOf()) { it.legacy }

    private fun key(record: HistoryRecord): String {
        if (record.eid.isNullOrBlank()) {
            val chapter = if (record.chapterGroup == null) items.getOrNull(record.ep - 1)
                else items.find { it.group == record.chapterGroup && it.ep == record.ep }
            return chapter?.let { ReaderRules.identity(it.name.orEmpty(), it.id.orEmpty()) }.orEmpty()
        }
        if (record.groupName == null && record.chapterGroup != null) {
            val key = "group:${record.chapterGroup}:${record.eid}"
            if (key in legacyGroups) return key
        }
        return ReaderRules.identity(record.groupName.orEmpty(), record.eid)
    }

    fun savedPages(positions: List<HistoryRecord>, complete: Boolean = true): Map<Pair<Int?, Int>, Int> {
        val keys = positions.map {
            if (positions.size > 1 && it.eid == null && it.ep == 1 && it.page == 1) "" else key(it)
        }
        val marks = readerChapterMarks(directory, keys, complete)
        return buildMap {
            items.forEachIndexed { index, item ->
                positions.getOrNull(marks[index])?.let { put(item.group to item.ep, it.page) }
            }
        }
    }
}
