package com.github.gwx90.revenera.feature.details.data

import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.LanguageFilter
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import com.github.gwx90.revenera.core.model.repeatedChapterIds

/** Explore page shape declared by a source script. */
enum class ExploreKind {
    MULTI_PART_PAGE,
    SINGLE_PAGE_MULTI_PART,
    MULTI_PAGE_LIST,
    MIXED,
    ;

    companion object {
        fun from(type: String?): ExploreKind? = when (type) {
            "multiPartPage" -> MULTI_PART_PAGE
            "singlePageWithMultiPart" -> SINGLE_PAGE_MULTI_PART
            "multiPageComicList" -> MULTI_PAGE_LIST
            "mixed" -> MIXED
            else -> null
        }
    }
}

/** One tab of a source explore page, addressed by its index on the source object. */
data class ExploreEntry(val index: Int, val title: String, val kind: ExploreKind)

/** A titled comic section; [viewMore] keeps the raw jump target (Map or legacy String). */
data class ExploreBlock(
    val title: String,
    val comics: List<Comic>,
    val viewMore: Any? = null,
)

/** The section "more" target decoded from whatever shape the source returned. */
fun ExploreBlock.viewMoreJump(): TagJump? = viewMore?.let { parsePageJump(it, title) }

data class PageResult(
    val comics: List<Comic> = emptyList(),
    val maxPage: Int? = null,
    val next: String? = null,
    val blocks: List<ExploreBlock> = emptyList(),
)

enum class CategoryPartType { FIXED, RANDOM, DYNAMIC }

data class CategoryItem(val label: String, val target: Any? = null)

data class CategoryPart(
    val index: Int,
    val name: String,
    val type: CategoryPartType,
    val items: List<CategoryItem>,
    val randomNumber: Int = 1,
)

data class CategoryData(val title: String, val parts: List<CategoryPart>)

/** One selectable group of a search or category-comics option list. */
data class OptionGroup(
    val label: String,
    val options: LinkedHashMap<String, String>,
    val showWhen: List<String> = emptyList(),
    val notShowWhen: List<String> = emptyList(),
    val default: String? = null,
) {
    val defaultValue: String get() = default ?: options.keys.first()
}

/** JS Map/List to core model mapping shared by explore, search and details. */
object ComicMapping {
    fun comic(raw: Any?, sourceKey: String): Comic? {
        val map = raw.asMap() ?: return null
        val id = map["id"].text() ?: return null
        return Comic(
            id = id,
            title = map["title"].text() ?: id,
            sourceKey = sourceKey,
            cover = map["cover"].text().orEmpty(),
            subtitle = (map["subtitle"] ?: map["subTitle"]).text(),
            tags = map["tags"].texts(),
            description = map["description"].text().orEmpty(),
            maxPage = map["maxPage"].number(),
            language = map["language"].text(),
            favoriteId = map["favoriteId"].text(),
            stars = (map["stars"] as? Number)?.toDouble(),
        )
    }

    fun comics(raw: Any?, sourceKey: String): List<Comic> =
        raw.asList().orEmpty().mapNotNull { comic(it, sourceKey) }

    fun details(raw: Any?, sourceKey: String, comicId: String): ComicDetails {
        val map = raw.asMap() ?: throw IllegalArgumentException("无法解析漫画详情")
        val tags = map["tags"].asMap().orEmpty().mapNotNull { (key, value) ->
            (key?.toString() ?: return@mapNotNull null) to value.texts()
        }.toMap()
        return ComicDetails(
            id = comicId,
            sourceKey = sourceKey,
            title = map["title"].text() ?: comicId,
            cover = map["cover"].text().orEmpty(),
            subtitle = (map["subtitle"] ?: map["subTitle"]).text(),
            description = map["description"].text(),
            tags = tags,
            chapters = chapters(map["chapters"]),
            thumbnails = map["thumbnails"].asList()?.mapNotNull { it.text() },
            comments = parseComments(map["comments"]),
            recommend = comics(map["recommend"], sourceKey),
            isFavorite = map["isFavorite"] as? Boolean,
            subId = map["subId"].text(),
            isLiked = map["isLiked"] as? Boolean,
            likesCount = map["likesCount"].number(),
            commentCount = (map["commentCount"] ?: map["commentsCount"]).number(),
            uploader = map["uploader"].text(),
            uploadTime = map["uploadTime"].text(),
            updateTime = map["updateTime"].text(),
            url = map["url"].text(),
            stars = (map["stars"] as? Number)?.toDouble(),
            maxPage = map["maxPage"].number(),
        )
    }

