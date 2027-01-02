package com.github.gwx90.revenera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.github.gwx90.revenera.core.datastore.AppearanceSettings
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraWindowClass
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

internal class DockNavHostTest : NavHostFixture() {
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun searchBackRestoresTitleOnCancelAndNeverFlashesDuringCommittedExit() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            lateinit var nav: NavHostController
            activity.setContent {
                nav = rememberNavController()
                NavHost(nav, startDestination = MainTabRoute(0)) {
                    composable<MainTabRoute> { entry ->
                        MainTabs(nav, entry, floating = true, showFloatingSearch = true) { tab, _ ->
                            Text("当前${tab.title}")
                        }
                    }
                    composable<SearchRoute> { entry ->
                        BackHandler { error("Flower gesture fell through to the default handler") }
                        SearchTransition(nav, entry) { Text("搜索漫画", Modifier.background(Color.Magenta)) }
                    }
                }
            }
            val root = activity.root
            root.touch(root.node("分类").boundsInRoot.center)
            root.frames(60)
            root.node("当前分类")
            assertTrue(root.node("分类").config[SemanticsProperties.Selected])
            assertEquals(MainTabRoute(0), nav.currentBackStackEntry!!.toRoute<MainTabRoute>())
            val tab = nav.currentBackStackEntry
            val searchBounds = root.node("搜索").boundsInRoot
            val density = activity.resources.displayMetrics.density
            assertEquals(64f * density, searchBounds.width, 1f)
            assertEquals(searchBounds.width, searchBounds.height, 1f)
            root.touch(searchBounds.center)
            root.frames(60)
            val search = nav.currentBackStackEntry
            val origin = checkNotNull(search).savedStateHandle.get<android.graphics.RectF>("flowerOrigin")!!
            assertEquals(searchBounds.left, origin.left, 1f)
            assertEquals(searchBounds.width, origin.width(), 1f)
            assertTrue(nav.currentDestination!!.hasRoute<SearchRoute>())
            val title = root.node("搜索漫画").boundsInRoot
            val view = root as View
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            fun titleVisible(): Boolean {
                bitmap.eraseColor(Color.Transparent.toArgb())
                view.draw(canvas)
                val color = bitmap.getPixel(title.left.toInt() + 1, title.top.toInt() + 1)
                return android.graphics.Color.red(color) - android.graphics.Color.green(color) > 50 &&
                    android.graphics.Color.blue(color) - android.graphics.Color.green(color) > 50
            }
            assertTrue(titleVisible())
            val back = activity.onBackPressedDispatcher
            fun swipe() {
                back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
                back.dispatchOnBackProgressed(BackEventCompat(100f, 80f, .7f, BackEventCompat.EDGE_LEFT))
                root.frames(4)
                assertSame(search, nav.currentBackStackEntry)
                assertFalse(titleVisible())
            }
            swipe()
            back.dispatchOnBackCancelled()
            root.frames(16)
            assertSame(search, nav.currentBackStackEntry)
            assertTrue(titleVisible())
            swipe()
            back.onBackPressed()
            repeat(24) { frame ->
                root.frames(1)
                assertFalse("Search title flashed on exit frame $frame", titleVisible())
            }
            root.frames(32)
            assertSame(tab, nav.currentBackStackEntry)
            root.node("当前分类")
            assertFalse(activity.isFinishing)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sharedDockMarksOnlyTheIconAndOnlyTapsSwitchTabsInBothDirections() {
        ShadowChoreographer.setPaused(true)
        for (direction in LayoutDirection.entries) {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                val selected = mutableListOf<MainTab>()
                var accept = true
                var tab by mutableStateOf(MainTab.HOME)
                var ticks = 0
                val feedback = object : ReVeneraHaptics {
                    override fun select() { ticks++ }
                    override fun tap() = error("Unexpected tap")
                    override fun longPress() = error("Unexpected long press")
                }
                host.get().setContent {
                    CompositionLocalProvider(LocalLayoutDirection provides direction, LocalReVeneraHaptics provides feedback) {
                        CompactNavigationBar(tab, true, true, {
                            selected += it
                            if (accept) tab = it
                        }, { error("Search") })
                    }
                }
                val root = host.get().root
                val start = root.node("首页").boundsInRoot.center
                val end = root.node("分类").boundsInRoot.center
                assertEquals(direction == LayoutDirection.Ltr, start.x < end.x)
                val view = root as View
                val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(pixels)
                val density = view.resources.displayMetrics.density
                fun sample(at: Offset): Int {
                    view.draw(canvas)
                    return pixels.getPixel(at.x.toInt(), at.y.toInt())
                }
                fun fill(at: Offset) = sample(at.copy(y = at.y - 20 * density))
                val markerOffset = (if (direction == LayoutDirection.Ltr) -16f else 16f) * density
                val pill = fill(start.copy(x = start.x + markerOffset))
                val button = fill(end)
                val bounds = root.node("分类").boundsInRoot
                val sign = if (direction == LayoutDirection.Ltr) 1f else -1f
                val inner = if (sign > 0) bounds.left else bounds.right
                val corner = Offset(inner + sign * 4 * density, bounds.top + 3 * density)
                val tray = sample(Offset(inner - sign * 2 * density, end.y))
                val outer = Offset(inner + sign * (bounds.width - 7 * density), bounds.top + 7 * density)
                assertEquals(tray, sample(outer))
                assertTrue(pill != tray)
                assertEquals(tray, button)
                assertEquals(tray, fill(start.copy(x = start.x - markerOffset)))
                assertEquals(button, sample(corner))
                root.touch(start, end, cancel = true)
                root.touch(root.node("收藏").boundsInRoot.center, end)
                root.frames(28)
                assertTrue(selected.isEmpty())
                assertEquals(0, ticks)
                assertTrue(root.node("首页").config[SemanticsProperties.Selected])
                root.touch(end) {
                    root.frames(16)
                    assertTrue(selected.isEmpty())
                    // Press feedback stays round, even without a separate item background.
                    assertEquals(tray, sample(corner))
                    assertEquals(tray, sample(outer))
                }
                root.frames(30)
                assertEquals(listOf(MainTab.CATEGORIES), selected)
                assertEquals(1, ticks)
                val active = root.node("分类")
                assertTrue(active.config[SemanticsProperties.Selected])
                assertTrue(active.boundsInRoot.width > bounds.width)
                assertEquals(pill, sample(active.boundsInRoot.center + Offset(markerOffset, -15f * density)))
                val label = root.semanticsOwner.getAllSemanticsNodes(false).single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "分类"
                }
                assertTrue((label.boundsInRoot.center.x - active.boundsInRoot.center.x) * sign > 0)
                assertEquals(active.boundsInRoot.center.y, label.boundsInRoot.center.y, density)
                root.touch(active.boundsInRoot.center)
                assertEquals(1, ticks)
                root.touch(root.node("首页").boundsInRoot.center)
                assertEquals(listOf(MainTab.CATEGORIES, MainTab.HOME), selected)
                assertEquals(2, ticks)
                accept = false
                root.touch(root.node("收藏").boundsInRoot.center)
                assertEquals(MainTab.HOME, tab)
                assertEquals(2, ticks)
                tab = MainTab.FAVORITES
                root.frames(3)
                assertEquals("A later programmatic change must not inherit an ignored tap", 2, ticks)
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    fun dockInterruptsFromTheVisibleOutlineAndSnapsWhenMotionIsReduced() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            var selected by mutableStateOf(MainTab.HOME)
            var reduce by mutableStateOf(false)
            var tint = 0
            host.get().setContent {
                CompositionLocalProvider(LocalReduceMotion provides reduce) {
                    tint = MaterialTheme.colorScheme.tertiary.toArgb()
                    CompactNavigationBar(selected, true, true, { selected = it }, {})
                }
            }
            val root = host.get().root
            val view = root as View
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(pixels)
            fun mark(): List<Int> {
                view.draw(canvas)
                return (0 until 72).flatMap { y ->
                    (0 until view.width - 80).filter { pixels.getPixel(it, y) == tint }.map { it + y * view.width }
                }
            }
            fun center() = mark().map { it % view.width }.average()
            fun tap(tab: MainTab) {
                assertTrue(root.node(tab.title).config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(tab, selected)
            }
            val home = center()
            tap(MainTab.CATEGORIES)
            root.frames(5)
            val mid = center()
            assertTrue("indicator never left home", mid > home + 2)
            tap(MainTab.FAVORITES)
            root.frames(1)
            assertTrue("interruption reset the marker", center() > home + 2)
            tap(MainTab.EXPLORE)
            root.frames(40)
            val explore = center()
            assertTrue(root.node("发现").config[SemanticsProperties.Selected])
            reduce = true
            root.frames(2)
            val shapes = MainTab.compactTabs.map { tab ->
                tap(tab)
                root.frames(2)
                val frame = mark()
                val left = frame.minOf { it % view.width }
                val right = frame.maxOf { it % view.width }
                assertTrue("$tab marker from $left to $right", right - left + 1 in 44..49)
                assertEquals(root.node(tab.title).boundsInRoot.center.x - 16f, (left + right) / 2f, 2f)
                if (tab == MainTab.EXPLORE) assertEquals(explore, center(), 1.0)
                // Compare the outer profiles alone, excluding the different icon cutouts.
                frame.groupBy { it / view.width }.map { (_, row) -> row.last() - row.first() }
            }
            assertEquals(4, shapes.distinct().size)
        }
    }

