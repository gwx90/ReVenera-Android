package com.github.gwx90.revenera.feature.details.data

import com.github.gwx90.revenera.core.rustbridge.browsePage

/** Only successful responses advance this snapshot. Retries retain the previous cursor and page. */
data class BrowseProgress(
    val next: String? = null,
    val more: Boolean = false,
    val maxPage: Int? = null,
    private val recent: List<String> = emptyList(),
) {
    fun accept(
        page: Int, cursorPaging: Boolean, result: PageResult,
        hasItems: Boolean = result.comics.isNotEmpty() || result.blocks.any { it.comics.isNotEmpty() },
    ): BrowseProgress {
        val limit = result.maxPage?.takeIf { it >= 0 } ?: maxPage
        val plan = browsePage(cursorPaging, page, next, result.next, recent, limit, hasItems)
        val cursor = plan.next
        return BrowseProgress(cursor, plan.more, limit, if (cursor == null) emptyList() else recent.takeLast(31) + cursor)
    }
}
