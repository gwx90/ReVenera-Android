package com.github.gwx90.revenera.core.model

/**
 * Reading history row, mirrors `History` with the cross-source fix:
 * identity is (comicId, sourceKey), never the numeric ComicType hash.
 *
 * [ep], [page] and [chapterGroup] are 1-based, matching source scripts.
 */
data class HistoryRecord(
    val comicId: String,
    val title: String,
    val cover: String,
    val updatedAtEpochMs: Long,
    val sourceKey: String = SourceKeys.LOCAL,
    val subtitle: String = "",
    val ep: Int = 1,
    val page: Int = 1,
    val chapterGroup: Int? = null,
    val readEpisodes: Set<String> = emptySet(),
    val maxPage: Int? = null,
    /** Stable source chapter ID. Legacy positions and single volumes have no ID. */
    val eid: String? = null,
    /** Stable source volume name. Older records only carry the ordinal. */
    val groupName: String? = null,
) {
    val isLocal: Boolean get() = sourceKey == SourceKeys.LOCAL

    private val currentPosition get() = ReadEpisodesCodec.position(ep, chapterGroup)

    /** Only the saved position has a known ID in an ordinal-only history row. */
    fun isRead(id: String?, episode: Int, group: Int?, repeated: Boolean): Boolean {
        val key = ReadEpisodesCodec.idKey(id, group.takeIf { repeated })
        return ReaderRules.isRead(this, RuleChapter(id, episode, group), repeated,
            key != null && key in readEpisodes, currentPosition in readEpisodes)
    }

    fun isRead(id: String?, episode: Int, group: Int?, repeated: Boolean, name: String?): Boolean =
        name != null && ReaderRules.markId(id, null, name)?.let(readEpisodes::contains) == true ||
            isRead(id, episode, group, repeated)

    /** Preserve the known legacy mark before opening another chapter overwrites eid. */
    fun readMarks(repeatedIds: Set<String>): Set<String> =
        ReaderRules.markRead(readEpisodes, RuleChapter(eid, ep, chapterGroup), eid in repeatedIds,
            preserveOnly = true, name = groupName)
}

/**
 * IDs are unique within a group. Only repeated IDs need group qualification,
 * so globally unique IDs can follow chapters across group reordering.
 */
fun ComicChapters?.repeatedChapterIds(): Set<String> =
    if (this is ComicChapters.Grouped) ReaderRules.repeatedIds(chapterIds)
    else emptySet()

/**
 * Codec for the packed `read_episodes` column ("1,2,10" / "1-2,1-3").
 *
 * Values are 1-based. Ordering is numeric aware so "10" sorts after "2", which
 * plain string sorting gets wrong.
 */
object ReadEpisodesCodec {
    fun position(ep: Int, group: Int?) = if (group == null) "$ep" else "$group-$ep"

    // Opaque IDs may contain commas, whitespace or look like legacy positions.
    fun idKey(id: String?, duplicateGroup: Int? = null): String? = ReaderRules.markId(id, duplicateGroup)

    private val EPISODE_ORDER: Comparator<String> = Comparator { a, b ->
        val left = a.split('-')
        val right = b.split('-')
        for (i in 0 until minOf(left.size, right.size)) {
            val cmp = (left[i].toIntOrNull() ?: Int.MAX_VALUE)
                .compareTo(right[i].toIntOrNull() ?: Int.MAX_VALUE)
            if (cmp != 0) return@Comparator cmp
        }
        left.size.compareTo(right.size)
    }

    fun encode(episodes: Set<String>): String =
        episodes.filter { it.isNotBlank() }.sortedWith(EPISODE_ORDER).joinToString(",")

    fun decode(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        val result = LinkedHashSet<String>()
        raw.split(',').forEach { token ->
            val trimmed = token.trim()
            if (trimmed.isNotEmpty()) result.add(trimmed)
        }
        return result
    }

    fun sort(episodes: Set<String>): List<String> = episodes.sortedWith(EPISODE_ORDER)
}
