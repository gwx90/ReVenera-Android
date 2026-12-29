package com.github.gwx90.revenera.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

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
)
