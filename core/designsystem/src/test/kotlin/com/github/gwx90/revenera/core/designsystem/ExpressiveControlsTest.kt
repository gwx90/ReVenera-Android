package com.github.gwx90.revenera.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpressiveControlsTest {
    private val day = lightColorScheme(primary = Color.Blue, surface = Color.White)
    private val night = darkColorScheme(primary = Color.Cyan, surface = Color.Black)

    @Test
    fun dockReservesAnAlignedSearchAndKeepsTapTargetsAtFractionalDensities() {
        with(Density(1f)) {
            assertEquals(DockWidths(12.dp, 64.dp, 56.dp, 32.dp), dockWidths(360, 4, true))
            assertEquals(DockWidths(12.dp, 64.dp, 69.dp, 32.dp), dockWidths(412, 4, true))
            assertEquals(DockWidths(12.dp, 0.dp, 74.dp, 32.dp), dockWidths(360, 4, false))
        }
        with(Density(2.625f)) {
            val sizes = dockWidths(840, 5, true)
            assertEquals(0.dp, sizes.margin)
            assertEquals(0.dp, sizes.expansion)
            assertEquals(167, sizes.search.roundToPx())
            assertEquals(630, (sizes.button * 5).roundToPx())
        }
    }

    @Test
    fun largeDockLabelsBorrowMarginBeforeShrinkingTapTargets() {
        with(Density(1f, 2f)) {
            // With full margins the four-tab dock would have only 24..38dp for the label.
            for (width in 320..334) {
                val sizes = dockWidths(width, 4, true)
                assertTrue(sizes.button >= 48.dp)
                assertEquals(40.dp, sizes.expansion)
                assertEquals(64.dp, sizes.search)
                assertEquals(((width - 312) / 2).dp, sizes.margin)
                assertEquals(width.dp, sizes.margin * 2 + sizes.button * 4 + sizes.expansion + sizes.search + 16.dp)
            }
            assertEquals(DockWidths(12.dp, 64.dp, 54.dp, 40.dp), dockWidths(360, 4, true))
            assertEquals(DockWidths(0.dp, 64.dp, 48.dp, 0.dp), dockWidths(320, 5, true))
        }
    }

    @Test
    fun sourceFanSharesTheSameOpeningAndClosingFrameAcrossAnchorAndPopup() {
        var menu = 0f
        val progress = { menu }
        val anchor = { sourceFanSpread(false, progress) }
        val popup = { sourceFanSpread(false, progress) }
        for (fraction in listOf(0f, .25f, .7f, 1f, .8f, .4f, 0f)) {
            menu = fraction
            assertEquals(fraction, anchor(), 0f)
            assertEquals(anchor(), popup(), 0f)
        }
    }

    @Test
    fun sourceFanFollowsLiveMenuProgressThroughReversalsWithoutRetainingThePeak() {
        var menu = 0f
        val draw = { sourceFanSpread(false) { menu } }
        for (fraction in listOf(0f, .6f, .3f, .7f, 1f, .5f, .8f, 0f)) {
            menu = fraction
            assertEquals(fraction, draw(), 0f)
        }
    }

    @Test
    fun reducedMotionKeepsSourceFanStillWithoutReadingProgress() {
        assertEquals(0f, sourceFanSpread(true) { error("Reduced motion read progress") }, 0f)
    }

    @Test
    fun coverKeysDistinguishOriginSegmentsAndOccurrencesWithoutListIndices() {
        val id = "书/卷:1?#%2F+"
        val daily = sharedCoverKey("home.daily", "x:y", id)
        assertEquals(daily, sharedCoverKey("home.daily", "x:y", id, 0))
        assertNotEquals(daily, sharedCoverKey("home.resume", "x:y", id))
        assertNotEquals(daily, sharedCoverKey("home.daily", "x:y", id, 1))
        assertNotEquals(daily, sharedCoverKey("home.daily", "x", "y:$id"))
        assertNotEquals(daily, sharedCoverKey("home.daily:x", "y", id))
    }

    @Test
    fun farthestCornerIsCoveredEvenOffCentre() {
        assertEquals(100f, revealRadius(Offset(40f, 20f), Size(100f, 100f)), 0.001f)
        assertEquals(50f, revealRadius(Offset(30f, 40f), Size(60f, 80f)), 0.001f)
    }

    @Test
    fun noSnapshotForDisabledOrUnchangedThemeAndCaptureLossFallsBack() = runBlocking {
        val state = ThemeRevealState(day)
        var attempts = 0
        suspend fun switch(enabled: Boolean, to: ColorScheme) {
            state.switch(to, enabled, capture = {
                attempts++
                error("Surface disappeared")
            }) { error("No bitmap to animate") }
            assertEquals(to, state.displayed)
            assertNull(state.frame)
        }
        switch(false, night)
        switch(true, night)
        assertEquals(0, attempts)
        switch(true, day)
        assertEquals(1, attempts)
    }

    // Reference only. JVM unit tests have no Android pixel buffer.
    private fun snapshot() = Proxy.newProxyInstance(
        ImageBitmap::class.java.classLoader, arrayOf(ImageBitmap::class.java),
    ) { proxy, method, args ->
        check(method.name == "equals") { "Unexpected bitmap access: " + method.name }
        proxy === args.single()
    } as ImageBitmap

    @Test
    fun pendingCaptureKeepsEntirePaletteAndCannotOverwriteNewerChangeOrLock() = runBlocking {
        val state = ThemeRevealState(day)
        // Identical primary and surface still need a switch for other colour roles.
        val next = day.copy(secondary = Color.Magenta)
        val late = CompletableDeferred<ImageBitmap>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            state.switch(night, true, { late.await() }) { error("Stale capture") }
        }
        assertSame(day, state.displayed)
        assertNull(state.frame)
        val image = snapshot()
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            state.switch(next, true, {
                assertSame(day, state.displayed)
                image
            }) { awaitCancellation() }
        }
        late.complete(snapshot())
        first.join()
        assertSame(next, state.displayed)
        assertSame(image, state.frame)
        state.clear()
        assertNull(state.frame)
        second.cancelAndJoin()
        assertSame(next, state.displayed)
    }

    @Test
    fun recordingOnlyRunsOnDemandAndCancellationDropsTheRequest() = runBlocking {
        val state = ThemeRevealState(day)
        val image = snapshot()
        var records = 0
        var copies = 0
        fun draw() = state.recordIfRequested { records++ }
        fun change(to: ColorScheme) = launch(start = CoroutineStart.UNDISPATCHED) {
            state.switch(to, true, {
                state.afterRecording {
                    assertEquals(1, records)
                    copies++
                    image
                }
            }) { assertSame(image, state.frame) }
        }

        repeat(3) { assertEquals(false, draw()) }
        val first = change(night)
        assertSame(day, state.displayed)
        assertEquals(0, copies)
        assertEquals(true, draw())
        assertEquals(false, draw())
        first.join()
        assertSame(night, state.displayed)
        assertEquals(1, copies)
        change(day).cancelAndJoin()
        assertEquals(false, draw())
        val pending = change(day)
        state.clear()
        assertEquals(false, draw())
        pending.join()
        assertNull(state.frame)
        assertSame(day, state.displayed)
        assertEquals(1, records)
        assertEquals(1, copies)
    }

    @Test
    fun pausedDuringCaptureDiscardsTheLateFrame() = runBlocking {
        val state = ThemeRevealState(day)
        val late = CompletableDeferred<ImageBitmap>()
        val task = launch(start = CoroutineStart.UNDISPATCHED) {
            state.switch(night, true, { late.await() }) { error("Animation after pause") }
        }
        state.clear()
        assertSame(night, state.displayed)
        assertNull(state.frame)
        late.complete(snapshot())
        task.join()
        assertSame(night, state.displayed)
        assertNull(state.frame)
    }

    @Test
    fun oneFramePerThemeChangeReleasedOnCompletionAndCancellation() = runBlocking {
        val image = snapshot()
        val state = ThemeRevealState(day)
        var captures = 0
        val capture = { captures++; image }
        state.switch(night, true, capture) { assertSame(image, state.frame) }
        assertEquals(1, captures)
        assertNull(state.frame)
        val switching = launch(start = CoroutineStart.UNDISPATCHED) {
            state.switch(day, true, capture) { awaitCancellation() }
        }
        assertSame(image, state.frame)
        switching.cancelAndJoin()
        assertNull(state.frame)
        assertEquals(2, captures)
        assertEquals(day, state.displayed)
    }

    @Test
    fun logoChecksEachConsecutiveGapAndRestartsAfterEight() {
        var count = 0
        repeat(8) {
            count = nextLogoTap(count, 1600)
            assertEquals(it + 1, count)
        }
        assertEquals(LogoTapCount, count)
        assertEquals(1, nextLogoTap(count, 1))
        assertEquals(1, nextLogoTap(7, 1601))
    }

    @Test
    fun searchReversesAtTheSameThreshold() {
        assertEquals(0f, searchContentAlpha(0.42f), 0f)
        assertEquals(0.5f, searchContentAlpha(0.71f), 0.001f)
        assertEquals(1f, searchContentAlpha(1f), 0.001f)
    }

    @Test
    fun endpointsAreNotIntermediateStopsAndPageOneStaysInRange() {
        val pages = steppedSliderState(12, 1..5)
        assertEquals(3, pages.steps)
        assertEquals(5f, pages.value, 0f)
        assertEquals(1f..5f, pages.trackRange)
        val single = steppedSliderState(-1, 1..1)
        assertEquals(0, single.steps)
        assertEquals(1f, single.value, 0f)
        assertEquals(18, steppedSliderState(5, 1..20).steps)
    }

    @Test
    fun repeatedTicksDoNotOverrideLongPressOrSurviveDisposal() {
        val haptics = HapticCoalescer()
        haptics.offer(ReVeneraHapticKind.LONG_PRESS)
        repeat(4) { haptics.offer(ReVeneraHapticKind.SELECT) }
        assertEquals(ReVeneraHapticKind.LONG_PRESS, haptics.drain())
        haptics.offer(ReVeneraHapticKind.TAP)
        haptics.clear()
        assertNull(haptics.drain())
        haptics.offer(ReVeneraHapticKind.SELECT)
        assertEquals(ReVeneraHapticKind.SELECT, haptics.drain())
    }
}