    @Test
    fun interruptedSlidesHideExitingTabsAndReducedMotionSkipsTheSlide() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val reduce = mutableStateOf(false)
            navigation(host.get()) { nav ->
                CompositionLocalProvider(LocalReduceMotion provides reduce.value) {
                    MainTabs(nav, checkNotNull(nav.currentBackStackEntry), true, true) { tab, _ ->
                        Text("${tab.title}正文", Modifier.clickable {})
                    }
                }
            }
            val root = host.get().root
            fun switchTo(label: String): Float {
                assertTrue(root.node(label).config[SemanticsActions.OnClick].action!!.invoke())
                val content = root.node("${label}正文")
                val visible = root.semanticsOwner.getAllSemanticsNodes(true).filter { node ->
                    MainTab.entries.any { node.hasLabel("${it.title}正文") }
                }
                assertEquals(content.id, visible.single().id)
                return content.boundsInRoot.left
            }
            val start = root.node("首页正文").boundsInRoot.left
            assertTrue(switchTo("分类") > start)
            switchTo("发现")
            switchTo("分类")
            repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            assertEquals(start, root.node("分类正文").boundsInRoot.left, 1f)
            reduce.value = true
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            assertEquals(start, switchTo("首页"), 1f)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun floatingDockOverlaysNestedScaffoldWithoutSwallowingImeOrPassingGapTaps() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.enableEdgeToEdge()
            var hits = 0
            var insetPx = 0
            navigation(activity) { nav ->
                MainTabs(nav, checkNotNull(nav.currentBackStackEntry), true, true) { _, _ ->
                    val inset = with(LocalDensity.current) { LocalFloatingDockInset.current.roundToPx() }
                    SideEffect { insetPx = inset }
                    Scaffold { padding ->
                        Text("正文", Modifier.padding(padding).fillMaxSize().background(Color.Magenta).clickable { hits++ })
                    }
                }
            }
            val root = activity.root
            val view = root as View
            val density = view.resources.displayMetrics.density
            val bar = 45
            fun dispatch(ime: Int, cutout: Int = 0) {
                view.dispatchApplyWindowInsets(WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.displayCutout(), Insets.of(cutout, 0, 0, 0))
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, bar))
                    .setVisible(WindowInsets.Type.navigationBars(), true)
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, ime))
                    .setVisible(WindowInsets.Type.ime(), ime > 0).build())
                root.frames(4)
            }
            dispatch(0)
            val last = root.node("分类").boundsInRoot
            val search = root.node("搜索").boundsInRoot
            val gap = Offset(search.left - 4 * density, search.center.y)
            assertEquals(bar + 72 * density, insetPx.toFloat(), 1f)
            val margin = Offset(2 * density, gap.y)
            assertEquals(view.height - bar - 36 * density, gap.y, 1f)
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(pixels))
            assertEquals(Color.Magenta.toArgb(), pixels.getPixel(margin.x.toInt(), margin.y.toInt()))
            assertEquals(Color.Magenta.toArgb(), pixels.getPixel(view.width / 2, view.height - 1))
            root.touch(gap)
            root.touch(Offset(last.left - 2 * density, gap.y))
            assertEquals(0, hits)
            root.touch(margin)
            assertEquals(1, hits)
            dispatch(240)
            assertEquals(view.height - 240f, root.node("正文").boundsInRoot.bottom, 1f)
            dispatch(0, cutout = 30)
            val body = root.node("正文").boundsInRoot
            assertEquals(view.height.toFloat(), body.bottom, 1f)
            assertEquals(30f, body.left, 1f)
            // Cutout leaves 290dp. Reserve four 48dp targets plus 64dp search and 8dp gap first.
            val left = root.node("首页").boundsInRoot.left
            assertEquals(body.left + (body.width - (4 * 48 + 64 + 8) * density) / 2, left, 1f)
            assertEquals(48 * density, root.node("首页").boundsInRoot.width, 1f)
        }
    }

    @Test
    fun dockSearchIsReportedOnlyWhenThePairedActionIsVisible() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            var width by mutableStateOf(360.dp)
            var floating by mutableStateOf(true)
            var search by mutableStateOf(true)
            val window = object : WindowInfo {
                override val isWindowFocused = true
                override val containerDpSize get() = DpSize(width, 800.dp)
            }
            navigation(host.get()) { nav ->
                assertFalse(LocalDockSearchShown.current)
                assertEquals(0.dp, LocalFloatingDockInset.current)
                CompositionLocalProvider(LocalWindowInfo provides window) {
                    MainTabs(nav, checkNotNull(nav.currentBackStackEntry), floating, search) { _, _ ->
                        Text("dock=${LocalDockSearchShown.current}")
                        val expected = if (floating && width <= 600.dp) 72.dp else 0.dp
                        if (expected == 0.dp) assertEquals(0.dp, LocalFloatingDockInset.current)
                        else assertTrue(LocalFloatingDockInset.current >= expected)
                    }
                }
            }
            val root = host.get().root
            root.node("dock=true")
            search = false
            root.node("dock=false")
            floating = false
            search = true
            root.frames(4)
            root.node("dock=false")
            floating = true
            root.node("dock=true")
            width = 850.dp
            root.node("dock=false")
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-hdpi")
    fun tabletTaskbarLeavesBothSettingsIconAndLabelTappable() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            var clicks = 0
            activity.enableEdgeToEdge()
            activity.setContent {
                WideNavigation(ReVeneraWindowClass.MEDIUM, MainTab.HOME, {}, {}) { clicks++ }
            }
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(Duration.ofMillis(64))
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val view = root as View
            val taskbar = 90 // 60 dp at hdpi, as on the 1280 x 800 tablet.
            view.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, taskbar))
                .setVisible(WindowInsets.Type.navigationBars(), true).build())
            main.idleFor(Duration.ofMillis(64))
            root.measureAndLayoutForTest()
            val parts = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                .filter { it.hasLabel("设置") }
            val icon = parts.single { SemanticsProperties.ContentDescription in it.config }
            val label = parts.single { SemanticsProperties.Text in it.config }
            for (node in listOf(icon, label)) {
                val bounds = node.boundsInRoot
                assertTrue("$bounds inside safe area of ${view.height} px",
                    !bounds.isEmpty && bounds.bottom <= view.height - taskbar)
                root.touch(bounds.center)
            }
            assertEquals(2, clicks)
        }
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h850dp-mdpi",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun defaultFloatingBarCanSwitchToShortNavigationWithoutLosingTheTab() {
        var prefs by mutableStateOf(AppearanceSettings())
        withHomeShell(appearance = { prefs }) { nav ->
            val home = nav.currentBackStackEntry
            fun assertOnlySearch(docked: Boolean, headerAction: String = "设置") {
                val anchor = if (docked) node("首页", rail = true) else node(headerAction)
                val searches = semanticsOwner.getAllSemanticsNodes(true).filter { it.hasLabel("搜索") }
                assertEquals(1, searches.size)
                val search = searches.single()
                assertTrue(SemanticsActions.OnClick in search.config)
                assertFalse(search.boundsInRoot.isEmpty)
                assertEquals(anchor.boundsInRoot.center.y, search.boundsInRoot.center.y, 1f)
            }
            fun checkSearchSwitch(headerAction: String) {
                prefs = prefs.copy(floatingBarSearch = false)
                frames(6)
                assertOnlySearch(docked = false, headerAction = headerAction)
                prefs = prefs.copy(floatingBarSearch = true)
                frames(6)
                assertOnlySearch(docked = true)
            }

            val inset = node("首页", rail = true).boundsInRoot.left
            val density = (this as View).resources.displayMetrics.density
            assertEquals(16 * density, inset, 1f) // 12dp margin + 4dp tray padding
            assertEquals(width - 12 * density, node("搜索").boundsInRoot.right, 1f)
            assertOnlySearch(docked = true)
            checkSearchSwitch("设置")
            tapAndSettle(node("分类", rail = true))
            prefs = prefs.copy(floatingBar = false)
            frames(6)
            assertTrue(node("分类", rail = true).config[SemanticsProperties.Selected])
            val first = node("首页", rail = true)
            assertTrue(first.boundsInRoot.left < inset)
            assertTrue("首页" in first.config[SemanticsProperties.ContentDescription])
            tapAndSettle(first)
            assertTrue(node("首页", rail = true).config[SemanticsProperties.Selected])
            node("本地")
            assertOnlySearch(docked = false)
            prefs = prefs.copy(floatingBar = true)
            frames(6)
            assertEquals(inset, node("首页", rail = true).boundsInRoot.left, 1f)
            assertOnlySearch(docked = true)

            tapAndSettle(node("发现", rail = true))
            node("管理标签页")
            assertOnlySearch(docked = true)
            checkSearchSwitch("管理标签页")
            prefs = prefs.copy(floatingBar = false)
            frames(6)
            assertTrue(node("发现", rail = true).config[SemanticsProperties.Selected])
            assertOnlySearch(docked = false, headerAction = "管理标签页")
            assertSame(home, nav.currentBackStackEntry)
        }
    }
}
