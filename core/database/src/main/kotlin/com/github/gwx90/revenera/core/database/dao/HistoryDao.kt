package com.github.gwx90.revenera.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.github.gwx90.revenera.core.database.entity.ChapterProgressEntity
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import com.github.gwx90.revenera.core.rustbridge.readerMergeRead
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
    internal abstract suspend fun saveBook(entity: HistoryEntity)

    @Upsert
    abstract suspend fun saveChapter(entity: ChapterProgressEntity)

    @Query("SELECT * FROM chapter_progress WHERE comic_id = :comicId AND source_key = :sourceKey ORDER BY updated_at DESC")
    abstract suspend fun chapters(comicId: String, sourceKey: String): List<ChapterProgressEntity>

    @Query("SELECT * FROM chapter_progress WHERE source_key != 'local' ORDER BY updated_at DESC")
    abstract suspend fun onlineChapters(): List<ChapterProgressEntity>

    @Query("DELETE FROM chapter_progress WHERE comic_id = :comicId AND source_key = :sourceKey AND chapter_key = :key")
    abstract suspend fun removeChapter(comicId: String, sourceKey: String, key: String)

    @Transaction
    open suspend fun upsert(entity: HistoryEntity) {
        val old = find(entity.comicId, entity.sourceKey)
        if (old != null) {
            val key = entity.chapterKey()
            if (old.chapterKey() != key) {
                // A details-only visit is not a saved position. When a legacy
                // position acquires an ID it must not also survive as a sibling.
                val started = old.eid != null || old.ep > 1 || old.page > 1
                val resolved = old.groupName == null && old.chapterGroup == entity.chapterGroup &&
                    (if (old.eid == null) old.ep == entity.ep else old.eid == entity.eid)
                if (started && !resolved) saveChapter(old.chapter())
                removeChapter(entity.comicId, entity.sourceKey, key)
            }
        }
        saveBook(entity)
    }

    @Transaction
    open suspend fun positions(comicId: String, sourceKey: String): List<HistoryEntity> {
        val current = find(comicId, sourceKey) ?: return emptyList()
        return listOf(current) + chapters(comicId, sourceKey).map { it.withBook(current) }
    }

    /** Imported order is newest first. Resolving a delayed import may fill
     * gaps, but cannot roll back a more recent read in the same chapter. */
    @Transaction
    open suspend fun mergePositions(rows: List<HistoryEntity>, replaceCurrent: Boolean) {
        val first = rows.firstOrNull() ?: return
        val old = find(first.comicId, first.sourceKey)
        // When the newest digest is missing, its matched siblings can still
        // be selected. Do not promote a sibling to the resume position.
        val current = if (replaceCurrent) first else old ?: first.copy(
            eid = null, ep = 1, page = 1, chapterGroup = null, groupName = null, maxPage = null,
        )
        val marks = readerMergeRead(
            ReadEpisodesCodec.decode(old?.readEpisodes).toList(),
            rows.flatMap { ReadEpisodesCodec.decode(it.readEpisodes) },
        )
        upsert(current.copy(readEpisodes = ReadEpisodesCodec.encode(marks.toSet())))
        val existing = if (replaceCurrent) emptyMap() else
            chapters(first.comicId, first.sourceKey).associate { it.chapterKey to it.updatedAt }
        val active = current.chapterKey()
        for (entry in rows) {
            val chapter = entry.chapter()
            if (chapter.chapterKey != active && (existing[chapter.chapterKey] ?: Long.MIN_VALUE) <= chapter.updatedAt) {
                saveChapter(chapter)
            }
        }
    }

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

    @Transaction
    open suspend fun upsertAll(entities: List<HistoryEntity>) = entities.forEach { upsert(it) }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIfAbsent(entity: HistoryEntity): Long

    // A page event for a departed chapter must never resurrect a deleted book
    // or overwrite an entry restored by another window.
    @Query("""
        UPDATE history SET page = :page, updated_at = :updatedAt
        WHERE comic_id = :comicId AND source_key = :sourceKey AND eid IS :eid
          AND ep = :ep AND chapter_group IS :chapterGroup AND group_name IS :groupName
    """)
    abstract suspend fun turnPage(
        comicId: String, sourceKey: String, eid: String?, ep: Int, chapterGroup: Int?, groupName: String?,
        page: Int, updatedAt: Long,
    ): Int

    /** Legacy progress writes can arrive without a preceding reader visit. */
    @Transaction
    open suspend fun writeProgress(
        comicId: String, sourceKey: String, ep: Int, page: Int, chapterGroup: Int?,
        readEpisodes: String, updatedAt: Long, eid: String? = null,
    ) {
        val old = find(comicId, sourceKey)
        val book = old ?: HistoryEntity(comicId, sourceKey, "", cover = "", updatedAt = updatedAt)
        upsert(book.copy(
            ep = ep, page = page, chapterGroup = chapterGroup, readEpisodes = readEpisodes,
            updatedAt = updatedAt, eid = eid,
            groupName = book.groupName.takeIf { book.chapterGroup == chapterGroup && book.eid == eid },
        ))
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
    ): Int

    @Transaction
    open suspend fun deleteSnapshot(rows: List<HistoryRecord>, onlyUnfavorited: Boolean): List<HistoryRecord> =
        rows.filter { deleteUnchanged(it.comicId, it.sourceKey, it.updatedAtEpochMs, onlyUnfavorited) > 0 }

    @Query("DELETE FROM history")
    abstract suspend fun clear(): Int

    @Query("SELECT COUNT(*) FROM history")
    abstract suspend fun count(): Int
}
