package com.github.gwx90.revenera.core.model

/** Download task kind, mirrors the two v1 task implementations. */
enum class DownloadTaskType(val key: String) {
    IMAGES("IMAGES"),
    ARCHIVE("ARCHIVE");

    companion object {
        fun fromKey(key: String?): DownloadTaskType =
            entries.firstOrNull { it.key == key } ?: IMAGES
    }
}

/** Task status; v1 only persisted RUNNING/QUEUED and lost paused/error tasks. */
enum class DownloadTaskStatus(val key: String) {
    QUEUED("QUEUED"),
    RUNNING("RUNNING"),
    PAUSED("PAUSED"),
    ERROR("ERROR");

    companion object {
        fun fromKey(key: String?): DownloadTaskStatus =
            entries.firstOrNull { it.key == key } ?: QUEUED
    }
}

/**
 * Durable download task row, replacing `downloading_tasks.json`.
 *
 * Both [DownloadTaskType]s are recoverable: an ARCHIVE task keeps [archiveUrl]
 * and its progress counters instead of being dropped on restart.
 */
data class DownloadTask(
    val taskId: String,
    val comicId: String,
    val title: String,
    val type: DownloadTaskType = DownloadTaskType.IMAGES,
    val sourceKey: String = SourceKeys.LOCAL,
    val cover: String? = null,
    val targetDirectory: String? = null,
    val queueOrder: Int = 0,
    val status: DownloadTaskStatus = DownloadTaskStatus.QUEUED,
    val errorMessage: String? = null,
    val comicDetails: ComicDetails? = null,
    val requestedChapters: List<String>? = null,
    /** chapter id -> ordered image urls, kept so a restore resumes without a refetch. */
    val images: Map<String, List<String>> = emptyMap(),
    /** Only for [DownloadTaskType.ARCHIVE]. */
    val archiveUrl: String? = null,
    val currentChapterIndex: Int = 0,
    val currentImageIndex: Int = 0,
    val downloadedCount: Int = 0,
    val totalCount: Int = 0,
    val jobId: Int? = null,
    val lastScheduledAt: Long? = null,
    val downloadedBytes: Long = 0,
    val totalBytes: Long? = null,
) {
    val isArchive: Boolean get() = type == DownloadTaskType.ARCHIVE
}
