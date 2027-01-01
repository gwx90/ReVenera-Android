package com.github.gwx90.revenera.feature.details.data

import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef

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
    require(page >= 1) { "排行页码无效" }
    if (!spec.cursorPaging) {
        require(next == null) { "页码排行不接受游标" }
        val raw = invokeSourceData("categoryComics.ranking.load", listOf(period, page))
        return ComicMapping.page(raw, key).copy(next = null)
    }
    require(if (page == 1) next == null else !next.isNullOrBlank()) { "排行游标无效" }
    val raw = invokeSourceData("categoryComics.ranking.loadWithNext", listOf(period, next))
    val result = ComicMapping.page(raw, key)
    return result.copy(next = result.next?.takeIf { token -> token.isNotBlank() && token != next })
}
