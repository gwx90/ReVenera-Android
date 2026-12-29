package com.github.gwx90.revenera.core.model

/** Local favorite folder; replaces the per-folder dynamic tables of v1. */
data class FavoriteFolder(
    val folderName: String,
    /** Ascending display order of the folder chips. */
    val orderValue: Int = 0,
    /** Linked network favorite source key, null for a pure local folder. */
    val syncSourceKey: String? = null,
    /** Linked remote folder id, null when unlinked. */
    val syncSourceFolder: String? = null,
) {
    val isLinked: Boolean get() = !syncSourceKey.isNullOrBlank() && !syncSourceFolder.isNullOrBlank()
}

/**
 * Favorite entry inside a folder, including the four follow-update columns that
 * v1 appended with dynamic ALTER TABLE statements.
 */
data class FavoriteComic(
    val folderName: String,
    val comicId: String,
    val name: String,
    val coverPath: String,
    val addedTime: String,
    val sourceKey: String = SourceKeys.LOCAL,
    val author: String = "",
    val tags: List<String> = emptyList(),
    val translatedTags: List<String> = emptyList(),
    val displayOrder: Int = 0,
    /** Last chapter update time, "YYYY-M-D" or "YYYY-MM-DD". */
    val lastUpdateTime: String? = null,
    val hasNewUpdate: Boolean = false,
    /** Epoch milliseconds of the last update check. */
    val lastCheckTimeEpochMs: Long? = null,
    /** Epoch seconds reported by the self-hosted follow server. */
    val lastRemoteUpdateEpochSec: Long? = null,
) {
    val isLocal: Boolean get() = sourceKey == SourceKeys.LOCAL
}
