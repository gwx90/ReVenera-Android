package com.github.gwx90.revenera.core.model

/**
 * Comic summary, mirrors `lib/foundation/comic_source/models.dart -> Comic`.
 *
 * "local" is a first class source key; there is no nullable ComicType and no
 * integer hash anywhere in the model layer.
 */
data class Comic(
    val id: String,
    val title: String,
    val sourceKey: String = SourceKeys.LOCAL,
    val cover: String = "",
    val subtitle: String? = null,
    val tags: List<String> = emptyList(),
    val description: String = "",
    val maxPage: Int? = null,
    val language: String? = null,
    val favoriteId: String? = null,
    val stars: Double? = null,
) {
    val isLocal: Boolean get() = sourceKey == SourceKeys.LOCAL
}

/**
 * Chapter container, mirrors `ComicChapters`.
 *
 * Both variants keep insertion order (the source script decides it) because the
 * reader resolves chapters by index, not by key sorting.
 */
sealed interface ComicChapters {
    val isEmpty: Boolean
    val chapterCount: Int
    val chapterIds: List<String>

    fun chapterName(eid: String): String?

    /** Flat chapter map: eid -> display name, in source order. */
    data class Flat(
        val chapters: LinkedHashMap<String, String> = LinkedHashMap(),
    ) : ComicChapters {
        override val isEmpty: Boolean get() = chapters.isEmpty()
        override val chapterCount: Int get() = chapters.size
        override val chapterIds: List<String> get() = chapters.keys.toList()
        override fun chapterName(eid: String): String? = chapters[eid]
    }

    /** Grouped chapter map: group name -> (eid -> display name), in source order. */
    data class Grouped(
        val groups: LinkedHashMap<String, LinkedHashMap<String, String>> = LinkedHashMap(),
    ) : ComicChapters {
        override val isEmpty: Boolean get() = groups.isEmpty()
        override val chapterCount: Int get() = groups.values.sumOf { it.size }
        override val chapterIds: List<String> =
            groups.values.flatMap { it.keys.toList() }
        override fun chapterName(eid: String): String? {
            groups.values.forEach { chapters -> chapters[eid]?.let { return it } }
            return null
        }

        val groupNames: List<String> get() = groups.keys.toList()
    }

    companion object {
        /** Builds the shape the source script returned: grouped only when groups exist. */
        fun fromFlat(chapters: LinkedHashMap<String, String>): ComicChapters = Flat(chapters)

        fun fromGroups(groups: LinkedHashMap<String, LinkedHashMap<String, String>>): ComicChapters =
            Grouped(groups)
    }
}
