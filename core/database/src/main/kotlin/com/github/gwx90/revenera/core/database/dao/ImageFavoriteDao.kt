package com.github.gwx90.revenera.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteComicEntity
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteItemEntity
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import kotlinx.coroutines.flow.Flow

// Older backups can contain several flat positions for one chapter after a reorder.
private const val PAGE_GROUP = " GROUP BY comic_id, source_key, eid, CASE WHEN TRIM(eid) = '' THEN ep END, page"

@Dao
interface ImageFavoriteDao {

    @Query("SELECT * FROM image_favorite_comics ORDER BY updated_at DESC")
    fun observeComics(): Flow<List<ImageFavoriteComicEntity>>

    @Query("SELECT * FROM image_favorite_comics WHERE comic_id = :comicId AND source_key = :sourceKey")
    suspend fun findComic(comicId: String, sourceKey: String): ImageFavoriteComicEntity?

    @Query(
        "SELECT * FROM image_favorite_items WHERE comic_id = :comicId AND source_key = :sourceKey " +
            "ORDER BY ep ASC, eid ASC, page ASC",
    )
    fun observeItems(comicId: String, sourceKey: String): Flow<List<ImageFavoriteItemEntity>>

    @Query("SELECT * FROM image_favorite_items ORDER BY comic_id ASC, ep ASC, page ASC")
    suspend fun allItems(): List<ImageFavoriteItemEntity>

    @Query("SELECT COUNT(*) FROM (SELECT 1 FROM image_favorite_items" + PAGE_GROUP + ")")
    fun observeCount(): Flow<Int>

    @Query(
        "SELECT COUNT(*) FROM (SELECT 1 FROM image_favorite_items WHERE comic_id = :comicId " +
            "AND source_key = :sourceKey" + PAGE_GROUP + ")",
    )
    fun observeItemCount(comicId: String, sourceKey: String): Flow<Int>

    @Upsert
    suspend fun upsertComic(entity: ImageFavoriteComicEntity)

    @Upsert
    suspend fun upsertItem(entity: ImageFavoriteItemEntity)

    @Upsert
    suspend fun upsertItems(entities: List<ImageFavoriteItemEntity>)

    @Query(
        "DELETE FROM image_favorite_items WHERE comic_id = :comicId AND source_key = :sourceKey " +
            "AND eid = :eid AND page = :page",
    )
    suspend fun deleteItem(comicId: String, sourceKey: String, eid: String, page: Int): Int

    /** Deletes the comic row; the item rows follow through ON DELETE CASCADE. */
    @Query("DELETE FROM image_favorite_comics WHERE comic_id = :comicId AND source_key = :sourceKey")
    suspend fun deleteComic(comicId: String, sourceKey: String): Int

    @Query("SELECT * FROM image_favorite_items ORDER BY ep, eid, page")
    fun observeAllItems(): Flow<List<ImageFavoriteItemEntity>>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM image_favorite_items WHERE comic_id = :id AND source_key = :source " +
            "AND eid = :eid AND page = 1)",
    )
    suspend fun hasCover(id: String, source: String, eid: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCover(item: ImageFavoriteItemEntity): Long

    @Transaction
    suspend fun addPage(
        comic: ImageFavoriteComicEntity, item: ImageFavoriteItemEntity, cover: ImageFavoriteItemEntity?,
    ): Boolean {
        // An offline reader can add a page without the source's full comic metadata.
        val previous = findComic(comic.comicId, comic.sourceKey)?.toModel()
        val merged = if (previous == null) comic else with(comic.toModel()) {
            copy(
                title = title.ifBlank { previous.title },
                subtitle = subtitle.ifBlank { previous.subtitle },
                author = author.ifBlank { previous.author },
                tags = tags.takeIf { it.any(String::isNotBlank) } ?: previous.tags,
                translatedTags = translatedTags.takeIf { it.any(String::isNotBlank) } ?: previous.translatedTags,
                maxPage = maxPage.takeIf { it > 0 } ?: previous.maxPage,
                other = previous.other + other,
            ).toEntity()
        }
        upsertComic(merged)
        val addedCover = cover != null &&
            (cover.eid.isBlank() || !hasCover(cover.comicId, cover.sourceKey, cover.eid)) &&
            insertCover(cover) != -1L
        if (item.eid.isNotBlank()) deleteItem(item.comicId, item.sourceKey, item.eid, item.page)
        upsertItem(item)
        return addedCover
    }

    @Query(
        "DELETE FROM image_favorite_items WHERE comic_id = :id AND source_key = :source " +
            "AND eid = :eid AND ep = :ep AND page = :page AND image_key = :image " +
            "AND ep_name = :name AND ep_max_page = :total AND is_auto_favorite = :auto",
    )
    suspend fun deleteSnapshot(
        id: String, source: String, eid: String, ep: Int, page: Int,
        image: String, name: String, total: Int, auto: Boolean,
    ): Int

    @Query(
        "DELETE FROM image_favorite_comics WHERE comic_id = :id AND source_key = :source AND NOT EXISTS " +
            "(SELECT 1 FROM image_favorite_items WHERE comic_id = :id AND source_key = :source)",
    )
    suspend fun pruneEmptyComic(id: String, source: String)

    @Transaction
    suspend fun removePages(items: List<ImageFavoriteItemEntity>) {
        for (item in items) with(item) {
            val deleted = deleteSnapshot(comicId, sourceKey, eid, ep, page, imageKey, epName, epMaxPage, isAutoFavorite)
            // Only clear old positions if the staged snapshot still matches.
            if (deleted > 0 && eid.isNotBlank()) deleteItem(comicId, sourceKey, eid, page)
        }
        items.map { it.comicId to it.sourceKey }.distinct().forEach { (id, source) ->
            pruneEmptyComic(id, source)
        }
    }

    @Query("DELETE FROM image_favorite_items")
    suspend fun clearItems(): Int
}
