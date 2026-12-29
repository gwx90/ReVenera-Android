package com.github.gwx90.revenera.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Comic level row of the image favorites feature. */
@Entity(
    tableName = "image_favorite_comics",
    primaryKeys = ["comic_id", "source_key"],
)
data class ImageFavoriteComicEntity(
    @ColumnInfo(name = "comic_id") val comicId: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "subtitle", defaultValue = "") val subtitle: String = "",
    @ColumnInfo(name = "author", defaultValue = "") val author: String = "",
    @ColumnInfo(name = "tags_json", defaultValue = "[]") val tagsJson: String = "[]",
    @ColumnInfo(name = "translated_tags_json", defaultValue = "[]")
    val translatedTagsJson: String = "[]",
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "max_page", defaultValue = "0") val maxPage: Int = 0,
    @ColumnInfo(name = "other_json", defaultValue = "{}") val otherJson: String = "{}",
)

/** One favorited image; deleting the comic row cascades here. */
@Entity(
    tableName = "image_favorite_items",
    primaryKeys = ["comic_id", "source_key", "eid", "ep", "page"],
    foreignKeys = [
        ForeignKey(
            entity = ImageFavoriteComicEntity::class,
            parentColumns = ["comic_id", "source_key"],
            childColumns = ["comic_id", "source_key"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["comic_id", "source_key"], name = "idx_image_fav_items_comic")],
)
data class ImageFavoriteItemEntity(
    @ColumnInfo(name = "comic_id") val comicId: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "eid") val eid: String,
    @ColumnInfo(name = "ep") val ep: Int,
    @ColumnInfo(name = "ep_name") val epName: String,
    @ColumnInfo(name = "ep_max_page", defaultValue = "0") val epMaxPage: Int = 0,
    @ColumnInfo(name = "page") val page: Int,
    @ColumnInfo(name = "image_key") val imageKey: String,
    @ColumnInfo(name = "is_auto_favorite", defaultValue = "0") val isAutoFavorite: Boolean = false,
)