    /** Flat chapter map, or grouped when group values are objects (v1 shape). */
    fun chapters(raw: Any?): ComicChapters? {
        val map = raw.asMap() ?: return null
        val flat = LinkedHashMap<String, String>()
        val groups = LinkedHashMap<String, LinkedHashMap<String, String>>()
        map.forEach { (rawKey, value) ->
            val key = rawKey?.toString() ?: return@forEach
            val group = value.asMap()
            if (group == null) {
                flat[key] = value.text().orEmpty()
            } else {
                val inner = LinkedHashMap<String, String>()
                group.forEach { (innerKey, innerValue) ->
                    innerKey?.toString()?.let { inner[it] = innerValue.text().orEmpty() }
                }
                groups[key] = inner
            }
        }
        return if (flat.isNotEmpty()) ComicChapters.fromFlat(flat) else ComicChapters.fromGroups(groups)
    }

    fun page(raw: Any?, sourceKey: String): PageResult {
        val map = raw.asMap() ?: return PageResult()
        return PageResult(
            comics = comics(map["comics"], sourceKey),
            maxPage = map["maxPage"].number(),
            next = map["next"].text(),
        )
    }

    fun exploreEntries(raw: Any?): List<ExploreEntry> = raw.asList().orEmpty().mapIndexedNotNull { index, item ->
        val map = item.asMap() ?: return@mapIndexedNotNull null
        val kind = ExploreKind.from(map["type"].text()) ?: return@mapIndexedNotNull null
        ExploreEntry(index, map["title"].text() ?: "发现", kind)
    }

    /** Group-map form of singlePageWithMultiPart, and the section list of multiPartPage. */
    fun blocks(raw: Any?, sourceKey: String): List<ExploreBlock> {
        raw.asMap()?.let { groups ->
            return groups.mapNotNull { (key, value) ->
                val comics = comics(value, sourceKey)
                if (comics.isEmpty()) null else ExploreBlock(key?.toString().orEmpty(), comics)
            }
        }
        return raw.asList().orEmpty().mapNotNull { section(it, sourceKey) }
    }

    private fun section(raw: Any?, sourceKey: String): ExploreBlock? {
        val map = raw.asMap() ?: return null
        val comics = comics(map["comics"], sourceKey)
        return if (comics.isEmpty()) null else ExploreBlock(map["title"].text().orEmpty(), comics, map["viewMore"])
    }

    /** Mixed pages interleave bare comic lists and titled sections. */
    fun mixed(raw: Any?, sourceKey: String): PageResult {
        val map = raw.asMap() ?: return PageResult()
        val blocks = map["data"].asList().orEmpty().mapNotNull { item ->
            if (item is List<*>) {
                val comics = comics(item, sourceKey)
                if (comics.isEmpty()) null else ExploreBlock("", comics)
            } else {
                section(item, sourceKey)
            }
        }
        return PageResult(maxPage = map["maxPage"].number(), blocks = blocks)
    }

    fun category(raw: Any?): CategoryData? {
        val map = raw.asMap() ?: return null
        val title = map["title"].text() ?: return null
        val parts = map["parts"].asList().orEmpty().mapIndexedNotNull { index, item ->
            part(index, item.asMap())
        }
        return CategoryData(title, parts)
    }

    private fun part(index: Int, map: Map<*, *>?): CategoryPart? {
        map ?: return null
        val name = map["name"].text() ?: return null
        val raw = map["categories"].asList().orEmpty()
        // New sources describe items as {label, target}; old ones list bare tags plus an itemType.
        val items = if (raw.any { it !is String }) {
            raw.mapNotNull { item ->
                val entry = item.asMap() ?: return@mapNotNull null
                CategoryItem(entry["label"].text() ?: return@mapNotNull null, entry["target"])
            }
        } else {
            legacyItems(name, map, raw.mapNotNull { it.text() })
        }
        val type = when {
            map["loader"] != null && map["type"].text() == "dynamic" -> CategoryPartType.DYNAMIC
            map["type"].text() == "random" -> CategoryPartType.RANDOM
            else -> CategoryPartType.FIXED
        }
        if (type != CategoryPartType.DYNAMIC && items.isEmpty()) return null
        return CategoryPart(index, name, type, items, map["randomNumber"].number() ?: 1)
    }

    /**
     * Old category protocol (v1 parser.dart): tag strings plus itemType, with
     * categoryParams (positional, nulls kept) or a single groupParam.
     */
    private fun legacyItems(name: String, map: Map<*, *>, tags: List<String>): List<CategoryItem> {
        val groupParam = map["groupParam"].text()
        val params = map["categoryParams"].asList()
        val itemType = map["itemType"].text() ?: "category"
        return tags.mapIndexed { index, tag ->
            val param = groupParam ?: params?.getOrNull(index)?.text()
            val target: Map<String, Any?> = when (itemType) {
                "search" -> mapOf(
                    "page" to "search",
                    "attributes" to mapOf("text" to tag),
                )
                "search_with_namespace" -> mapOf(
                    "page" to "search",
                    "attributes" to mapOf("text" to name + ":" + tag),
                )
                "category" -> mapOf(
                    "page" to "category",
                    "attributes" to mapOf("category" to tag, "param" to param),
                )
                else -> mapOf("page" to itemType)
            }
            CategoryItem(tag, target)
        }
    }

