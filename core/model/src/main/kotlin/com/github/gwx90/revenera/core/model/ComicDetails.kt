package com.github.gwx90.revenera.core.model

import kotlinx.serialization.json.JsonElement

/** Comic detail page payload, mirrors `ComicDetails`. */
data class ComicDetails(
    val id: String,
    val sourceKey: String,
    val title: String,
    val cover: String,
    val subtitle: String? = null,
    val description: String? = null,
    val tags: Map<String, List<String>> = emptyMap(),
    val chapters: ComicChapters? = null,
    val thumbnails: List<String>? = null,
    val recommend: List<Comic> = emptyList(),
    val isFavorite: Boolean? = null,
    val subId: String? = null,
    val isLiked: Boolean? = null,
    val likesCount: Int? = null,
    val commentCount: Int? = null,
    val uploader: String? = null,
    val uploadTime: String? = null,
    val updateTime: String? = null,
    val url: String? = null,
    val stars: Double? = null,
    val maxPage: Int? = null,
    val comments: List<Comment> = emptyList(),
) {
    val isLocal: Boolean get() = sourceKey == SourceKeys.LOCAL
}

/** Comment entry; [time] is normalised to "YYYY-MM-DD HH:MM:SS" by the parser. */
data class Comment(
    val userName: String,
    val content: String,
    val id: String? = null,
    val avatar: String? = null,
    val time: String? = null,
    val replyCount: Int? = null,
    val score: Int? = null,
    val isLiked: Boolean? = null,
    /** 1 = up vote, -1 = down vote, 0 = none. */
    val voteStatus: Int? = null,
)

/** Page jump target produced by a source script's page component. */
data class PageJumpTarget(
    val sourceKey: String,
    val page: String,
    val attributes: Map<String, JsonElement> = emptyMap(),
) {
    companion object {
        const val PAGE_SEARCH: String = "search"
        const val PAGE_CATEGORY: String = "category"
    }
}

/** Archive metadata (CBZ/EPUB/PDF container), mirrors `ArchiveInfo`. */
data class ArchiveInfo(
    val id: String,
    val title: String,
    val description: String,
)

/** Entry of a remote comic source catalog, mirrors `SourceCatalogEntry`. */
data class SourceCatalogEntry(
    val key: String,
    val name: String,
    val version: String,
    val url: String,
    val description: String? = null,
)
