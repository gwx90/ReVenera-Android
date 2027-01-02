package com.github.gwx90.revenera.core.database.repository

import com.github.gwx90.revenera.core.database.dao.HistoryDao
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import com.github.gwx90.revenera.core.rustbridge.favoriteEdge
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Reading history over the Room WAL hot path.
 *
 * Page progress is a single-row UPDATE (see [HistoryDao.writeProgress]); the
 * whole history is never serialised to JSON, which is what kept v1's history
 * writes on the UI critical path.
 */
@Singleton
class HistoryRepository @Inject constructor(
    private val dao: HistoryDao,
) {
    fun observeAll(): Flow<List<HistoryRecord>> =
        dao.observeAll().map { rows -> rows.map { it.toModel() } }

    fun observeRecent(limit: Int): Flow<List<HistoryRecord>> =
        dao.observeRecent(limit).map { rows -> rows.map { it.toModel() } }

    fun observeCount(): Flow<Int> = dao.observeCount()

    suspend fun find(comicId: String, sourceKey: String): HistoryRecord? =
        dao.find(comicId, sourceKey)?.toModel()

    /**
     * Single entry stream for the details page: page flips only invalidate this
     * comic's row instead of re-reading the whole history table.
     */
    fun observeOne(comicId: String, sourceKey: String): Flow<HistoryRecord?> =
        dao.observeOne(comicId, sourceKey)
            .map { it?.toModel() }
            .distinctUntilChanged()

    /**
     * Metadata-only visit (title/cover/subtitle/updated_at and first-time
     * chapter group / max page). The reading position is never overwritten.
     */
    suspend fun recordMetadataVisit(
        comicId: String,
        sourceKey: String,
        title: String,
        cover: String,
        subtitle: String,
        updatedAtEpochMs: Long,
        defaultChapterGroup: Int?,
        maxPage: Int? = null,
    ) = dao.recordMetadataVisit(
        comicId = comicId,
        sourceKey = sourceKey,
        title = title,
        cover = cover,
        subtitle = subtitle,
        updatedAt = updatedAtEpochMs,
        defaultChapterGroup = defaultChapterGroup,
        maxPage = maxPage,
    )

    /** Opens a history entry, replacing metadata kept from an earlier visit. */
    suspend fun recordVisit(
        record: HistoryRecord, move: MoveFavoriteAfterRead = MoveFavoriteAfterRead.NONE, firstVisit: Boolean = true,
    ) = dao.recordVisit(record.toEntity(), when (favoriteEdge(move.key, !firstVisit)) {
        true -> MoveFavoriteAfterRead.START
        false -> MoveFavoriteAfterRead.END
        null -> MoveFavoriteAfterRead.NONE
    })

    /**
     * Hot path write; indices stay 1-based. When the entry does not exist yet a
     * placeholder row is created and filled in by the next [recordVisit].
     */
    suspend fun updateProgress(
        comicId: String,
        sourceKey: String,
        ep: Int,
        page: Int,
        chapterGroup: Int?,
        readEpisodes: Set<String>,
        updatedAt: Long,
        eid: String? = null,
    ) = dao.writeProgress(
        comicId = comicId,
        sourceKey = sourceKey,
        ep = ep,
        page = page,
        chapterGroup = chapterGroup,
        readEpisodes = ReadEpisodesCodec.encode(readEpisodes),
        updatedAt = updatedAt,
        eid = eid,
    )

    suspend fun delete(comicId: String, sourceKey: String): Boolean =
        dao.delete(comicId, sourceKey) > 0

    suspend fun refreshInfo(
        comicId: String, sourceKey: String, title: String, subtitle: String, cover: String,
    ): Boolean = dao.refreshInfo(comicId, sourceKey, title, subtitle, cover) > 0

    suspend fun unfavorited() = dao.unfavorited().map { it.toModel() }

    suspend fun deleteSnapshot(records: List<HistoryRecord>, onlyUnfavorited: Boolean) =
        dao.deleteSnapshot(records, onlyUnfavorited)

    suspend fun clear() {
        dao.clear()
    }
}
