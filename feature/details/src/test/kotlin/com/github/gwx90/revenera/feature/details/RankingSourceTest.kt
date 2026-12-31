package com.github.gwx90.revenera.feature.details

import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.feature.details.data.rankingPage
import com.github.gwx90.revenera.feature.details.data.rankingSpec
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RankingSourceTest {
    private val env = DetailsTestEnvironment(ApplicationProvider.getApplicationContext())

    @After fun close() = env.close()

    private suspend fun install(key: String, ranking: String) = env.manager.install("""
        class Rank extends ComicSource {
            key = '$key'; name = 'Rank'; version = '1.0.0';
            categoryComics = { ranking: { $ranking } };
        }
    """.trimIndent(), "$key.js")

    @Test fun preservesSourcePeriodKeysAndUsesPagesWhenBothLoadersExist() = runBlocking {
        val source = install("pages", """
            options: ['day-今日', 'week:22-本週-專題'],
            load(period, page) {
                return {comics:[{id:'42', title:period+'/'+page, sourceKey:'other'}], maxPage:3, next:'ignored'};
            },
            loadWithNext() { throw Error('wrong loader') }
        """)
        val spec = requireNotNull(source.rankingSpec())
        assertFalse(spec.cursorPaging)
        assertEquals(listOf("day" to "今日", "week:22" to "本週-專題"), spec.periods.toList())
        val page = source.rankingPage("week:22", 2, null)
        assertEquals("week:22/2", page.comics.single().title)
        assertEquals("pages", page.comics.single().sourceKey)
        assertEquals(3, page.maxPage)
        assertNull(page.next)
    }

    @Test fun cursorStartsAtNullPassesOpaqueTokenAndStopsOnRepeatOrBlank() = runBlocking {
        val source = install("tokens", """
            options: ['hours-小时榜'],
            loadWithNext(period, cursor) {
                return {comics:[{id:'42', title:period+'/'+cursor}], next: cursor==='end' ? ' ' : 'abc+1/='};
            }
        """)
        assertTrue(requireNotNull(source.rankingSpec()).cursorPaging)
        val first = source.rankingPage("hours", 1, null)
        assertEquals("hours/null", first.comics.single().title)
        assertEquals("abc+1/=", first.next)
        val second = source.rankingPage("hours", 2, first.next)
        assertEquals("tokens", second.comics.single().sourceKey)
        assertEquals("hours/abc+1/=", second.comics.single().title)
        assertNull(second.next)
        assertNull(source.rankingPage("hours", 3, "end").next)
    }

    @Test fun unsupportedPeriodsAndInvalidPagingNeverInvokeTheScript() = runBlocking {
        assertNull(install("noload", "options:['week-热门'], load:true").rankingSpec())
        assertNull(install("empty", "options:[], load() {}").rankingSpec())
        assertNull(install("blank", "options:['   -空白'], load() {}").rankingSpec())
        val pages = install("pages", "options:['day-今日'], load() { globalThis.called=true; }")
        val cursors = install("tokens", "options:['day-今日'], loadWithNext() { globalThis.called=true; }")
        suspend fun rejected(block: suspend () -> Unit) {
            assertTrue(runCatching { block() }.exceptionOrNull() is IllegalArgumentException)
        }
        rejected { pages.rankingPage("week", 1, null) }
        rejected { pages.rankingPage("day", 0, null) }
        rejected { pages.rankingPage("day", 2, "cursor") }
        rejected { cursors.rankingPage("day", 1, "cursor") }
        rejected { cursors.rankingPage("day", 2, null) }
        rejected { cursors.rankingPage("day", 2, " ") }
        assertEquals("undefined", env.manager.evaluateDebugJs("typeof globalThis.called"))
    }
}
