package com.github.gwx90.revenera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.designsystem.ContinueReadingBook
import com.github.gwx90.revenera.core.designsystem.HomeLogoMark
import com.github.gwx90.revenera.core.designsystem.LibraryEntry
import com.github.gwx90.revenera.core.designsystem.LibraryStrip
import com.github.gwx90.revenera.core.designsystem.LocalHomeLogoBadge
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.RecentReadingBook
import com.github.gwx90.revenera.core.designsystem.SourceShortcut
import java.time.Duration
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp-port")
class HomeShortcutsTest {
    @After
    fun finishPostedComposeFrames() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun shortcutsChangeOnFirstDownInsideScrollAndRecoverOnSlopOrCancel() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val clicks = mutableListOf<String>()
            host.get().setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CompositionLocalProvider(LocalHomeLogoBadge provides {
                        Text("徽", Modifier.size(40.dp).testTag("badge"))
                    }) {
                        HomeLogoMark { clicks += "解锁" }
                    }
                    SourceShortcut(listOf("源"), 0, { clicks += "漫画源" })
                    LibraryStrip(listOf(0, 0, 0, 0), { clicks += it.name })
                    ContinueReadingBook("封面书", "", null, { clicks += "打开" }, { clicks += "续读" }) {
                        Text("封面")
                    }
                    Spacer(Modifier.height(900.dp))
                }
            }
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(Duration.ofMillis(64))
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val view = root as View
            fun capture(): Bitmap {
                Snapshot.sendApplyNotifications()
                root.measureAndLayoutForTest()
                return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                    view.draw(Canvas(it))
                }
            }
            fun bounds(label: String) = root.semanticsOwner.getAllSemanticsNodes(true).single {
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } ||
                    label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }.boundsInRoot
            fun center(label: String) = bounds(label).center
            var down = 0L
            fun send(action: Int, at: Offset) {
                val time = SystemClock.uptimeMillis()
                if (action == MotionEvent.ACTION_DOWN) down = time
                val event = MotionEvent.obtain(down, time, action, at.x, at.y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
            }
            fun settle() = repeat(45) { main.idleFor(Duration.ofMillis(16)) }
            settle() // Finish the one-shot page turn before comparing press and cancel frames.
            val rest = capture()
            val badge = root.semanticsOwner.getAllSemanticsNodes(false).single {
                it.config.getOrNull(SemanticsProperties.TestTag) == "badge"
            }
            val density = view.resources.displayMetrics.density
            assertEquals(40f * density, badge.boundsInRoot.width, 1f)
            fun logo() = root.semanticsOwner.getAllSemanticsNodes(true).single {
                "ReVenera" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            assertEquals(48f * density, logo().boundsInRoot.width, 1f)
            for (label in listOf("ReVenera", "漫画源", "历史", "本地", "追更", "图收", "封面书", "继续阅读")) {
                val at = center(label)
                send(MotionEvent.ACTION_DOWN, at)
                val pressed = capture()
                assertFalse("$label must react before the tap timeout", rest.sameAs(pressed))
                if (label == "本地") {
                    // Only the silhouette moves. The glyph stays upright, and the corner remains transparent.
                    val cell = bounds(label)
                    val x = cell.center.x.toInt()
                    val y = (cell.top + 37f * density).toInt()
                    val r = (12f * density).toInt()
                    fun glyph(image: Bitmap) = Bitmap.createBitmap(image, x - r, y - r, 2 * r, 2 * r)
                    assertTrue(glyph(rest).sameAs(glyph(pressed)))
                    val corner = (30f * density).toInt()
                    assertEquals(rest.getPixel(cell.left.toInt(), y), pressed.getPixel(x - corner, y - corner))
                }
                if (label == "ReVenera") assertEquals(40f * density * .84f, badge.boundsInRoot.width, 1f)
                send(MotionEvent.ACTION_CANCEL, at)
                settle()
                assertTrue("$label did not reset", rest.sameAs(capture()))
            }
            val at = center("本地")
            val moved = at + Offset(40f * view.resources.displayMetrics.density, 0f)
            send(MotionEvent.ACTION_DOWN, at)
            send(MotionEvent.ACTION_MOVE, moved)
            settle()
            assertTrue("Slop must reset before UP", rest.sameAs(capture()))
            send(MotionEvent.ACTION_CANCEL, moved)
            assertTrue(clicks.isEmpty())
            send(MotionEvent.ACTION_DOWN, at)
            send(MotionEvent.ACTION_UP, at)
            assertEquals(listOf("LOCAL"), clicks)
        }
    }

    @Test
    fun logoProgressExpiresAndOnlyTheEighthTapUnlocks() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            var unlocks = 0
            val enabled = mutableStateOf(true)
            val advance = host.get().render {
                HomeLogoMark(onEasterEggUnlocked = if (enabled.value) ({ unlocks++ }) else null)
            }
            advance(32)
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun logo() = root.semanticsOwner.getAllSemanticsNodes(true).single {
                "ReVenera" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }.config
            fun tapLogo() {
                assertTrue(logo()[SemanticsActions.OnClick].action!!.invoke())
                advance(32)
            }
            tapLogo()
            assertEquals("1 / 8", logo()[SemanticsProperties.StateDescription])
            advance(1700)
            assertFalse(SemanticsProperties.StateDescription in logo())
            repeat(7) { tapLogo() }
            assertEquals("7 / 8", logo()[SemanticsProperties.StateDescription])
            assertEquals(0, unlocks)
            tapLogo()
            assertEquals(1, unlocks)
            assertFalse(SemanticsProperties.StateDescription in logo())
            enabled.value = false
            advance(32)
            assertFalse(SemanticsActions.OnClick in logo())
        }
    }

    @Test
    fun fourCountsBookActionsAndSourcePreviewHaveIndependentSingleFeedback() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val events = mutableListOf<String>()
            val haptics = object : ReVeneraHaptics {
                override fun tap() { events += "tap" }
                override fun longPress() { events += "long" }
                override fun select() = error("Unexpected selection")
            }
            val recent = mutableStateOf(emptyList<RecentReadingBook>())
            val counts = mutableStateOf(listOf(9, 2, 0, 17))
            val sources = mutableStateOf(emptyList<String>())
            val advance = host.get().render {
                CompositionLocalProvider(LocalReVeneraHaptics provides haptics, LocalReduceMotion provides true) {
                    Column {
                        SourceShortcut(sources.value, 2, { events += "sources" })
                        LibraryStrip(counts.value, { events += it.name })
                        ContinueReadingBook("漫画", "第 3 话", 0.5f, { events += "open" }, { events += "resume" },
                            recent = recent.value) {
                            Text("封面")
                        }
                    }
                }
            }
            advance(80)
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun action(label: String) = root.semanticsOwner.getAllSemanticsNodes(true).single {
                SemanticsActions.OnClick in it.config &&
                    (it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } ||
                        label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty())
            }
            fun button(label: String) = action(label).config
            fun tap(label: String, expected: String) {
                events.clear()
                assertTrue(button(label)[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(listOf("tap", expected), events)
            }
            assertFalse(SemanticsActions.OnLongClick in button("漫画源"))
            tap("漫画源", "sources")
            val labels = listOf("历史", "本地", "追更", "图收")
            labels.forEachIndexed { i, title ->
                assertEquals(counts.value[i].toString(), button(title)[SemanticsProperties.StateDescription])
                tap(title, LibraryEntry.entries[i].name)
            }
            tap("漫画", "open")
            tap("继续阅读", "resume")
            val items = listOf("甲书", "乙书").map { name ->
                RecentReadingBook(name, "第 2 话", { events += name }) { Text("封面") }
            }
            fun showRecent(count: Int) {
                recent.value = items.take(count)
                advance(80)
                advance(32)
                root.measureAndLayoutForTest()
            }
            showRecent(1)
            tap("甲书", "甲书")
            val full = action("甲书").boundsInRoot
            showRecent(2)
            val first = action("甲书").boundsInRoot
            val last = action("乙书").boundsInRoot
            val gap = 4f * host.get().resources.displayMetrics.density
            assertEquals(full.left, first.left, 1f)
            assertEquals(full.right, last.right, 1f)
            assertEquals(first.width, last.width, 1f)
            assertEquals(gap, last.left - first.right, 1f)
            assertEquals(gap, first.top - action("漫画").boundsInRoot.bottom, 1f)
            tap("乙书", "乙书")
            showRecent(0)
            tap("继续阅读", "resume")
            counts.value = listOf(9, 2, 5, 17)
            sources.value = listOf("甲", "乙", "丙")
            advance(80)
            assertEquals("5", button("追更")[SemanticsProperties.StateDescription])
            val source = button("漫画源")
            assertTrue(source[SemanticsProperties.Text].any { it.text == "2 个更新" })
            assertNotNull(source[SemanticsActions.OnLongClick].label)
            events.clear()
            assertTrue(source[SemanticsActions.OnLongClick].action!!.invoke())
            advance(80)
            assertEquals(listOf("long"), events)
        }
    }

    private fun ComponentActivity.render(content: @Composable () -> Unit): (Long) -> Unit {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(lifecycleScope.coroutineContext + clock)
        lifecycleScope.launch(clock) { recomposer.runRecomposeAndApplyChanges() }
        setContent(recomposer, content)
        return { ms ->
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            Snapshot.sendApplyNotifications()
            clock.sendFrame(SystemClock.uptimeMillis() * 1_000_000)
        }
    }
}
