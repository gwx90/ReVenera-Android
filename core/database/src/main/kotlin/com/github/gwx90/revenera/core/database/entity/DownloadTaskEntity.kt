package com.github.gwx90.revenera.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Durable download queue row, replacing `downloading_tasks.json`.
 *
 * Both task types are restorable: an ARCHIVE task keeps [archiveUrl] and its
 * progress counters, which v1 silently dropped on restart.
 */
@Entity(tableName = "download_tasks", primaryKeys = ["task_id"])
data class DownloadTaskEntity(
    @ColumnInfo(name = "task_id") val taskId: String,
    /** "IMAGES" | "ARCHIVE". */
    @ColumnInfo(name = "task_type") val taskType: String,
    @ColumnInfo(name = "comic_id") val comicId: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "cover") val cover: String? = null,
    @ColumnInfo(name = "target_directory") val targetDirectory: String? = null,
    @ColumnInfo(name = "queue_order") val queueOrder: Int = 0,
    /** "QUEUED" | "RUNNING" | "PAUSED" | "ERROR". */
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "error_message") val errorMessage: String? = null,
    @ColumnInfo(name = "comic_details_json") val comicDetailsJson: String? = null,
    @ColumnInfo(name = "requested_chapters_json") val requestedChaptersJson: String? = null,
    /** Map<chapterId, List<imageUrl>>. */
    @ColumnInfo(name = "images_map_json") val imagesMapJson: String? = null,
    @ColumnInfo(name = "archive_url") val archiveUrl: String? = null,
    @ColumnInfo(name = "current_chapter_index", defaultValue = "0")
    val currentChapterIndex: Int = 0,
    @ColumnInfo(name = "current_image_index", defaultValue = "0")
    val currentImageIndex: Int = 0,
    @ColumnInfo(name = "downloaded_count", defaultValue = "0") val downloadedCount: Int = 0,
    @ColumnInfo(name = "total_count", defaultValue = "0") val totalCount: Int = 0,
    @ColumnInfo(name = "job_id") val jobId: Int? = null,
    @ColumnInfo(name = "last_scheduled_at") val lastScheduledAt: Long? = null,
    @ColumnInfo(name = "downloaded_bytes", defaultValue = "0") val downloadedBytes: Long = 0,
    @ColumnInfo(name = "total_bytes") val totalBytes: Long? = null,
)
