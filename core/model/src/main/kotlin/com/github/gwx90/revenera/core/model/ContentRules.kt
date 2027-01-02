package com.github.gwx90.revenera.core.model

import com.github.gwx90.revenera.core.rustbridge.RuleBookKey as NativeKey
import com.github.gwx90.revenera.core.rustbridge.RuleChapter as NativeChapter
import com.github.gwx90.revenera.core.rustbridge.RuleComic as NativeComic
import com.github.gwx90.revenera.core.rustbridge.dailyCandidates as nativeCandidates
import com.github.gwx90.revenera.core.rustbridge.dailyEligible as nativeEligible
import com.github.gwx90.revenera.core.rustbridge.dailyPicks as nativePicks
import com.github.gwx90.revenera.core.rustbridge.locateChapter as nativeLocate
import com.github.gwx90.revenera.core.rustbridge.searchHasMore as nativeMore
import com.github.gwx90.revenera.core.rustbridge.searchKeyword as nativeKeyword
import com.github.gwx90.revenera.core.rustbridge.searchSelection as nativeSelection
import com.github.gwx90.revenera.core.rustbridge.searchSources as nativeSources
import com.github.gwx90.revenera.core.rustbridge.sourceIsLink
import com.github.gwx90.revenera.core.rustbridge.sourceSettingValid
import com.github.gwx90.revenera.core.rustbridge.sourceTagQuery
import com.github.gwx90.revenera.core.rustbridge.sourceVisible

data class RuleBookKey(val sourceKey: String, val id: String)
data class RuleChapter(val id: String?, val ep: Int, val group: Int?)
val Comic.ruleKey get() = RuleBookKey(sourceKey, id)

private fun RuleBookKey.native() = NativeKey(sourceKey, id)

private fun Comic.native() = NativeComic(ruleKey.native(), title, subtitle.orEmpty(), description, tags)

/** Android adapter for shared rules v1. Indices refer to the input snapshot, starting at zero. */
object ContentRules {
    // Bound source sampling and cache reads before sending books to the core.
    const val CANDIDATE_LIMIT = 24
    const val DISPLAY_COUNT = 10

    fun dailyCandidates(
        wave: List<RuleBookKey>, selected: List<RuleBookKey>, allowed: List<String>, seed: Int,
    ) = nativeCandidates(wave.map { it.native() }, selected.map { it.native() }, allowed, seed)

    fun dailyEligible(
        books: List<Comic>, allowed: List<String>, blocked: List<String>, previous: List<RuleBookKey>,
    ) = nativeEligible(books.map { it.native() }, allowed, blocked, previous.map { it.native() })

    fun visibleBooks(books: List<Comic>, blocked: List<String>, label: (String) -> String): List<Comic> {
        if (blocked.isEmpty() || books.isEmpty()) return books
        val rows = books.map { book ->
            val labels = book.tags.mapNotNull { tag -> label(tag).takeIf { it != tag } }
            book.native().copy(tags = book.tags + labels)
        }
        return sourceVisible(rows, blocked).map(books::get)
    }

    fun isSourceLink(input: String): Boolean = sourceIsLink(input)

    fun validSourceInput(pattern: String, value: String): Boolean? = sourceSettingValid(pattern, value)

    fun dailyPicks(
        ordered: List<RuleBookKey>, read: List<RuleBookKey>, downloaded: List<RuleBookKey>,
    ) = nativePicks(ordered.map { it.native() }, read.map { it.native() }, downloaded.map { it.native() })

    fun searchSources(available: List<String>, selected: List<String>?) = nativeSources(available, selected)

    fun searchKeyword(source: String, keyword: String, language: LanguageFilter) =
        nativeKeyword(source, keyword, language.key)

    fun tagQuery(query: String, namespace: String?, key: String, replacement: String?) =
        sourceTagQuery(query, namespace.orEmpty(), key, replacement)

    fun searchSelection(defaults: List<String>, initial: List<String>) = nativeSelection(defaults, initial)

    fun searchHasMore(
        cursorPaged: Boolean, next: String?, page: Int, maxPage: Int?, hasItems: Boolean,
    ) = nativeMore(cursorPaged, next, page, maxPage, hasItems)

    fun locateChapter(chapters: List<RuleChapter>, id: String?, ep: Int, group: Int?) =
        nativeLocate(chapters.map { NativeChapter(it.id, it.ep, it.group) }, id, ep, group)
}
