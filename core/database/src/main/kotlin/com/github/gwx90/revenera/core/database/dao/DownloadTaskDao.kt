package com.github.gwx90.revenera.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.github.gwx90.revenera.core.database.entity.DownloadTaskEntity
import kotlinx.coroutines.flow.Flow

// Progress redraws must not materialize every chapter URL and source snapshot.
data class QueueProgress(
    val taskId: String, val taskType: String, val title: String, val status: String, val errorMessage: String?,
    val downloadedCount: Int, val totalCount: Int, val downloadedBytes: Long, val totalBytes: Long?,
)

data class QueueSlot(val taskId: String, val status: String)

@Dao
interface DownloadTaskDao {
    @Query("SELECT task_id AS taskId, task_type AS taskType, title, status, error_message AS errorMessage, " +
        "downloaded_count AS downloadedCount, total_count AS totalCount, downloaded_bytes AS downloadedBytes, " +
        "total_bytes AS totalBytes FROM download_tasks ORDER BY queue_order, task_id")
    fun observeProgress(): Flow<List<QueueProgress>>

    @Query("SELECT * FROM download_tasks ORDER BY queue_order ASC, task_id ASC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    /** Tasks a restart can resume, for both IMAGES and ARCHIVE types. */
    @Query(
        "SELECT * FROM download_tasks WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED') " +
            "ORDER BY queue_order ASC",
    )
    fun observeRestorable(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY queue_order ASC")
    suspend fun byStatus(status: String): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE task_id = :taskId")
    suspend fun find(taskId: String): DownloadTaskEntity?

    @Upsert
    suspend fun upsert(entity: DownloadTaskEntity)

    @Query("UPDATE download_tasks SET status = :status, error_message = :errorMessage WHERE task_id = :taskId")
    suspend fun updateStatus(taskId: String, status: String, errorMessage: String? = null)

    @Query(
        "UPDATE download_tasks SET current_chapter_index = :chapterIndex, " +
            "current_image_index = :imageIndex, downloaded_count = :downloadedCount, " +
            "total_count = :totalCount WHERE task_id = :taskId",
    )
    suspend fun updateProgress(
        taskId: String,
        chapterIndex: Int,
        imageIndex: Int,
        downloadedCount: Int,
        totalCount: Int,
    )

    @Query("DELETE FROM download_tasks WHERE task_id = :taskId")
    suspend fun delete(taskId: String): Int

    @Query("SELECT COALESCE(MAX(queue_order), 0) FROM download_tasks")
    suspend fun maxQueueOrder(): Int

    @Query("SELECT COUNT(*) FROM download_tasks WHERE status = :status")
    suspend fun countByStatus(status: String): Int

    @Query("SELECT task_id AS taskId, status FROM download_tasks ORDER BY queue_order, task_id")
    suspend fun slots(): List<QueueSlot>

    @Query("SELECT task_id FROM download_tasks")
    suspend fun ids(): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM download_tasks WHERE source_key=:key AND comic_id=:id)")
    suspend fun contains(key: String, id: String): Boolean

    @Query("UPDATE download_tasks SET status=:status WHERE status='RUNNING'")
    suspend fun recover(status: String)

    @Query("UPDATE download_tasks SET status=:status, error_message=:message WHERE status='QUEUED'")
    suspend fun scheduleFailed(status: String, message: String)

    @Query("UPDATE download_tasks SET job_id=:jobId, last_scheduled_at=:now WHERE status='QUEUED'")
    suspend fun scheduled(jobId: Int?, now: Long)

    @Query("UPDATE download_tasks SET queue_order=:rank WHERE task_id=:id")
    suspend fun rank(id: String, rank: Int)

    @Query("UPDATE download_tasks SET downloaded_bytes=:bytes, total_bytes=:total, downloaded_count=:done, " +
        "current_chapter_index=:chapter, current_image_index=:page WHERE task_id=:id AND status='RUNNING'")
    suspend fun checkpoint(id: String, bytes: Long, total: Long?, done: Int, chapter: Int, page: Int)

    @Query("UPDATE download_tasks SET comic_details_json=:details, images_map_json=:images, total_count=:count " +
        "WHERE task_id=:id AND status='RUNNING'")
    suspend fun plan(id: String, details: String?, images: String?, count: Int)
}
