package com.github.gwx90.revenera.feature.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.ReaderConfigResolver
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.feature.reader.ReaderStateMachine.Companion.tap
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderStateMachineTest {
    private val book = ReaderStateMachine(ComicChapters.Flat(linkedMapOf("c2" to "二", "c1" to "一")))

    @Test
    fun sixModesPreservePhysicalEdgesAndReverseOnlyThePageAction() {
        assertEquals(6, ReaderMode.entries.size)
        for (mode in ReaderMode.entries) {
            val left = if (mode.name.endsWith("RIGHT_TO_LEFT")) 1 else -1
            val vertical = mode.name.endsWith("TOP_TO_BOTTOM")
            val x = if (vertical) .5f else .29f
            val y = if (vertical) .29f else .5f
            assertEquals(left, tap(mode, x, y, false))
            assertEquals(-left, tap(mode, x, y, true))
            assertEquals(-left, tap(mode, 1 - x, 1 - y, false))
            assertEquals(0, tap(mode, .3f, .3f, true))
            assertEquals(0, tap(mode, .7f, .7f, false))
            assertEquals(mode == ReaderMode.CONTINUOUS_TOP_TO_BOTTOM,
                ReaderCanvas.defaultFor(mode) == ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING)
        }
    }

    @Test
    fun previousChapterOpensAtEndAndAutoNeverCrosses() {
        val first = book.resolve(0, null)
        val last = book.resolve(99, null)
        assertEquals("c2", first.id)
        assertEquals("1", first.readKey)
        assertEquals(last, book.step(first, 5, 5, 1)?.chapter)
        assertEquals(42, book.step(last, 1, 12, -1)?.pageIn(42))
        assertNull(book.step(first, 1, 5, -1))
        assertNull(book.step(last, 12, 12, 1))
        assertEquals(5, book.step(first, 4, 5, 1, auto = true)?.page)
        assertNull(book.step(first, 5, 5, 1, auto = true))
    }

    @Test
    fun directoryUsesGroupLocalPositionsEvenForRepeatedSourceIds() {
        val grouped = ReaderStateMachine(ComicChapters.Grouped(linkedMapOf(
            "A" to linkedMapOf("a" to "A1", "b" to "A2"),
            "B" to linkedMapOf("a" to "B1", "b" to "B2"),
        )))
        val first = grouped.resolve(1, 2)
        assertEquals("B1", first.title)
        assertEquals("2-1", first.readKey)
        assertEquals(first, grouped.resolve(0, 2))
        assertEquals(first, grouped.resolve(3, 2)) // Saved before positions became group-local.
        assertEquals("B2", grouped.resolve(5, 2).title)
        assertEquals("A1", grouped.resolve(1, 3).title)
        val next = checkNotNull(grouped.adjacent(first, 1))
        assertEquals("2-2", next.chapter.readKey)
        assertEquals(1, next.pageIn(8))
        assertEquals(8, grouped.adjacent(next.chapter, -1)?.pageIn(8))
        assertNull(grouped.adjacent(first, -1))
        assertNull(grouped.adjacent(grouped.resolve(2, 1), 1))
        assertEquals(1, ReaderStateMachine(null).chapters.single().ep)
    }

    @Test
    fun continuousPullIgnoresFlingsAndDirectionChangesClearTheDistance() {
        for (mode in ReaderMode.entries.filter { it.isContinuous }) {
            var signals = 0
            val motion = ReaderMotion(mode) { signals++ }
            fun drag(distance: Float, source: NestedScrollSource = NestedScrollSource.UserInput) {
                val delta = when {
                    mode.vertical -> Offset(0f, -distance)
                    mode.rtl -> Offset(distance, 0f)
                    else -> Offset(-distance, 0f)
                }
                motion.onPreScroll(delta, source)
                motion.onPostScroll(Offset.Zero, delta, source)
            }
            drag(400f, NestedScrollSource.SideEffect)
            drag(159f)
            assertEquals(0, motion.release())
            assertEquals(0, signals)
            drag(80f)
            drag(80f)
            assertEquals(1, signals)
            drag(20f)
            drag(-160f)
            drag(160f)
            assertEquals(1, signals)
            assertEquals(1, motion.release())
            drag(120f)
            drag(-160f)
            assertEquals(-1, motion.release())
            assertEquals(0, motion.release())
            assertEquals(2, signals)
        }
    }

    @Test
    fun zoomUsesFocalPointAndClampsPanAndScale() {
        ReaderMode.entries.forEach { mode ->
            val motion = ReaderMotion(mode)
            val size = Size(120f, 200f)
            motion.transform(size, Offset.Zero, ReaderStateMachine.ZOOM, Offset.Zero)
            assertEquals(Offset(45f, 75f), motion.offset)
            motion.transform(size, Offset.Zero, 99f, Offset(5000f, 5000f))
            val cap = if (mode.isGallery) 10f else 2.5f
            assertEquals(cap, motion.scale)
            assertEquals(60f * (cap - 1), motion.offset.x)
            motion.reset()
            assertEquals(1f, motion.scale)
            assertEquals(Offset.Zero, motion.offset)
        }
    }

    @Test
    fun preloadWindowSkipsTheCurrentPageAndClipsAtBothEnds() {
        assertEquals(listOf(4, 2, 5, 1, 6, 7), ReaderStateMachine.preloadWindow(3, 20).toList())
        assertEquals(setOf(9), ReaderStateMachine.preloadWindow(10, 10, 0))
        assertEquals((2..17).toSet(), ReaderStateMachine.preloadWindow(1, 20, 100))
        assertTrue(ReaderStateMachine.preloadWindow(1, 1).isEmpty())
    }

    @Test
    fun settingsAreBoundedBeforeOpeningAChapter() {
        val resolver = ReaderConfigResolver()
        val settings = AppSettings(preloadImageCount = 99, autoPageTurningInterval = -1)
        val config = resolver.readerConfig(settings, "id", "demo")
        assertEquals(16, config.preload)
        assertEquals(1, config.seconds)
        assertEquals(20, resolver.readerConfig(settings.copy(autoPageTurningInterval = 21), "id", "demo").seconds)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun chapterCloseCancelsRunningAndQueuedPreloadsAndVisibleRequests() = runTest {
        val active = mutableSetOf<String>()
        val pages = ChapterPages(this, (1..16).map { ComicImage("$it") }) {
            active += it.url
            try {
                awaitCancellation()
            } finally {
                active -= it.url
            }
        }
        pages.bind(1) { error("A cancelled load must not display") }
        pages.preload(1, 16)
        runCurrent()
        assertEquals(setOf("1", "2", "3", "4"), active)
        pages.close()
        runCurrent()
        assertTrue(active.isEmpty())
    }
}
