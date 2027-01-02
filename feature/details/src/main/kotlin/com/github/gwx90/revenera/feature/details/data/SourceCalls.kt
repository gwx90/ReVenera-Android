package com.github.gwx90.revenera.feature.details.data

import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef
import com.github.gwx90.revenera.core.jsengine.JsValues
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.rustbridge.browseRequest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Invokes a source function and releases every callback handle the result carries.
 *
 * For calls that need callbacks, results are mapped inside
 * [map] and returned only after the nested JsCallbackRefs went back to their VM.
 */
suspend fun <T> ComicSource.call(
    path: String,
    args: List<Any?> = emptyList(),
    map: (Any?) -> T,
): T {
    val result = invoke(path, args)
    return try {
        map(result)
    } finally {
        withContext(NonCancellable) { JsValues.releaseAll(result) }
    }
}

fun ComicSource.exploreEntries(): List<ExploreEntry> = ComicMapping.exploreEntries(metadata["explore"])

fun ComicSource.categoryData(): CategoryData? = ComicMapping.category(metadata["category"])

fun ComicSource.categoryComicsDeclared(): Boolean = capabilities["categoryComics"] == true

fun ComicSource.searchDeclared(): Boolean = capabilities["search"] == true

private fun ComicSource.member(name: String): Map<*, *>? = metadata[name] as? Map<*, *>

fun ComicSource.searchOptionGroups(): List<OptionGroup> =
    ComicMapping.optionGroups(member("search")?.get("optionList"))

fun ComicSource.searchUsesLoadNext(): Boolean = member("search")?.get("loadNext") is JsCallbackRef

fun ComicSource.categoryComicsOptionGroups(): List<OptionGroup>? {
    val declared = member("categoryComics") ?: return null
    val list = declared["optionList"] ?: return null
    return ComicMapping.optionGroups(list)
}

fun ComicSource.categoryComicsHasOptionLoader(): Boolean =
    member("categoryComics")?.get("optionLoader") is JsCallbackRef

fun ComicSource.supportsClickTag(): Boolean = member("comic")?.get("onClickTag") is JsCallbackRef

fun ComicSource.supportsLike(): Boolean = member("comic")?.get("likeComic") != null

fun ComicSource.supportsRating(): Boolean = member("comic")?.get("starRating") != null

fun ComicSource.translatesTags(): Boolean = member("comic")?.get("enableTagsTranslate") == true

suspend fun ComicSource.loadDetails(comicId: String): ComicDetails =
    ComicMapping.details(invokeSourceData("comic.loadInfo", listOf(comicId)), key, comicId)

internal fun browseOperation(
    kind: String, channel: String, page: Int, cursorPaging: Boolean = false, cursor: String? = null,
): String = requireNotNull(browseRequest(kind, channel, cursorPaging, page, cursor)) { "漫画源页码或游标无效" }

fun ComicSource.exploreUsesLoadNext(index: Int): Boolean {
    val entry = (metadata["explore"] as? List<*>)?.getOrNull(index) as? Map<*, *> ?: return false
    return entry["loadNext"] is JsCallbackRef
}

suspend fun ComicSource.exploreBlocks(index: Int): List<ExploreBlock> =
    call(browseOperation("discover", index.toString(), 1)) { ComicMapping.blocks(it, key) }

suspend fun ComicSource.explorePage(index: Int, page: Int): PageResult =
    call(browseOperation("discover", index.toString(), page), listOf(page)) { ComicMapping.page(it, key) }

suspend fun ComicSource.exploreNext(index: Int, next: String?, page: Int = if (next == null) 1 else 2): PageResult =
    call(browseOperation("discover", index.toString(), page, true, next), listOf(next)) { ComicMapping.page(it, key) }

suspend fun ComicSource.exploreMixed(index: Int, page: Int): PageResult =
    call(browseOperation("discover", index.toString(), page), listOf(page)) { ComicMapping.mixed(it, key) }

/** Dynamic category loader; keeps each item label together with its jump target. */
suspend fun ComicSource.categoryItems(partIndex: Int): List<CategoryItem> =
    call("category.parts[" + partIndex + "].loader") { raw ->
        (raw as? List<*>).orEmpty().mapNotNull { item ->
            if (item is String) {
                CategoryItem(item)
            } else {
                val map = item as? Map<*, *> ?: return@mapNotNull null
                CategoryItem(map["label"]?.toString().orEmpty(), map["target"])
            }
        }
    }

suspend fun ComicSource.categoryComics(
    category: String,
    param: String?,
    options: List<String>,
    page: Int,
): PageResult = call(browseOperation("category", category, page), listOf(category, param, options, page)) {
    ComicMapping.page(it, key)
}

suspend fun ComicSource.categoryComicsOptions(category: String, param: String?): List<OptionGroup> =
    call("categoryComics.optionLoader", listOf(category, param)) { ComicMapping.optionGroups(it) }

suspend fun ComicSource.searchPage(keyword: String, options: List<String>, page: Int): PageResult =
    ComicMapping.page(invokeSourceData(browseOperation("search", "", page), listOf(keyword, options, page)), key)

suspend fun ComicSource.searchNextPage(
    keyword: String, options: List<String>, next: String?, page: Int = if (next == null) 1 else 2,
): PageResult {
    val operation = browseOperation("search", "", page, true, next)
    return ComicMapping.page(invokeSourceData(operation, listOf(keyword, options, next)), key)
}

suspend fun ComicSource.likeComic(comicId: String, liked: Boolean): Boolean =
    call("comic.likeComic", listOf(comicId, liked)) { it != false }

/** The source protocol counts half-stars. Zero is reserved for an unrated book. */
suspend fun ComicSource.rateComic(comicId: String, rating: Int): Boolean {
    require(rating in 1..10) { "评分必须在半星到五星之间" }
    return call("comic.starRating", listOf(comicId, rating)) { it != false }
}

/** comic.onClickTag decides where a tag chip jumps; handles are released by [call]. */
suspend fun ComicSource.clickTagTarget(namespace: String, tag: String): TagJump? {
    if (!supportsClickTag()) return null
    val fallback = if (namespace.isBlank()) tag else namespace + ":" + tag
    return call("comic.onClickTag", listOf(namespace, tag)) { parsePageJump(it, fallback) }
}
