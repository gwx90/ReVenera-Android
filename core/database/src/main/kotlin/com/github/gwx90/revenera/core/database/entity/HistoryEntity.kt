package com.github.gwx90.revenera.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import com.github.gwx90.revenera.core.model.ReaderRules

/**
 * Reading history, primary key (comic_id, source_key).
 *
 * Fixes the v1 defect where `id` alone was the primary key, so a Picacg comic
 * and a local comic with the same numeric id overwrote each other.
 *
 * Room cannot declare a DESC index in the annotation, so the index is created
 * ascending; SQLite scans it backwards for `ORDER BY updated_at DESC`.
 */
@Entity(
    tableName = "history",
    primaryKeys = ["comic_id", "source_key"],
    indices = [Index(value = ["updated_at"], name = "idx_history_updated_at")],
)
data class HistoryEntity(
    @ColumnInfo(name = "comic_id") val comicId: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "subtitle", defaultValue = "") val subtitle: String = "",
    @ColumnInfo(name = "cover") val cover: String,
    /** Epoch milliseconds. */
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    /** 1-based chapter index. */
    @ColumnInfo(name = "ep", defaultValue = "1") val ep: Int = 1,
    /** 1-based page index. */
    @ColumnInfo(name = "page", defaultValue = "1") val page: Int = 1,
    /** 1-based chapter group index, null for flat chapter lists. */
    @ColumnInfo(name = "chapter_group") val chapterGroup: Int? = null,
    /** Packed set: "1,2" or "1-2,1-3". */
    @ColumnInfo(name = "read_episodes", defaultValue = "") val readEpisodes: String = "",
    @ColumnInfo(name = "max_page") val maxPage: Int? = null,
    val eid: String? = null,
    @ColumnInfo(name = "group_name") val groupName: String? = null,
) {
    fun chapterKey(): String = chapterKey(ep, chapterGroup, eid, groupName)

    companion object {
        // Old rows may only have a group ordinal or an episode number.
        fun chapterKey(ep: Int, group: Int?, eid: String?, groupName: String?): String = when {
            eid.isNullOrEmpty() -> "ep:${group ?: 0}:$ep"
            groupName == null && group != null -> "group:$group:$eid"
            else -> ReaderRules.identity(groupName.orEmpty(), eid)
        }
    }

    fun chapter() = ChapterProgressEntity(
        comicId, sourceKey, chapterKey(), updatedAt, ep, page, chapterGroup, maxPage, eid, groupName,
    )
}

/**
 * Positions other than the current one. The history row remains the sole
 * source of book metadata, read marks and the current page, including on v3
 * upgrades. A chapter switch moves positions between the two tables.
 */
@Entity(
    tableName = "chapter_progress",
    primaryKeys = ["comic_id", "source_key", "chapter_key"],
    foreignKeys = [
        ForeignKey(
            entity = HistoryEntity::class,
            parentColumns = ["comic_id", "source_key"],
            childColumns = ["comic_id", "source_key"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ChapterProgressEntity(
    @ColumnInfo(name = "comic_id") val comicId: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "chapter_key") val chapterKey: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val ep: Int,
    val page: Int,
    @ColumnInfo(name = "chapter_group") val chapterGroup: Int?,
    @ColumnInfo(name = "max_page") val maxPage: Int?,
    val eid: String?,
    @ColumnInfo(name = "group_name") val groupName: String?,
) {
    fun withBook(book: HistoryEntity) = book.copy(
        updatedAt = updatedAt, ep = ep, page = page, chapterGroup = chapterGroup,
        maxPage = maxPage, eid = eid, groupName = groupName,
    )
}
