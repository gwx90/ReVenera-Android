package com.github.gwx90.revenera.feature.details.data

import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef
import com.github.gwx90.revenera.core.rustbridge.browsePage

/** Keys are script arguments. Values are labels in the source's declared order. */
data class RankingSpec(val periods: Map<String, String>, val cursorPaging: Boolean)

typealias RankingPage = PageResult

/** Read the installed source's capabilities without invoking a loader or assuming a weekly period. */
fun ComicSource.rankingSpec(): RankingSpec? {
    if (!categoryComicsDeclared()) return null
    val rank = (metadata["categoryComics"] as? Map<*, *>)?.get("ranking") as? Map<*, *> ?: return null
    val cursor = when {
        rank["load"] is JsCallbackRef -> false
        rank["loadWithNext"] is JsCallbackRef -> true
        else -> return null
    }
    val periods = ComicMapping.optionGroups(listOf(rank)).firstOrNull()?.options
        ?.filterKeys { it.isNotBlank() }.orEmpty()
    return if (periods.isEmpty()) null else RankingSpec(periods, cursor)
}

/** Page numbers start at one. Cursor loaders take null on the first request, then the exact token returned. */
suspend fun ComicSource.rankingPage(period: String, page: Int, next: String?): RankingPage {
    val spec = requireNotNull(rankingSpec()) { "该源没有可用的排行榜" }
    require(period in spec.periods) { "该源不支持所选排行周期" }
    val operation = browseOperation("rank", period, page, spec.cursorPaging, next)
    val position: Any? = if (spec.cursorPaging) next else page
    val result = ComicMapping.page(invokeSourceData(operation, listOf(period, position)), key)
    val continuation = browsePage(spec.cursorPaging, page, next, result.next, emptyList(),
        result.maxPage, result.comics.isNotEmpty())
    return result.copy(next = continuation.next)
}
