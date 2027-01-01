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

private fun RuleBookKey.native() = NativeKey(sourceKey, id)

internal val platformContentRules: ContentRules = RustContentRules

private object RustContentRules : ContentRules() {
    override fun dailyCandidates(
        wave: List<RuleBookKey>, selected: List<RuleBookKey>, allowed: List<String>, seed: Int,
    ) = nativeCandidates(wave.map { it.native() }, selected.map { it.native() }, allowed, seed)

    override fun dailyEligible(
        books: List<Comic>, allowed: List<String>, blocked: List<String>, previous: List<RuleBookKey>,
    ) = nativeEligible(books.map {
        NativeComic(it.ruleKey.native(), it.title, it.subtitle.orEmpty(), it.description, it.tags)
    }, allowed, blocked, previous.map { it.native() })

    override fun dailyPicks(
        ordered: List<RuleBookKey>, read: List<RuleBookKey>, downloaded: List<RuleBookKey>,
    ) = nativePicks(ordered.map { it.native() }, read.map { it.native() }, downloaded.map { it.native() })

    override fun searchSources(available: List<String>, selected: List<String>?) = nativeSources(available, selected)

    override fun searchKeyword(source: String, keyword: String, language: LanguageFilter) =
        nativeKeyword(source, keyword, language.key)

    override fun searchSelection(defaults: List<String>, initial: List<String>) = nativeSelection(defaults, initial)

    override fun searchHasMore(
        cursorPaged: Boolean, next: String?, page: Int, maxPage: Int?, hasItems: Boolean,
    ) = nativeMore(cursorPaged, next, page, maxPage, hasItems)

    override fun locateChapter(chapters: List<RuleChapter>, id: String?, ep: Int, group: Int?) =
        nativeLocate(chapters.map { NativeChapter(it.id, it.ep, it.group) }, id, ep, group)
}
