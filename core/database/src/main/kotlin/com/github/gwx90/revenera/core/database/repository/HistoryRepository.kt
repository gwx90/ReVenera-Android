package com.github.gwx90.revenera.core.database.repository

import com.github.gwx90.revenera.core.database.dao.HistoryDao
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import com.github.gwx90.revenera.core.model.ReaderRules
import com.github.gwx90.revenera.core.rustbridge.ReaderEntry
import com.github.gwx90.revenera.core.rustbridge.favoriteEdge
import com.github.gwx90.revenera.core.rustbridge.readerHistory
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.*

/**
 * Reading history over the Room WAL hot path.
 *
 * Page progress is a single-row UPDATE (see [HistoryDao.turnPage]); the
 * whole history is never serialised to JSON, which is what kept v1's history
 * writes on the UI critical path.
 */
@Singleton
class HistoryRepository @Inject constructor(
    private val dao: HistoryDao,
    private val settings: AppSettingsStore? = null,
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
        privateReading: Boolean = false,
    ) {
        val entity = record.toEntity()
        val action = ReaderEntry(ReaderRules.identity(record.sourceKey, record.comicId), entity.chapterKey(), 0L)
        if (readerHistory(listOf(action), 1, privateReading, emptyList()).recent.isEmpty()) return
        dao.recordVisit(entity, when (favoriteEdge(move.key, !firstVisit)) {
            true -> MoveFavoriteAfterRead.START
            false -> MoveFavoriteAfterRead.END
            null -> MoveFavoriteAfterRead.NONE
        })
    }

    /**
     * Import or deep link with one-based indices. When the entry does not exist yet a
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

    suspend fun positions(comicId: String, sourceKey: String): List<HistoryRecord> =
        dao.positions(comicId, sourceKey).mapIndexed { i, row ->
            // One accumulated read set per book, even for a large directory.
            if (i == 0) row.toModel() else row.copy(readEpisodes = "").toModel()
        }

    suspend fun mergePositions(rows: List<HistoryRecord>, replaceCurrent: Boolean) =
        dao.mergePositions(rows.map { it.toEntity() }, replaceCurrent)

    suspend fun turnPage(record: HistoryRecord) {
        dao.turnPage(record.comicId, record.sourceKey, record.eid, record.ep, record.chapterGroup,
            record.groupName, record.page, record.updatedAtEpochMs)
    }

    suspend fun delete(comicId: String, sourceKey: String): Boolean {
        val deleted = dao.delete(comicId, sourceKey) > 0
        if (deleted) removePending(listOf(ReaderRules.identity(sourceKey, comicId)))
        return deleted
    }

    suspend fun refreshInfo(
        comicId: String, sourceKey: String, title: String, subtitle: String, cover: String,
    ): Boolean = dao.refreshInfo(comicId, sourceKey, title, subtitle, cover) > 0

    suspend fun unfavorited() = dao.unfavorited().map { it.toModel() }

    suspend fun deleteSnapshot(records: List<HistoryRecord>, onlyUnfavorited: Boolean) {
        val removed = dao.deleteSnapshot(records, onlyUnfavorited)
        removePending(removed.map { ReaderRules.identity(it.sourceKey, it.comicId) })
    }

    // A still-unresolved volume of a deleted book must not reappear when
    // the source is installed. Preserve unrelated digests and newer imports.
    private suspend fun removePending(books: List<String>?) {
        val store = settings ?: return
        val pending = store.pendingBookmarks()
        if (pending.isEmpty()) return
        val rows = Json.parseToJsonElement(pending).jsonArray
        val entries = rows.map {
            val row = it.jsonObject
            ReaderEntry(row.getValue("book").jsonPrimitive.content, row.getValue("chapter").jsonPrimitive.content, 0L)
        }
        val kept = readerHistory(entries, 0, false, books ?: entries.map { it.book }).positions
        store.consumeBookmarks(pending, if (kept.isEmpty()) "" else JsonArray(kept.map(rows::get)).toString())
    }

    suspend fun clear() {
        dao.clear()
        removePending(null)
    }
}
