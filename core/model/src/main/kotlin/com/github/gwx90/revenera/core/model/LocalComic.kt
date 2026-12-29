package com.github.gwx90.revenera.core.model

/** Local comic metadata row, mirrors the old `local.db -> comics` table. */
data class LocalComic(
    val comicId: String,
    val title: String,
    /** Relative to the local manager base dir, or an absolute path / SAF URI. */
    val directory: String,
    val cover: String,
    val createdAtEpochMs: Long,
    val sourceKey: String = SourceKeys.LOCAL,
    val subtitle: String = "",
    val tags: List<String> = emptyList(),
    val chapters: ComicChapters? = null,
    val downloadedChapters: Set<String> = emptySet(),
)
