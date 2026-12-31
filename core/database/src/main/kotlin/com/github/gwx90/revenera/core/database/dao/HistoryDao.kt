package com.github.gwx90.revenera.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import kotlinx.coroutines.flow.Flow

@Dao
abstract class HistoryDao {

    @Query("SELECT * FROM history ORDER BY updated_at DESC")
    abstract fun observeAll(): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM history ORDER BY updated_at DESC LIMIT :limit")
    abstract fun observeRecent(limit: Int): Flow<List<HistoryEntity>>

    @Query("SELECT COUNT(*) FROM history")
    abstract fun observeCount(): Flow<Int>

    @Query("SELECT * FROM history WHERE comic_id = :comicId AND source_key = :sourceKey")
    abstract suspend fun find(comicId: String, sourceKey: String): HistoryEntity?

    /** Single-row stream so a page flip never re-reads the whole history table. */
    @Query("SELECT * FROM history WHERE comic_id = :comicId AND source_key = :sourceKey")
    abstract fun observeOne(comicId: String, sourceKey: String): Flow<HistoryEntity?>

    @Upsert
    abstract suspend fun upsert(entity: HistoryEntity)

    /** Commit a reader entry and the corresponding folder order together, never on page turns. */
    @Transaction
    open suspend fun recordVisit(entity: HistoryEntity, move: MoveFavoriteAfterRead) {
        upsert(entity)
        if (move != MoveFavoriteAfterRead.NONE) {
            moveFavorite(entity.comicId, entity.sourceKey, move == MoveFavoriteAfterRead.START)
        }
    }

    // Each folder has its own order. Skip singletons and books already alone at the requested edge.
    @Query("""
        UPDATE favorite_items SET display_order = CASE WHEN :toStart THEN
            (SELECT MIN(f.display_order) - 1 FROM favorite_items f WHERE f.folder_name = favorite_items.folder_name)
        ELSE
            (SELECT MAX(f.display_order) + 1 FROM favorite_items f WHERE f.folder_name = favorite_items.folder_name)
        END
        WHERE comic_id = :comicId AND source_key = :sourceKey AND EXISTS (
            SELECT 1 FROM favorite_items f
            WHERE f.folder_name = favorite_items.folder_name AND f.rowid != favorite_items.rowid
              AND CASE WHEN :toStart THEN f.display_order <= favorite_items.display_order
                       ELSE f.display_order >= favorite_items.display_order END
        )
    """)
    internal abstract suspend fun moveFavorite(comicId: String, sourceKey: String, toStart: Boolean)

