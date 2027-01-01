package com.github.gwx90.revenera.core.model

import java.util.concurrent.CancellationException
import kotlin.random.Random

data class RuleBookKey(val sourceKey: String, val id: String)
data class RuleChapter(val id: String?, val ep: Int, val group: Int?)
val Comic.ruleKey get() = RuleBookKey(sourceKey, id)

/** The production Kotlin reference for shared rules v1. All result indices are zero-based. */
sealed class ContentRules {
    companion object {
        const val CANDIDATE_LIMIT = 24
        const val DISPLAY_COUNT = 10
    }

    open fun dailyCandidates(
        wave: List<RuleBookKey>, selected: List<RuleBookKey>, allowed: List<String>, seed: Int,
    ): List<Int> {
        val seen = selected.toMutableSet()
        val remaining = (CANDIDATE_LIMIT - seen.size).coerceAtLeast(0)
        return wave.indices.shuffled(Random(seed)).asSequence()
            .filter { wave[it].sourceKey in allowed && seen.add(wave[it]) }
            .take(remaining).toList()
    }

    open fun dailyEligible(
        books: List<Comic>, allowed: List<String>, blocked: List<String>, previous: List<RuleBookKey>,
    ): List<Int> {
        val words = blocked.filterNot(String::isBlank)
        return books.indices.filter { i ->
            val comic = books[i]
            val values = listOf(comic.title, comic.subtitle.orEmpty(), comic.description) + comic.tags
            comic.sourceKey in allowed && !comic.isLocal && comic.id.isNotBlank() && comic.title.isNotBlank() &&
                words.none { word -> values.any { it.contains(word, ignoreCase = true) } }
        }.sortedBy { books[it].ruleKey in previous }
    }

    open fun dailyPicks(
        ordered: List<RuleBookKey>, read: List<RuleBookKey>, downloaded: List<RuleBookKey>,
    ): List<Int> = ordered.indices.filter { ordered[it] !in read && ordered[it] !in downloaded }.take(DISPLAY_COUNT)

    open fun searchSources(available: List<String>, selected: List<String>?): List<String> =
        selected?.distinct()?.filter { it in available } ?: available

    open fun searchKeyword(source: String, keyword: String, language: LanguageFilter): String {
        if (language == LanguageFilter.NONE || source != "nhentai" && source != "ehentai") return keyword
        val text = keyword.trim()
        if (text.isEmpty() || text.contains("language:")) return text
        return "$text language:${language.key}"
    }

    open fun searchSelection(defaults: List<String>, initial: List<String>): List<String> =
        if (defaults.isEmpty()) initial else defaults.mapIndexed { index, value ->
            initial.getOrNull(index)?.takeIf { it.isNotBlank() } ?: value
        }

    open fun searchHasMore(
        cursorPaged: Boolean, next: String?, page: Int, maxPage: Int?, hasItems: Boolean,
    ): Boolean = if (cursorPaged) !next.isNullOrBlank() else maxPage?.let { page < it } ?: hasItems

    /** Group and episode ordinals are one-based. A removed ID must not resume another chapter. */
    open fun locateChapter(chapters: List<RuleChapter>, id: String?, ep: Int, group: Int?): Int? {
        if (chapters.isEmpty()) return null
        if (id != null) {
            val matches = chapters.indices.filter { chapters[it].id.orEmpty() == id }
            return matches.singleOrNull() ?: matches.firstOrNull { chapters[it].group == group }
        }
        val index = ep.coerceAtLeast(1) - 1
        if (group == null) return index.coerceAtMost(chapters.lastIndex)
        // Prefer group-local numbering. Older history can contain a flat position.
        return chapters.indices.firstOrNull { chapters[it].group == group && chapters[it].ep == index + 1 }
            ?: index.takeIf { chapters.getOrNull(it)?.group == group }
            ?: chapters.indices.lastOrNull { chapters[it].group == group } ?: 0
    }
}

internal object KotlinContentRules : ContentRules()

internal class ContentRuleRollout(initial: ContentRules) {
    @Volatile private var active = initial

    fun <T> evaluate(calculate: ContentRules.() -> T): T {
        val backend = active
        if (backend === KotlinContentRules) return backend.calculate()
        try {
            return backend.calculate()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LinkageError) {
            // Missing or mismatched bindings. Keep this process on the Kotlin reference.
        } catch (_: Exception) {
            // Never log a user's inputs from a native error.
        }
        active = KotlinContentRules
        return KotlinContentRules.calculate()
    }
}

private val rollout = ContentRuleRollout(platformContentRules)

/** Keep all I/O, random seed creation and side effects outside this retryable pure calculation. */
fun <T> withContentRules(calculate: ContentRules.() -> T): T = rollout.evaluate(calculate)
