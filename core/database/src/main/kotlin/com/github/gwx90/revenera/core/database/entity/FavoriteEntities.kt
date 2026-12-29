package com.github.gwx90.revenera.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Local favorite folder, replacing the v1 per-folder dynamic tables. */
@Entity(tableName = "favorite_folders", primaryKeys = ["folder_name"])
data class FavoriteFolderEntity(
    @ColumnInfo(name = "folder_name") val folderName: String,
    @ColumnInfo(name = "order_value", defaultValue = "0") val orderValue: Int = 0,
    @ColumnInfo(name = "sync_source_key") val syncSourceKey: String? = null,
    @ColumnInfo(name = "sync_source_folder") val syncSourceFolder: String? = null,
)

/**
 * Favorite entry inside a folder, including the four follow-update columns that
 * v1 appended with dynamic `ALTER TABLE` statements.
 */
@Entity(
    tableName = "favorite_items",
    primaryKeys = ["folder_name", "comic_id", "source_key"],
    foreignKeys = [
        ForeignKey(
            entity = FavoriteFolderEntity::class,
            parentColumns = ["folder_name"],
            childColumns = ["folder_name"],
            onUpdate = ForeignKey.CASCADE,
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["folder_name", "display_order"], name = "idx_fav_folder_order"),
        Index(value = ["comic_id", "source_key"], name = "idx_fav_comic_lookup"),
    ],
)
data class FavoriteItemEntity(
    @ColumnInfo(name = "folder_name") val folderName: String,
    @ColumnInfo(name = "comic_id") val comicId: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "author", defaultValue = "") val author: String = "",
    @ColumnInfo(name = "tags_json", defaultValue = "[]") val tagsJson: String = "[]",
    @ColumnInfo(name = "translated_tags_json", defaultValue = "[]") val translatedTagsJson: String = "[]",
    @ColumnInfo(name = "cover_path") val coverPath: String,
    /** "YYYY-MM-DD HH:MM:SS". */
    @ColumnInfo(name = "added_time") val addedTime: String,
    @ColumnInfo(name = "display_order", defaultValue = "0") val displayOrder: Int = 0,
    /** Last chapter update time, "YYYY-M-D" or "YYYY-MM-DD". */
    @ColumnInfo(name = "last_update_time") val lastUpdateTime: String? = null,
    @ColumnInfo(name = "has_new_update", defaultValue = "0") val hasNewUpdate: Boolean = false,
    /** Epoch milliseconds. */
    @ColumnInfo(name = "last_check_time") val lastCheckTime: Long? = null,
    /** Epoch seconds reported by the follow server. */
    @ColumnInfo(name = "last_remote_update") val lastRemoteUpdate: Long? = null,
)