    @Upsert
    abstract suspend fun upsertAll(entities: List<HistoryEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIfAbsent(entity: HistoryEntity): Long

    @Query(
        "UPDATE history SET eid = :eid, ep = :ep, page = :page, chapter_group = :chapterGroup, " +
            "read_episodes = :readEpisodes, updated_at = :updatedAt " +
            "WHERE comic_id = :comicId AND source_key = :sourceKey",
    )
    abstract suspend fun updateProgressRow(
        comicId: String,
        sourceKey: String,
        ep: Int,
        page: Int,
        chapterGroup: Int?,
        readEpisodes: String,
        updatedAt: Long,
        eid: String? = null,
    ): Int

    /**
     * Single-row progress write on the hot path. When the row is missing (a
     * resume from a deep link before the details page recorded a visit) a
     * placeholder is inserted so progress is never lost; [upsert] backfills the
     * metadata on the next visit.
     */
    @Transaction
    open suspend fun writeProgress(
        comicId: String,
        sourceKey: String,
        ep: Int,
        page: Int,
        chapterGroup: Int?,
        readEpisodes: String,
        updatedAt: Long,
        eid: String?,
    ) {
        val updated = updateProgressRow(
            comicId = comicId,
            sourceKey = sourceKey,
            ep = ep,
            page = page,
            chapterGroup = chapterGroup,
            readEpisodes = readEpisodes,
            updatedAt = updatedAt,
            eid = eid,
        )
        if (updated == 0) {
            insertIfAbsent(
                HistoryEntity(
                    comicId = comicId,
                    sourceKey = sourceKey,
                    title = "",
                    cover = "",
                    updatedAt = updatedAt,
                    ep = ep,
                    page = page,
                    chapterGroup = chapterGroup,
                    readEpisodes = readEpisodes,
                    eid = eid,
                ),
            )
        }
    }

    @Query(
        "UPDATE history SET title = :title, subtitle = :subtitle, cover = :cover, " +
            "updated_at = :updatedAt, max_page = COALESCE(max_page, :maxPage), " +
            "chapter_group = COALESCE(chapter_group, :defaultChapterGroup) " +
            "WHERE comic_id = :comicId AND source_key = :sourceKey",
    )
    abstract suspend fun updateMetadata(
        comicId: String,
        sourceKey: String,
        title: String,
        subtitle: String,
        cover: String,
        updatedAt: Long,
        defaultChapterGroup: Int?,
        maxPage: Int?,
    ): Int

    /**
     * Records a details-page visit without touching the reading position.
     *
     * The progress columns (eid, ep, page, chapter_group, read_episodes, max_page) are
     * preserved. A known max_page always wins because the reader owns it: the
     * details page only fills a NULL, and chapter_group is likewise only
     * backfilled when it was null. A missing row is created at (1, 1, group).
     */
    @Transaction
    open suspend fun recordMetadataVisit(
        comicId: String,
        sourceKey: String,
        title: String,
        cover: String,
        subtitle: String,
        updatedAt: Long,
        defaultChapterGroup: Int?,
        maxPage: Int?,
    ) {
        val updated = updateMetadata(
            comicId = comicId,
            sourceKey = sourceKey,
            title = title,
            subtitle = subtitle,
            cover = cover,
            updatedAt = updatedAt,
            defaultChapterGroup = defaultChapterGroup,
            maxPage = maxPage,
        )
        if (updated == 0) {
            insertIfAbsent(
                HistoryEntity(
                    comicId = comicId,
                    sourceKey = sourceKey,
                    title = title,
                    subtitle = subtitle,
                    cover = cover,
                    updatedAt = updatedAt,
                    ep = 1,
                    page = 1,
                    chapterGroup = defaultChapterGroup,
                    maxPage = maxPage,
                ),
            )
        }
    }

    @Query("UPDATE history SET read_episodes = :readEpisodes WHERE comic_id = :comicId AND source_key = :sourceKey")
    abstract suspend fun updateReadEpisodes(comicId: String, sourceKey: String, readEpisodes: String)

    @Query("DELETE FROM history WHERE comic_id = :comicId AND source_key = :sourceKey")
    abstract suspend fun delete(comicId: String, sourceKey: String): Int

    @Query(
        "UPDATE history SET title = :title, subtitle = :subtitle, cover = :cover " +
            "WHERE comic_id = :comicId AND source_key = :sourceKey",
    )
    abstract suspend fun refreshInfo(
        comicId: String, sourceKey: String, title: String, subtitle: String, cover: String,
    ): Int

    @Query(
        "SELECT * FROM history h WHERE NOT EXISTS (SELECT 1 FROM favorite_items f " +
            "WHERE f.comic_id = h.comic_id AND f.source_key = h.source_key)",
    )
    abstract suspend fun unfavorited(): List<HistoryEntity>

    @Query(
        "DELETE FROM history WHERE comic_id = :comicId AND source_key = :sourceKey " +
            "AND updated_at = :timestamp AND (:onlyUnfavorited = 0 OR NOT EXISTS " +
            "(SELECT 1 FROM favorite_items WHERE comic_id = :comicId AND source_key = :sourceKey))",
    )
    abstract suspend fun deleteUnchanged(
        comicId: String, sourceKey: String, timestamp: Long, onlyUnfavorited: Boolean,
    )

    @Transaction
    open suspend fun deleteSnapshot(rows: List<HistoryRecord>, onlyUnfavorited: Boolean) {
        rows.forEach { deleteUnchanged(it.comicId, it.sourceKey, it.updatedAtEpochMs, onlyUnfavorited) }
    }

    @Query("DELETE FROM history")
    abstract suspend fun clear(): Int

    @Query("SELECT COUNT(*) FROM history")
    abstract suspend fun count(): Int
}