    fun optionGroups(raw: Any?): List<OptionGroup> = raw.asList().orEmpty().mapNotNull { item ->
        val map = item.asMap() ?: return@mapNotNull null
        val options = LinkedHashMap<String, String>()
        map["options"].asList().orEmpty().forEach { option ->
            val text = option.text() ?: return@forEach
            val separator = text.indexOf('-')
            if (separator <= 0) return@forEach
            options[text.substring(0, separator)] = text.substring(separator + 1)
        }
        if (options.isEmpty()) return@mapNotNull null
        OptionGroup(
            label = map["label"].text() ?: "",
            options = options,
            showWhen = map["showWhen"].texts(),
            notShowWhen = map["notShowWhen"].texts(),
            default = map["default"].text()?.trim('"'),
        )
    }

    /** Category-comics option groups can be limited to some categories. */
    fun visible(group: OptionGroup, category: String): Boolean =
        category !in group.notShowWhen && (group.showWhen.isEmpty() || category in group.showWhen)

    fun defaultSelection(groups: List<OptionGroup>): List<String> = groups.map { it.defaultValue }

}

/**
 * One chapter as the reader addresses it. Flat chapters count from 1 over the
 * whole list; grouped chapters restart at 1 inside their 1-based group, and the
 * legacy position combines both ("2-1").
 */
data class ChapterItem(
    val ep: Int, val group: Int?, val id: String, val title: String, val repeated: Boolean = false,
) {
    val readKey: String get() = ReadEpisodesCodec.position(ep, group)
}

/** Chapters of the selected group, numbered the way the reader and history store them. */
fun chapterItems(chapters: ComicChapters, groupIndex: Int?): List<ChapterItem> = when (chapters) {
    is ComicChapters.Flat -> chapters.chapters.entries.mapIndexed { index, (id, name) ->
        ChapterItem(index + 1, null, id, name.ifBlank { id })
    }
    is ComicChapters.Grouped -> {
        val group = (groupIndex ?: 0) + 1
        val name = chapters.groupNames.getOrNull(group - 1) ?: return emptyList()
        val repeated = chapters.repeatedChapterIds()
        chapters.groups[name].orEmpty().entries.mapIndexed { index, (id, chapterName) ->
            ChapterItem(index + 1, group, id, chapterName.ifBlank { id }, id in repeated)
        }
    }
}

/** Fall back to the group and position only when history has no chapter ID. */
fun ChapterItem.isCurrent(record: HistoryRecord?): Boolean = when {
    record == null -> false
    !record.eid.isNullOrBlank() -> record.eid == id && (!repeated || group == record.chapterGroup)
    else -> record.ep == ep && record.chapterGroup == group
}

/** Marked read when this chapter's key is in the history read set. */
fun ChapterItem.isRead(record: HistoryRecord?): Boolean =
    record?.isRead(id, ep, group, repeated) == true

/** Grouped comics always re-enter at the first chapter of the first group. */
fun startChapterGroup(chapters: ComicChapters?): Int? =
    if (chapters is ComicChapters.Grouped) 1 else null

private fun Any?.asMap(): Map<*, *>? = this as? Map<*, *>

private fun Any?.asList(): List<*>? = this as? List<*>

private fun Any?.text(): String? = when (this) {
    null -> null
    is String -> takeIf { it.isNotEmpty() }
    else -> toString()
}

private fun Any?.texts(): List<String> = asList().orEmpty().mapNotNull { it.text() }

private fun Any?.number(): Int? = (this as? Number)?.toInt()

/** Positional merge of incoming jump options with the declared defaults. */
fun mergeSelection(defaults: List<String>, initial: List<String>): List<String> {
    if (defaults.isEmpty()) return initial
    return defaults.mapIndexed { index, value ->
        initial.getOrNull(index)?.takeIf { it.isNotBlank() } ?: value
    }
}

/**
 * v1 appends the language filter to the search keyword for the two English-native
 * sources instead of synthesising an option group: "keyword language:english".
 */
fun applyLanguageFilterKeyword(
    sourceKey: String,
    keyword: String,
    filter: LanguageFilter,
): String {
    if (filter == LanguageFilter.NONE || sourceKey !in LANGUAGE_FILTER_SOURCES) return keyword
    val trimmed = keyword.trim()
    if (trimmed.isEmpty() || trimmed.contains("language:")) return trimmed
    return trimmed + " language:" + filter.key
}

private val LANGUAGE_FILTER_SOURCES = setOf("nhentai", "ehentai")
