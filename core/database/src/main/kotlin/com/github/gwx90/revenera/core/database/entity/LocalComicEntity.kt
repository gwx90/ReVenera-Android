package com.github.gwx90.revenera.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/** Local comic metadata, mirrors the old `local.db -> comics` table. */
@Entity(tableName = "local_comics", primaryKeys = ["comic_id", "source_key"])
data class LocalComicEntity(
    @ColumnInfo(name = "comic_id") val comicId: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "subtitle", defaultValue = "") val subtitle: String = "",
    @ColumnInfo(name = "tags_json", defaultValue = "[]") val tagsJson: String = "[]",
    /** Relative to the local manager base dir, or an absolute path / SAF tree URI. */
    @ColumnInfo(name = "directory") val directory: String,
    /** Nullable JSON: flat map or grouped map. */
    @ColumnInfo(name = "chapters_json") val chaptersJson: String? = null,
    /** File name relative to the base dir. */
    @ColumnInfo(name = "cover") val cover: String,
    @ColumnInfo(name = "downloaded_chapters_json", defaultValue = "[]")
    val downloadedChaptersJson: String = "[]",
    @ColumnInfo(name = "created_at") val createdAt: Long,
)
