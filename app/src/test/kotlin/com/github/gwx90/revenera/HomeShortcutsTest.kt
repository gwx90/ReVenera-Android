package com.github.gwx90.revenera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.designsystem.ContinueReadingBook
import com.github.gwx90.revenera.core.designsystem.HomeBrandHeader
import com.github.gwx90.revenera.core.designsystem.HomeLogoMark
import com.github.gwx90.revenera.core.designsystem.HomeSourceItem
import com.github.gwx90.revenera.core.designsystem.HomeSourceMenu
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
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

    @Test
    fun brandKeepsTheBadgeUnlockAndOnlyOneSearchAndReservesTheEntireCapsule() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val docked = mutableStateOf(false)
            val secret = mutableStateOf(true)
            val events = mutableListOf<String>()
            host.get().setContent {
                CompositionLocalProvider(
                    LocalDockSearchShown provides docked.value,
                    LocalHomeLogoBadge provides { Text("原徽标", Modifier.fillMaxSize()) },
                ) {
                    Column {
                        HomeBrandHeader(
                            false, { events += "toggle" }, {}, { events += "settings" }, { events += "search" },
                            if (secret.value) ({ events += "egg" }) else null,
                        ) {
                            HomeSourceMenu(emptyList(), false, { events += "open" }, { _, _ -> }, {})
                        }
                        Text("推荐")
                    }
                }
            }
            pump(6)
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun tap(name: String) = assertTrue(root.named(name).config[SemanticsActions.OnClick].action!!.invoke())
            val density = host.get().resources.displayMetrics.density
            val badge = root.semanticsOwner.getAllSemanticsNodes(false).single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "原徽标"
            }
            assertEquals(56 * density, badge.boundsInRoot.width, 1f)
            tap("搜索")
            tap("设置")
            tap("切换至夜间")
            repeat(8) { tap("ReVenera") }
            assertEquals(listOf("search", "settings", "toggle", "egg"), events)
            val anchor = root.named("漫画源").boundsInRoot
            assertEquals(52 * density, anchor.height, 1f)
            assertEquals(root.named("推荐").boundsInRoot.top, anchor.bottom, 1f)
            assertTrue(root.named("暂无已安装漫画源").config[SemanticsProperties.Text].none { '/' in it.text })
            root.tapAt(Offset(anchor.center.x, anchor.bottom - 2f))
            assertEquals("open", events.last())
            secret.value = false
            docked.value = true
            pump(4)
            assertFalse(SemanticsActions.OnClick in root.named("ReVenera").config)
            assertFalse(root.semanticsOwner.getAllSemanticsNodes(true).any {
                "搜索" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            })
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun bookFanTracksOneTouchAcrossPopupHandoffAndMidFlightReversals() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val changes = mutableListOf<Boolean>()
            val expanded = mutableStateOf(false)
            host.get().setContent {
                // Isolate the front book from the background, glyph and touch ripple.
                MaterialTheme(colorScheme = lightColorScheme(tertiary = Color.Red, onTertiary = Color.Red)) {
                    HomeSourceMenu(emptyList(), expanded.value, {
                        changes += it
                        expanded.value = it
                    }, { _, _ -> }, {})
                }
            }
            pump(5)
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val anchor = root.named("漫画源").boundsInRoot
            val density = host.get().resources.displayMetrics.density
            val size = anchor.height.toInt()
            val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(size * size)
            fun bookX(): Float {
                Snapshot.sendApplyNotifications()
                image.eraseColor(0)
                val canvas = Canvas(image)
                canvas.translate(-anchor.left, -anchor.top)
                for (owner in listOfNotNull(root, root.popup())) {
                    owner.measureAndLayoutForTest()
                    (owner as View).draw(canvas)
                }
                image.getPixels(pixels, 0, size, 0, 0, size, size)
                var sum = 0
                var count = 0
                for ((i, pixel) in pixels.withIndex()) {
                    if (android.graphics.Color.red(pixel) - android.graphics.Color.green(pixel) > 128) {
                        sum += i % size
                        count++
                    }
                }
                assertTrue("Book disappeared at handoff", count > 0)
                return sum.toFloat() / count / density
            }
            fun tapAndTrack(owner: RootForTest, frames: Int, opening: Boolean): Float {
                val before = bookX()
                val positions = mutableListOf(before)
                owner.tapAt(anchor.center) { positions += bookX() }
                repeat(frames) {
                    pump(1)
                    positions += bookX()
                }
                // Allow subpixel rasterization noise, but never a jump to full spread or back.
                assertEquals(before, positions[1], .15f)
                for ((a, b) in positions.zipWithNext()) {
                    val step = if (opening) b - a else a - b
                    assertTrue("Unexpected book motion: $positions", step in -0.15f..0.65f)
                }
                return positions.last()
            }
            val closed = bookX()
            val open = tapAndTrack(root, 30, opening = true)
            // BookFan translates the front cover by 2.57 units on a 56-unit canvas.
            assertEquals(2.57f * 40f / 56f, open - closed, .2f)
            val panel = checkNotNull(root.popup())
            val closing = tapAndTrack(panel, 7, opening = false)
            assertTrue(closing > closed && closing < open)
            val reopening = tapAndTrack(panel, 10, opening = true)
            assertTrue(reopening > closing && reopening < open)
            assertEquals(closed, tapAndTrack(panel, 22, opening = false), .15f)
            assertTrue(root.popup() == null)
            assertEquals(listOf(true, false, true, false), changes)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anchoredMenuReversesWithoutMovingThePageAndDismissesBeforeBackOrManage() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val expanded = mutableStateOf(false)
            val reduce = mutableStateOf(false)
            val items = mutableStateOf(List(15) { HomeSourceItem("id$it", "源$it", false) })
            val toggles = mutableListOf<String>()
            var leaks = 0
            var managed = 0
            lateinit var inputMode: InputModeManager
            host.get().setContent {
                inputMode = LocalInputModeManager.current
                CompositionLocalProvider(LocalReduceMotion provides reduce.value, LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        Spacer(Modifier.height(60.dp))
                        HomeSourceMenu(items.value, expanded.value, { expanded.value = it }, { key, value ->
                            toggles += key
                            items.value = items.value.map { if (it.key == key) it.copy(enabled = value) else it }
                        }, { managed++ }, updates = 2)
                        Text("底层", Modifier.fillMaxSize().clickable { leaks++ })
                    }
                }
            }
            pump(5)
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun click(owner: RootForTest, name: String) {
                assertTrue(owner.named(name).config[SemanticsActions.OnClick].action!!.invoke())
            }
            val below = root.named("底层").boundsInRoot
            val anchor = root.named("漫画源").boundsInRoot
            root.named("选择漫画源")
            root.named("0/15")
            root.named("2 个更新")
            click(root, "漫画源")
            pump(8)
            val panel = checkNotNull(root.popup())
            click(panel, "漫画源")
            pump(3)
            assertFalse(expanded.value)
            click(panel, "漫画源")
            pump(32)
            assertTrue(panel === root.popup())
            assertEquals(below, root.named("底层").boundsInRoot)
            panel.measureAndLayoutForTest()
            val title = panel.named("漫画源").boundsInRoot
            val manage = panel.named("管理漫画源").boundsInRoot
            assertEquals(anchor, title)
            assertTrue(manage.bottom - title.top <= (root as View).height * .45f + 1)
            assertTrue("Missing list between $title and $manage", manage.top > title.bottom)
            // Hit the checkbox end of the row in RTL. Only the row handles the gesture.
            val first = panel.named("源0").boundsInRoot
            panel.tapAt(Offset(first.left + 26f * root.resources.displayMetrics.density, first.center.y))
            pump(4)
            click(panel, "源1")
            pump(4)
            assertEquals(listOf("id0", "id1"), toggles)
            assertEquals(ToggleableState.On, panel.named("源0").config[SemanticsProperties.ToggleableState])
            panel.named("2/15")
            assertTrue(expanded.value)
            val list = panel.semanticsOwner.getAllSemanticsNodes(true).single {
                SemanticsActions.ScrollToIndex in it.config
            }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(14))
            pump(8)
            panel.measureAndLayoutForTest()
            assertFalse(panel.named("源14").boundsInRoot.isEmpty)
            assertEquals(title, panel.named("漫画源").boundsInRoot)
            assertEquals(manage, panel.named("管理漫画源").boundsInRoot)
            panel.tapAt(Offset(title.center.x, manage.bottom + 16f))
            pump(22)
            assertFalse(expanded.value)
            assertTrue(root.popup() == null)
            assertEquals(0, leaks)
            reduce.value = true
            click(root, "漫画源")
            pump(5)
            assertTrue(inputMode.requestInputMode(InputMode.Keyboard))
            val win = (checkNotNull(root.popup()) as View).rootView
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                win.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
            }
            pump(5)
            assertFalse(expanded.value)
            assertFalse(host.get().isFinishing)
            assertTrue(root.popup() == null)
            assertTrue(root.named("漫画源").config[SemanticsProperties.Focused])
            items.value = emptyList()
            click(root, "漫画源")
            pump(5)
            click(checkNotNull(root.popup()), "管理漫画源")
            pump(5)
            assertEquals(1, managed)
            assertFalse(expanded.value)
            assertTrue(root.popup() == null)
        }
    }

    private fun RootForTest.popup() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
        .filterIsInstance<RootForTest>().singleOrNull { it !== this }

    private fun pump(frames: Int) = repeat(frames) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    private fun RootForTest.named(label: String) = semanticsOwner.getAllSemanticsNodes(true).firstOrNull {
        label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
    } ?: error("Missing $label")

    private fun RootForTest.tapAt(point: Offset, onFrame: () -> Unit = {}) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, down, action, point.x, point.y, 0)
            assertTrue((this as View).dispatchTouchEvent(event))
            event.recycle()
            onFrame()
        }
        repeat(2) {
            pump(1)
            onFrame()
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
