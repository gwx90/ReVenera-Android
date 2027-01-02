package com.github.gwx90.revenera

import android.content.Intent
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.github.gwx90.revenera.core.jsengine.SourceHost
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ContentRules
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.LanguageFilter
import com.github.gwx90.revenera.core.model.ProgressDirectory
import com.github.gwx90.revenera.core.model.ReaderRules
import com.github.gwx90.revenera.core.model.RuleBookKey
import com.github.gwx90.revenera.core.model.RuleChapter
import com.github.gwx90.revenera.core.model.ruleKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in with compatibility/emulator.sh on a new, offline emulator only. */
class SharedCoreDeviceTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()

    @Test fun packagedRulesAndSources() {
        val phase = InstrumentationRegistry.getArguments().getString("rulesPhase")
        assumeTrue(phase != null)
        require(phase == "install" || phase == "restore")
        // Exercise content and resume rules before the activity can load the layout bridge.
        verifyRules()

        val intent = Intent(instrument.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        // Match HomeAcceptanceTest on software emulators. The activity can
        // be ready before the whole Compose window becomes idle.
        val launch = instrument.addMonitor(MainActivity::class.java.name, null, false)
        val activity = try {
            instrument.targetContext.startActivity(intent)
            checkNotNull(launch.waitForActivityWithTimeout(240_000)) as MainActivity
        } finally {
            instrument.removeMonitor(launch)
        }
        try {
            runBlocking { verifySources(activity, restoring = phase == "restore") }
        } finally {
            instrument.runOnMainSync { activity.finish() }
        }
        instrument.sendStatus(0, Bundle().apply { putString("verifiedRules", phase) })
    }

    private fun verifyRules() {
        val a = RuleBookKey("a", "1")
        val b = RuleBookKey("b", "1")
        val held = RuleBookKey("a", "keep")
        val wave = listOf(
            a, b, RuleBookKey("b", "2"), RuleBookKey("a", "2"),
            a, RuleBookKey("a", "3"), held, RuleBookKey("off", "2"),
        )
        val allowed = listOf("a", "b")
        val candidates = ContentRules.dailyCandidates(wave, listOf(held), allowed, 42)
        assertEquals(listOf(4, 3, 2, 5, 1), candidates)
        val books = candidates.map { Comic(wave[it].id, "漫画", wave[it].sourceKey) }
        val order = ContentRules.dailyEligible(books, allowed, emptyList(), listOf(a))
        assertEquals(listOf(1, 2, 3, 4, 0), order)
        val keys = order.map { books[it].ruleKey }
        val picks = ContentRules.dailyPicks(keys, listOf(wave[3]), listOf(wave[2]))
        assertEquals(listOf(wave[5], b, a), picks.map(keys::get))
        assertEquals(listOf("b", "a"), ContentRules.searchSources(allowed, listOf("b", "a", "off", "a")))
        assertEquals(listOf("day"), ContentRules.searchSelection(listOf("day"), listOf("")))
        assertEquals("风 language:chinese", ContentRules.searchKeyword("nhentai", "风", LanguageFilter.CHINESE))
        check(!ContentRules.searchHasMore(true, null, 1, 3, true))
        check(ContentRules.searchHasMore(false, null, 1, 3, false))
        val chapters = listOf(RuleChapter("007", 1, 1), RuleChapter("007", 1, 2))
        assertEquals(1, ContentRules.locateChapter(chapters, "007", 1, 2))
        check(ContentRules.locateChapter(chapters, "removed", 1, 2) == null)
        val grouped = listOf("A" to "007", "B" to "007")
        check(ReaderRules.portableChapter(grouped, ReaderRules.identity("", "007")) == null)
        assertEquals(1, ReaderRules.portableChapter(grouped, ReaderRules.identity("B", "007")))
        val reordered = ComicChapters.Grouped(linkedMapOf(
            "B" to linkedMapOf("007" to "Second"), "A" to linkedMapOf("007" to "First"),
        ))
        val upper = HistoryRecord("1", "Book", "", 1L, "source", page = 2, chapterGroup = 1, eid = "007", groupName = "A")
        val lower = upper.copy(page = 3, chapterGroup = 2, groupName = "B")
        assertEquals(mapOf((1 to 1) to 3, (2 to 1) to 2), ProgressDirectory(reordered).savedPages(listOf(lower, upper)))
    }

    private suspend fun verifySources(activity: MainActivity, restoring: Boolean) {
        val manager = activity.comicSourceManager
        manager.initialize()

        suspend fun source(key: String, file: String): SourceHost {
            val script = instrument.context.assets.open(file).bufferedReader().use { it.readText() }
            if (restoring) {
                val saved = checkNotNull(manager.find(key))
                check(saved.filePath.readText() == script)
                return saved
            }
            check(manager.find(key) == null)
            return manager.install(script, file)
        }

        suspend fun first(host: SourceHost): Map<*, *> {
            val page = host.sourceRequest("search.load", listOf("风", emptyList<String>(), 1)) as Map<*, *>
            return (page["comics"] as List<*>).first() as Map<*, *>
        }

        val a = source("b2_local", "source.js")
        val b = source("b2_other", "second.js")
        if (!restoring) {
            check(a.sourceRequest("isLogged") == false)
            check(a.sourceRequest("account.login", listOf("fixture", "accept")) == true)
        }
        // The second process must reopen both scripts and only the first source's login.
        check(a.sourceRequest("isLogged") == true && b.sourceRequest("isLogged") == false)
        val book = first(a)
        val other = first(b)
        check(book["id"] == "007" && other["id"] == "007" && book["title"] != other["title"])
        val ranking = a.sourceRequest("categoryComics.ranking.load", listOf("day", 1)) as Map<*, *>
        check((ranking["comics"] as List<*>).size == 1)
        val chapter = a.sourceRequest("comic.loadEp", listOf("007", "e/2")) as Map<*, *>
        check((chapter["images"] as List<*>).size == 2)
        if (restoring) {
            a.sourceRequest("account.logout")
            check(a.sourceRequest("isLogged") == false)
            check(manager.remove(b.key) && manager.remove(a.key))
        }
    }
}
