package com.github.gwx90.revenera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.feature.home.ui.HomeUiState
import com.github.gwx90.revenera.feature.home.ui.HomeViewModel
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowChoreographer

internal class CoverNavHostTest : NavHostFixture() {
    @Test
    fun onlyActiveTabSharesItsCoverWithTheDetailsRoute() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            val registered = mutableMapOf<MainTab, Boolean>()
            val key = sharedCoverKey("home.daily", "源/a", "1?#%+")
            lateinit var nav: NavHostController
            lateinit var shared: SharedTransitionScope
            activity.setContent {
                nav = rememberNavController()
                assertSame(Modifier, Modifier.sharedComicCover(key))
                SharedTransitionLayout {
                    shared = this
                    CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                        NavHost(
                            nav, startDestination = MainTabRoute(0),
                            enterTransition = { fadeIn(tween(300)) }, exitTransition = { fadeOut(tween(300)) },
                        ) {
                            coverRoute<MainTabRoute> { entry ->
                                val route = LocalAnimatedVisibilityScope.current
                                MainTabs(nav, entry, true, true) { tab, _ ->
                                    val visible = LocalAnimatedVisibilityScope.current
                                    val cover = Modifier.sharedComicCover(key)
                                    SideEffect { registered[tab] = visible != null && visible === route && cover !== Modifier }
                                    assertSame(Modifier, Modifier.sharedComicCover(""))
                                    CompositionLocalProvider(LocalReduceMotion provides true) {
                                        assertSame(Modifier, Modifier.sharedComicCover(key))
                                    }
                                    Text("漫画", cover.size(60.dp))
                                }
                            }
                            coverRoute<ComicDetailsRoute> { entry ->
                                val detail = entry.toRoute<ComicDetailsRoute>()
                                Text("详情", Modifier.sharedComicCover(detail.sharedKey).size(180.dp))
                            }
                        }
                    }
                }
            }
            val root = activity.root
            assertTrue(root.node("分类").config[SemanticsActions.OnClick].action!!.invoke())
            root.frames(5)
            assertEquals(false, registered[MainTab.HOME])
            assertEquals(true, registered[MainTab.CATEGORIES])
            assertFalse(shared.isTransitionActive)
            root.frames(30)
            nav.openBook("源/a", "1?#%+", "标题", "封面", key)
            root.frames(6)
            assertEquals(key, nav.currentBackStackEntry!!.toRoute<ComicDetailsRoute>().sharedKey)
            assertTrue(shared.isTransitionActive)
            root.frames(32)
            assertFalse(shared.isTransitionActive)
            assertTrue(nav.popBackStack())
            root.frames(6)
            assertTrue(shared.isTransitionActive)
            root.frames(32)
            assertFalse(shared.isTransitionActive)
        }
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h800dp-port",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun homeAndHistoryShareTheSameBookWithDetailsUsingDistinctKeys() {
        // No installed source or image is needed to match the initial details cover.
        val book = HistoryEntity("1/?#%+", "测试源", "同一本书", cover = "", updatedAt = 1L)
        seedHistory(book)
        lateinit var shared: SharedTransitionScope
        // Observe the real shell's scope through its existing home slot.
        withHomeShell(badge = { shared = checkNotNull(LocalSharedTransitionScope.current) }) { nav ->
            fun checkDetails(origin: String, open: () -> Boolean) {
                val previous = nav.currentBackStackEntry
                val key = sharedCoverKey(origin, book.sourceKey, book.comicId)
                assertFalse(shared.isTransitionActive)
                assertTrue(open())
                assertEquals(
                    ComicDetailsRoute(book.sourceKey, book.comicId, book.title, book.cover, key),
                    nav.currentBackStackEntry!!.toRoute<ComicDetailsRoute>(),
                )
                // A matching back stack argument alone does not prove DetailsScreen received it.
                awaitFrame("共享封面 $origin") {
                    measureAndLayoutForTest()
                    Unit.takeIf { shared.isTransitionActive }
                }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
                assertFalse(shared.isTransitionActive)
                tapAndSettle(node("返回"))
                assertSame(previous, nav.currentBackStackEntry)
            }
            checkDetails("home.resume") { node(book.title).config[SemanticsActions.OnClick].action!!.invoke() }
            tapAndSettle(shortcut("历史"))
            assertTrue(nav.currentDestination!!.hasRoute<HistoryRoute>())
            // The exiting home card has the same title, but only the history tile handles long presses.
            val history = checkNotNull(nav.currentBackStackEntry)
            awaitFrame("历史页转场完成") {
                measureAndLayoutForTest()
                Unit.takeIf { history.lifecycle.currentState == Lifecycle.State.RESUMED }
            }
            checkDetails("history") { node(book.title).config[SemanticsActions.OnLongClick].action!!.invoke() }
        }
    }

    // Provide only a three-book feed. Selection and its lifetime belong to the real HomeViewModel.
    @Implements(HomeUiState::class, isInAndroidSdk = false)
    class DailyFeedShadow {
        @Implementation fun getSourceCount() = 1
        @Implementation fun getDaily() = List(3) { Comic("id$it", "海报$it", "feed") }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(
        sdk = [34], qualifiers = "w360dp-h900dp-mdpi", application = ReVeneraApplication::class,
        shadows = [NavigationApplicationShadow::class, DailyFeedShadow::class],
    )
    fun interruptedPushDoesNotSendTheExitingPageBehindHome() {
        seedHistory(HistoryEntity("1", "测试源", "续读", cover = "", updatedAt = 1L))
        withHomeShell(contrast = true) { nav ->
            val view = this as View
            val back = checkNotNull(view.findViewTreeOnBackPressedDispatcherOwner()).onBackPressedDispatcher
            // The blank top inset changes from black (child) to white (home) as the child fades.
            val pixels = Bitmap.createBitmap(view.width, 4, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(pixels)
            fun opacity(): Float {
                view.draw(canvas)
                return 1f - (pixels.getPixel(view.width / 2, 2) and 255) / 255f
            }
            fun swipe(edge: Int) {
                val from = if (edge == BackEventCompat.EDGE_LEFT) 0f else view.width.toFloat()
                back.dispatchOnBackStarted(BackEventCompat(from, 80f, 0f, edge))
                val x = view.width * (if (edge == BackEventCompat.EDGE_LEFT) .35f else .65f)
                back.dispatchOnBackProgressed(BackEventCompat(x, 80f, .35f, edge))
            }
            fun checkReturn(label: String, entryFrames: Int, hold: Int, edge: Int, cancelFirst: Boolean = false) {
                val parent = nav.currentBackStackEntry
                val button = if (label == "海报0" || label == "续读") node(label) else shortcut(label)
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
                val child = nav.currentBackStackEntry
                assertNotSame(parent, child)
                frames(entryFrames)
                val arrow = semanticsOwner.getAllSemanticsNodes(true).single { it.hasLabel("返回") }
                val origin = arrow.positionInRoot.x
                val left = edge == BackEventCompat.EDGE_LEFT
                val sign = if (left) 1 else -1
                if (cancelFirst) {
                    swipe(if (left) BackEventCompat.EDGE_RIGHT else BackEventCompat.EDGE_LEFT)
                    frames(4)
                    back.dispatchOnBackCancelled()
                    frames(40)
                    assertSame(child, nav.currentBackStackEntry)
                    assertEquals(origin, arrow.positionInRoot.x, 2f)
                    assertEquals(1f, opacity(), .02f)
                }
                val case = "$label entry=$entryFrames hold=$hold edge=$edge"
                var dx = 0f
                var alpha = 1f
                var stalled = 0
                fun sample(frame: Int) {
                    frames(1)
                    if (arrow.layoutInfo.isAttached) {
                        val next = (arrow.positionInRoot.x - origin) * sign
                        val opacity = opacity()
                        assertTrue("$case frame=$frame x=$dx -> $next", next >= dx - 2f)
                        assertTrue("$case frame=$frame alpha=$alpha -> $opacity", opacity <= alpha + .02f)
                        // A fixed finger should hold the preview. Only the commit must keep moving.
                        stalled = if (frame >= hold && opacity > .05f && next == dx) stalled + 1 else 0
                        assertTrue("$case stalled at $dx / $opacity", stalled < 4)
                        dx = next
                        alpha = opacity
                    }
                }
                if (hold > 0) {
                    swipe(edge)
                    repeat(hold) { sample(it) }
                }
                back.onBackPressed()
                repeat(36) { sample(hold + it) }
                assertEquals(case, view.width / 4f, dx, 2f)
                assertEquals(case, 0f, alpha, .05f)
                assertSame(case, parent, nav.currentBackStackEntry)
            }
            node("续读")
            node("海报0")
            listOf("历史", "本地", "追更", "图收", "续读", "海报0").forEach { label ->
                // The two entries still coexist at frame 22. Keep checks on both sides of disposal.
                checkReturn(label, 22, 2, BackEventCompat.EDGE_LEFT)
                checkReturn(label, 23, 3, BackEventCompat.EDGE_RIGHT)
                checkReturn(label, 48, 4, BackEventCompat.EDGE_LEFT)
                checkReturn(label, 20, 6, BackEventCompat.EDGE_RIGHT)
            }
            checkReturn("历史", 22, 6, BackEventCompat.EDGE_RIGHT, cancelFirst = true)
            checkReturn("历史", 48, 0, BackEventCompat.EDGE_LEFT)

            // Settings moves its toolbar in a shared container. Check the exposed parent instead.
            tapAndSettle(node("设置"))
            val settings = nav.currentBackStackEntry
            for (edge in listOf(BackEventCompat.EDGE_LEFT, BackEventCompat.EDGE_RIGHT)) {
                val parentArrow = node("返回")
                val rest = parentArrow.positionInRoot.x
                assertTrue(node("外观").config[SemanticsActions.OnClick].action!!.invoke())
                frames(if (edge == BackEventCompat.EDGE_LEFT) 22 else 23)
                assertEquals(2, badgeCount("appearance"))
                swipe(edge)
                frames(2)
                back.onBackPressed()
                var x = parentArrow.positionInRoot.x
                repeat(36) {
                    frames(1)
                    assertTrue(parentArrow.positionInRoot.x >= x - 2f)
                    x = parentArrow.positionInRoot.x
                }
                assertEquals(rest, x, 1f)
                assertSame(settings, nav.currentBackStackEntry)
                assertEquals(1, badgeCount("appearance"))
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(
        sdk = [34], qualifiers = "w400dp-h850dp-mdpi", application = ReVeneraApplication::class,
        shadows = [NavigationApplicationShadow::class, DailyFeedShadow::class],
    )
    fun secondPosterSharesRoundedCoverAndReturnsToTheSameBook() = checkPosterReturn(interrupt = false)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(
        sdk = [34], qualifiers = "w400dp-h850dp-mdpi", application = ReVeneraApplication::class,
        shadows = [NavigationApplicationShadow::class, DailyFeedShadow::class],
    )
    fun interruptedSecondPosterTracksTheGesture() = checkPosterReturn(interrupt = true)

    private fun checkPosterReturn(interrupt: Boolean) {
        lateinit var shared: SharedTransitionScope
        var posterColor = 0
        withHomeShell(badge = {
            shared = checkNotNull(LocalSharedTransitionScope.current)
            posterColor = MaterialTheme.colorScheme.primaryContainer.toArgb()
        }) { nav ->
            val home = nav.currentBackStackEntry
            val vm = ViewModelProvider.create(checkNotNull(home))[HomeViewModel::class]
            val batch = awaitFrame("加载推荐批次") {
                // The feed shadow supplies books, while the real pager reports
                // its initial selection on a subsequent Compose frame.
                vm.state.value.takeIf { it.dailyBatch > 0 && !it.dailyLoading && it.selectedDailyKey != null }?.dailyBatch
            }
            assertEquals("feed" to "id0", vm.state.value.selectedDailyKey)
            val first = node("海报0").boundsInRoot
            val offset = Offset(first.width * .34f, 0f)
            touch(first.center + offset, first.center - offset)
            frames(48)
            assertEquals("feed" to "id1", vm.state.value.selectedDailyKey)
            val poster = node("海报1")
            val art = semanticsOwner.getAllSemanticsNodes(false).single {
                it.config.getOrNull(SemanticsProperties.TestTag) == "daily.cover"
            }.boundsInRoot
            val posterWidth = art.width
            val view = this as View
            val density = view.resources.displayMetrics.density
            assertEquals(92f * density, posterWidth, 1f)
            assertEquals(.75f, posterWidth / art.height, .006f)
            assertEquals("打开详情", poster.config[SemanticsActions.OnClick].label)
            assertTrue(poster.config[SemanticsActions.OnClick].action!!.invoke())
            frames(5)
            val key = sharedCoverKey("home.daily", "feed", "id1")
            assertEquals(key, nav.currentBackStackEntry!!.toRoute<ComicDetailsRoute>().sharedKey)
            assertTrue(shared.isTransitionActive)
            frames(if (interrupt) 17 else 60)
            assertEquals(interrupt, shared.isTransitionActive)
            // The synthetic book has no URL, so the details cover's save action is disabled.
            val detailWidth = semanticsOwner.getAllSemanticsNodes(false).single {
                SemanticsActions.OnLongClick in it.config && SemanticsProperties.Disabled in it.config
            }.size.width.toFloat()
            assertEquals(112f * density, detailWidth, 1f)
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(pixels)
            val line = IntArray(view.width)
            fun widthAt(y: Int): Int {
                pixels.getPixels(line, 0, view.width, 0, y, view.width, 1)
                // A preview can have the same fill. Measure one continuous cover, never their sum.
                var longest = 0
                var run = 0
                for (pixel in line) {
                    run = if (pixel == posterColor) run + 1 else 0
                    longest = maxOf(longest, run)
                }
                return longest
            }
            val back = checkNotNull(view.findViewTreeOnBackPressedDispatcherOwner()).onBackPressedDispatcher
            fun start() {
                back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
            }
            fun preview(progress: Float) {
                back.dispatchOnBackProgressed(BackEventCompat(view.width * progress, 80f, progress, BackEventCompat.EDGE_LEFT))
                frames(5)
                val expected = detailWidth + (posterWidth - detailWidth) * progress
                repeat(2) {
                    assertTrue(shared.isTransitionActive)
                    view.draw(canvas)
                    val actual = (0 until view.height / 2).maxOf(::widthAt)
                    assertEquals("cover at $progress", expected, actual.toFloat(), 3f)
                    frames(12)
                }
            }
            val detail = nav.currentBackStackEntry
            start()
            // Let NavHost attach the restored pager at gesture start, before seeking its bounds.
            frames(6)
            assertTrue(shared.isTransitionActive)
            preview(.35f)
            preview(.7f)
            back.dispatchOnBackCancelled()
            frames(40)
            assertSame(detail, nav.currentBackStackEntry)
            assertFalse(shared.isTransitionActive)
            fun reopen(enterFrames: Int = 48) {
                frames(48)
                assertSame(home, nav.currentBackStackEntry)
                assertFalse(shared.isTransitionActive)
                assertTrue(node("海报1").config[SemanticsActions.OnClick].action!!.invoke())
                frames(enterFrames)
            }
            fun ordinaryReturn() {
                assertTrue(nav.popBackStack())
                frames(3)
                val radius = (28 * density).toInt()
                repeat(6) {
                    frames(1)
                    assertTrue(shared.isTransitionActive)
                    view.draw(canvas)
                    // At the narrow end only the straight span between the two arcs is guaranteed.
                    val top = (0 until view.height / 2).first { y -> widthAt(y) >= posterWidth - 2 * radius }
                    assertTrue("返回第 ${it + 1} 帧失去圆角", widthAt(top + radius) - widthAt(top) > 32 * density)
                }
                val width = (0 until view.height / 2).maxOf(::widthAt)
                assertTrue(
                    "ordinary pop should spring past halfway: $detailWidth -> $width -> $posterWidth",
                    abs(width - posterWidth) < abs(detailWidth - posterWidth) / 2,
                )
                frames(21)
                assertFalse("ordinary pop retained the cover overlay", shared.isTransitionActive)
                assertSame(home, nav.currentBackStackEntry)
            }
            if (interrupt) {
                ordinaryReturn()
                reopen(22)
                assertTrue(shared.isTransitionActive)
            }
            start()
            frames(6)
            if (interrupt) preview(.35f)
            preview(.7f)
            back.onBackPressed()
            reopen()
            if (!interrupt) {
                // Release before the pager is measured.
                start()
                back.dispatchOnBackProgressed(BackEventCompat(100f, 80f, .35f, BackEventCompat.EDGE_LEFT))
                back.onBackPressed()
                reopen()
            }
            ordinaryReturn()
            assertEquals(batch, vm.state.value.dailyBatch)
            assertEquals("feed" to "id1", vm.state.value.selectedDailyKey)
            assertEquals(1, semanticsOwner.getAllSemanticsNodes(false).count {
                it.config.getOrNull(SemanticsProperties.TestTag) == "daily.cover"
            })
            assertEquals("打开详情", node("海报1").config[SemanticsActions.OnClick].label)
        }
    }

    private fun seedHistory(book: HistoryEntity) {
        val db = DatabaseModule.provideDatabase(RuntimeEnvironment.getApplication())
        try {
            runBlocking { db.historyDao().upsert(book) }
        } finally {
            db.close()
        }
    }
}
