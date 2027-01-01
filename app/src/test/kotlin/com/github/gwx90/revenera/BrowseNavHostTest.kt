package com.github.gwx90.revenera

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.DialogNavigator
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.testing.TestNavHostController
import androidx.navigation.toRoute
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppearanceSettings
import com.github.gwx90.revenera.core.designsystem.HomeEditActions
import com.github.gwx90.revenera.core.designsystem.HomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalHomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalHomeLogoBadge
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.core.designsystem.ReVeneraWindowClass
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.feature.details.ui.ReadingPoint
import com.github.gwx90.revenera.feature.home.ui.HomeUiState
import com.github.gwx90.revenera.feature.home.ui.HomeViewModel
import com.github.gwx90.revenera.feature.settings.AuthResult
import com.github.gwx90.revenera.privacy.PrivacyController
import com.github.gwx90.revenera.privacy.PrivacyState
import com.github.gwx90.revenera.push.OPEN_FOLLOW
import java.io.File
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BrowseNavHostTest {
    @After
    fun finishPostedComposeFrames() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    @Test
    fun typedDestinationsPreserveEscapesAndRepeatedOptionsAcrossNavigationAndBack() {
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = host.get()
            val nav = navigation(activity)
            val chars = "中文/页 ?a=1&b=2#% +%2F"
            val key = "源$chars"
            val id = "编号$chars"
            val options = listOf("排序$chars", "标签$chars", "排序$chars")
            val details = ComicDetailsRoute(key, id, "标题$chars", "https://example.org/$chars")
            val category = CategoryComicsRoute(key, "分类$chars", "参数$chars", options)
            val search = SearchRoute(key, "搜索$chars", options)
            val reader = ReaderRootRoute(key, id, ep = 3, page = 5, chapterGroup = 2)

            nav.openBook(key, id, details.title, details.coverUrl, details.sharedKey)
            nav.openCategory(key, "排行榜", "revenera://ranking", emptyList())
            assertEquals(
                CategoryComicsRoute(key, "排行榜", "revenera://ranking"),
                nav.currentBackStackEntry!!.toRoute<CategoryComicsRoute>(),
            )
            nav.popBackStack()
            nav.openCategory(key, category.category, category.param, options)
            nav.openSearchWith(null, "", emptyList())
            assertEquals(SearchRoute(), nav.currentBackStackEntry!!.toRoute<SearchRoute>())
            nav.openSearchWith(key, search.query, options)
            nav.openReader(key, id, reader.ep, reader.page, reader.chapterGroup)
            assertEquals(reader, nav.currentBackStackEntry!!.toRoute<ReaderRootRoute>())
            nav.popBackStack()
            assertEquals(search, nav.currentBackStackEntry!!.toRoute<SearchRoute>())
            nav.popBackStack()
            assertEquals(category, nav.currentBackStackEntry!!.toRoute<CategoryComicsRoute>())
            nav.popBackStack()
            assertEquals(details, nav.currentBackStackEntry!!.toRoute<ComicDetailsRoute>())
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun shelfAndLocalDetailsResumeWhileFavoritesKeepFlatIndexAndOriginalPage() {
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val nav = navigation(host.get())
            nav.resumeBook("remote", "downloaded")
            assertEquals(
                ReaderRootRoute("remote", "downloaded", resume = true),
                nav.currentBackStackEntry!!.toRoute<ReaderRootRoute>(),
            )
            nav.popBackStack()
            nav.openBook(SourceKeys.LOCAL, "local/id", "本地", "", "")
            assertEquals(
                ReaderRootRoute(SourceKeys.LOCAL, "local/id", resume = true),
                nav.currentBackStackEntry!!.toRoute<ReaderRootRoute>(),
            )
            nav.popBackStack()
            for ((ep, eid) in listOf(1 to "", 3 to "组/章?%2F")) {
                nav.readFavorite(ImageFavoriteItem("id", "s", eid, ep, "章", 9, "image"))
                assertEquals(
                    ReaderRootRoute("s", "id", ep, 9, favoriteEid = eid),
                    nav.currentBackStackEntry!!.toRoute<ReaderRootRoute>(),
                )
                nav.popBackStack()
            }
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun selectedEidSurvivesSavedNavigationButDetailsBelongOnlyToTheirEntry() {
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val book = ComicDetails("book", "s", "Title", "", tags = mapOf("作者" to listOf("Ink")))
        val eid = "更新/第 3 章 ?#&%2F+"
        val expected = ReaderRootRoute("s", "book", 2, 4, 2, detailEid = eid)
        val state = try {
            val nav = navigation(host.get())
            nav.readDetails(book, ReadingPoint(), null)
            assertEquals("", nav.currentBackStackEntry!!.toRoute<ReaderRootRoute>().detailEid)
            nav.popBackStack()
            nav.readDetails(book, ReadingPoint(2, 4, 2), eid)
            val entry = checkNotNull(nav.currentBackStackEntry)
            assertEquals(expected, entry.toRoute<ReaderRootRoute>())
            assertSame(book, entry.readerSelection.book)
            checkNotNull(nav.saveState())
        } finally {
            host.pause().stop().destroy()
        }
        val restored = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val entry = checkNotNull(navigation(restored.get(), state).currentBackStackEntry)
            assertEquals(expected, entry.toRoute<ReaderRootRoute>())
            assertNull(entry.readerSelection.book)
        } finally {
            restored.pause().stop().destroy()
        }
    }

    @Test
    fun coldAndWarmSharesAreConsumedOnceAndOnlyPendingTextSurvivesRecreation() {
        val cold = send("  冷启动 / ?&%2F  ")
        val host = Robolectric.buildActivity(ComponentActivity::class.java, cold).setup()
        val state = Bundle()
        try {
            val pending = host.get().pendingRoutes(null)
            val nav = navigation(host.get())
            nav.consumePendingRoutes(pending)
            assertEquals(SearchRoute(sharedText = "冷启动 / ?&%2F"), nav.currentBackStackEntry!!.toRoute<SearchRoute>())
            val first = nav.currentBackStackEntry
            host.newIntent(cold)
            nav.consumePendingRoutes(pending)
            assertNotSame(first, nav.currentBackStackEntry)
            host.newIntent(send("暖启动"))
            nav.consumePendingRoutes(pending)
            assertEquals(SearchRoute(sharedText = "暖启动"), nav.currentBackStackEntry!!.toRoute<SearchRoute>())
            nav.popBackStack()
            host.newIntent(send("  "))
            host.newIntent(send("忽略").setType("text/html"))
            host.newIntent(send("忽略").setAction(Intent.ACTION_VIEW))
            nav.consumePendingRoutes(pending)
            assertEquals(MainTabRoute(0), nav.currentBackStackEntry!!.toRoute<MainTabRoute>())
            host.newIntent(send("待处理"))
            host.saveInstanceState(state)
        } finally {
            host.pause().stop().destroy()
        }
        val restored = Robolectric.buildActivity(ComponentActivity::class.java, cold).setup(state)
        val consumed = Bundle()
        try {
            val pending = restored.get().pendingRoutes(state)
            assertEquals(listOf(SearchRoute(sharedText = "待处理")), pending)
            navigation(restored.get()).consumePendingRoutes(pending)
            restored.saveInstanceState(consumed)
        } finally {
            restored.pause().stop().destroy()
        }
        val rotated = Robolectric.buildActivity(ComponentActivity::class.java, cold).setup(consumed)
        try {
            assertEquals(emptyList<IncomingRoute>(), rotated.get().pendingRoutes(consumed))
        } finally {
            rotated.pause().stop().destroy()
        }
    }

    @Test
    fun followNotificationsAreConsumedOnceAndMixedDeliveriesRestoreInOrder() {
        val follow = Intent(OPEN_FOLLOW)
        val state = Bundle()
        Robolectric.buildActivity(ComponentActivity::class.java, follow).setup().use { host ->
            val pending = host.get().pendingRoutes(null)
            val nav = navigation(host.get())
            nav.consumePendingRoutes(pending)
            assertTrue(nav.currentDestination!!.hasRoute<FollowRoute>())
            host.newIntent(follow)
            nav.consumePendingRoutes(pending)
            nav.popBackStack()
            assertEquals(MainTabRoute(0), nav.currentBackStackEntry!!.toRoute<MainTabRoute>())

            host.newIntent(send(OPEN_FOLLOW))
            host.newIntent(follow)
            host.newIntent(send("第二条"))
            host.saveInstanceState(state)
        }
        val consumed = Bundle()
        Robolectric.buildActivity(ComponentActivity::class.java, follow).setup(state).use { restored ->
            val pending = restored.get().pendingRoutes(state)
            val nav = navigation(restored.get())
            nav.consumePendingRoutes(pending)
            assertEquals(SearchRoute(sharedText = "第二条"), nav.currentBackStackEntry!!.toRoute<SearchRoute>())
            nav.popBackStack()
            assertTrue(nav.currentDestination!!.hasRoute<FollowRoute>())
            nav.popBackStack()
            assertEquals(SearchRoute(sharedText = OPEN_FOLLOW), nav.currentBackStackEntry!!.toRoute<SearchRoute>())
            nav.popBackStack()
            assertEquals(MainTabRoute(0), nav.currentBackStackEntry!!.toRoute<MainTabRoute>())
            restored.saveInstanceState(consumed)
        }
        Robolectric.buildActivity(ComponentActivity::class.java, follow).setup(consumed).use { rotated ->
            assertTrue(rotated.get().pendingRoutes(consumed).isEmpty())
        }
    }

    private fun gallery(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    @Test
    fun galleryDeliveriesPreserveFullIdsAndIgnoreMalformedLinks() {
        val first = gallery("https://nhentai.net/g/123/")
        Robolectric.buildActivity(ComponentActivity::class.java, first).setup().use { host ->
            val pending = host.get().pendingRoutes(null)
            val nav = navigation(host.get())
            host.newIntent(gallery("https://e-hentai.org/g/234/ABCDEF1234/?p=1"))
            host.newIntent(gallery("https://exhentai.org/g/345/0011223344#top"))
            host.newIntent(gallery("https://nhentai.net.invalid/g/111"))
            host.newIntent(gallery("https://e-hentai.org/g/234"))
            host.newIntent(gallery("https://exhentai.org/g/345%2F0011223344"))
            nav.consumePendingRoutes(pending)
            for (expected in listOf(
                ComicDetailsRoute("ehentai", "345/0011223344"),
                ComicDetailsRoute("ehentai", "234/abcdef1234"),
                ComicDetailsRoute("nhentai", "123"),
            )) {
                assertEquals(expected, nav.currentBackStackEntry!!.toRoute<ComicDetailsRoute>())
                nav.popBackStack()
            }
            assertTrue(nav.currentDestination!!.hasRoute<MainTabRoute>())
        }
    }

    @Test
    fun coldLockAndRelockKeepTheStackAndOnlyDrainRestoredIntentsAfterUnlock() {
        val cold = gallery("https://e-hentai.org/g/456/012345abcd")
        val saved = Bundle()
        Robolectric.buildActivity(ComponentActivity::class.java, cold).setup().use { first ->
            first.get().pendingRoutes(null)
            first.newIntent(send("聚合"))
            first.saveInstanceState(saved)
        }
        Robolectric.buildActivity(ComponentActivity::class.java, cold).setup(saved).use { host ->
            val activity = host.get()
            val pending = activity.pendingRoutes(saved)
            val required = MutableSharedFlow<AppSettings>(replay = 1)
            var answer = AuthResult.CANCELLED
            val privacy = PrivacyController(activity, required) { answer }
            lateinit var nav: NavHostController
            activity.setContent {
                nav = rememberNavController()
                activity.PrivacyGate(privacy, nav, pending) {
                    NavHost(nav, startDestination = MainTabRoute(0)) {
                        composable<MainTabRoute> { Text("首页内容") }
                        composable<ComicDetailsRoute> { Text("漫画详情") }
                        composable<SearchRoute> { Text("搜索结果") }
                        composable<FollowRoute> { Text("追更列表") }
                    }
                }
            }
            val root = activity.root
            assertFalse(root.semanticsOwner.getAllSemanticsNodes(true).any { it.hasLabel("正在检查隐私设置…") })
            assertNull(nav.currentDestination)
            assertTrue(required.tryEmit(AppSettings(authorizationRequired = true)))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(PrivacyState.LOCKED, privacy.state.value)
            root.node("应用已锁定")
            host.newIntent(Intent(OPEN_FOLLOW))
            activity.onBackPressedDispatcher.onBackPressed()
            assertFalse(activity.isFinishing)
            assertNull(nav.currentDestination)
            assertEquals(3, pending.size)

            fun unlock() {
                answer = AuthResult.SUCCESS
                val retry = root.node("重新解锁")
                assertTrue(retry.config[SemanticsActions.OnClick].action!!.invoke())
            }
            unlock()
            root.node("追更列表")
            assertTrue(pending.isEmpty())
            val follow = nav.currentBackStackEntry
            answer = AuthResult.CANCELLED
            host.pause().stop().restart().start().resume()
            root.node("应用已锁定")
            assertFalse(root.semanticsOwner.getAllSemanticsNodes(true).any { it.hasLabel("追更列表") })
            host.newIntent(gallery("https://nhentai.net/g/789/"))
            activity.onBackPressedDispatcher.onBackPressed()
            assertSame(follow, nav.currentBackStackEntry)
            assertEquals(1, pending.size)
            unlock()
            root.node("漫画详情")
            assertEquals(ComicDetailsRoute("nhentai", "789"), nav.currentBackStackEntry!!.toRoute<ComicDetailsRoute>())
            assertTrue(pending.isEmpty())
            nav.popBackStack()
            assertSame(follow, nav.currentBackStackEntry)
            nav.popBackStack()
            assertEquals(SearchRoute(sharedText = "聚合"), nav.currentBackStackEntry!!.toRoute<SearchRoute>())
            nav.popBackStack()
            assertEquals(ComicDetailsRoute("ehentai", "456/012345abcd"), nav.currentBackStackEntry!!.toRoute<ComicDetailsRoute>())
            nav.popBackStack()
            assertEquals(MainTabRoute(0), nav.currentBackStackEntry!!.toRoute<MainTabRoute>())
        }
    }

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
    fun homeEditRequestsAreConsumedOnceAndActionsReplaceEveryNavigationMode() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            var width by mutableStateOf(400.dp)
            var floating by mutableStateOf(true)
            val window = object : WindowInfo {
                override val isWindowFocused = true
                override val containerDpSize get() = DpSize(width, 800.dp)
            }
            var bridge: HomeEditBridge? = null
            lateinit var nav: NavHostController
            activity.setContent {
                nav = rememberNavController()
                NavHost(nav, startDestination = MainTabRoute(2)) {
                    composable<MainTabRoute> { entry ->
                        CompositionLocalProvider(LocalWindowInfo provides window) {
                            MainTabs(nav, entry, floating, true) { tab, _ ->
                                val local = LocalHomeEditBridge.current
                                if (tab != MainTab.HOME) assertNull(local)
                                if (tab == MainTab.HOME) SideEffect { bridge = local }
                                Text("当前${tab.title}")
                            }
                        }
                    }
                    composable<SettingsRoute> { Text("设置入口") }
                }
            }
            val root = activity.root
            val home = nav.currentBackStackEntry
            root.node("当前发现")
            nav.navigate(SettingsRoute)
            root.frames(40)
            nav.customizeHome(checkNotNull(nav.currentBackStackEntry))
            root.frames(40)
            assertSame(home, nav.currentBackStackEntry)
            root.node("当前首页")
            val old = checkNotNull(bridge)
            val id = checkNotNull(old.requestId)
            old.consume(id + 1)
            root.frames(2)
            assertEquals(id, bridge?.requestId)
            old.consume(id)
            root.frames(3)
            assertNull(checkNotNull(bridge).requestId)
            val events = mutableListOf<String>()
            val actions = HomeEditActions(true, false, { events += "reset" }, { events += "add" },
                { events += "done" }, { events += "cancel" })
            fun click(title: String) = assertTrue(root.node(title).config[SemanticsActions.OnClick].action!!.invoke())
            for ((size, docked) in listOf(400.dp to true, 400.dp to false, 840.dp to false)) {
                width = size
                floating = docked
                root.frames(5)
                val owner = checkNotNull(bridge)
                assertNull(owner.requestId)
                owner.publish(actions)
                root.frames(4)
                assertFalse(root.semanticsOwner.getAllSemanticsNodes(true).any { SemanticsProperties.Selected in it.config })
                events.clear()
                click("恢复默认")
                click("添加模块")
                click("完成")
                owner.publish(actions.copy(saving = true))
                root.frames(4)
                assertTrue(SemanticsProperties.Disabled in root.node("完成").config)
                activity.onBackPressedDispatcher.onBackPressed()
                assertEquals(listOf("reset", "add", "done"), events)
                owner.publish(actions.copy(canAdd = false))
                root.frames(4)
                assertTrue(SemanticsProperties.Disabled in root.node("添加模块").config)
                activity.onBackPressedDispatcher.onBackPressed()
                assertEquals("cancel", events.last())
                owner.publish(null)
                root.frames(4)
                assertTrue(root.node("首页", true).config[SemanticsProperties.Selected])
            }
            click("发现")
            root.frames(40)
            old.publish(actions)
            root.frames(4)
            root.node("当前发现")
            click("首页")
            root.frames(40)
            assertNull(checkNotNull(bridge).requestId)
            assertTrue(root.node("首页", true).config[SemanticsProperties.Selected])
        }
    }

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
    fun followBackAndNotificationsPreserveTabStateAndNeverPopTheRoot() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            var width by mutableStateOf(850.dp)
            val window = object : WindowInfo {
                override val isWindowFocused = true
                override val containerDpSize get() = DpSize(width, 800.dp)
            }
            val nav = navigation(activity) { controller ->
                CompositionLocalProvider(LocalWindowInfo provides window) {
                    MainTabs(controller, checkNotNull(controller.currentBackStackEntry), true, true) { tab, leave ->
                        var count by rememberSaveable { mutableIntStateOf(0) }
                        if (tab == MainTab.FOLLOW) Text("返回原标签", Modifier.clickable(onClick = leave))
                        else Text("${tab.title}内容$count", Modifier.clickable { count++ })
                    }
                }
            }
            val root = activity.root
            val main = shadowOf(Looper.getMainLooper())
            val home = nav.currentBackStackEntry
            fun tap(label: String) {
                assertTrue(root.node(label).config[SemanticsActions.OnClick].action!!.invoke())
                main.idleFor(Duration.ofMillis(450))
            }
            tap("分类")
            tap("分类内容0")
            tap("追更")
            root.node("返回原标签")
            assertSame(home, nav.currentBackStackEntry)
            tap("返回原标签")
            root.node("分类内容1")
            tap("追更")
            nav.consumePendingRoutes(mutableListOf(FollowRoute, FollowRoute))
            main.idleFor(Duration.ofMillis(900))
            assertTrue(nav.currentDestination!!.hasRoute<FollowRoute>())
            assertTrue(nav.popBackStack())
            main.idleFor(Duration.ofMillis(900))
            root.node("返回原标签")
            activity.onBackPressedDispatcher.onBackPressed()
            main.idleFor(Duration.ofMillis(500))
            root.node("分类内容1")
            assertSame(home, nav.currentBackStackEntry)
            tap("追更")
            root.node("返回原标签")
            width = 400.dp
            Snapshot.sendApplyNotifications()
            main.idleFor(Duration.ofMillis(32))
            assertTrue(root.node("分类").config[SemanticsProperties.Selected])
            root.node("分类内容1")
            width = 850.dp
            Snapshot.sendApplyNotifications()
            main.idleFor(Duration.ofMillis(450))
            assertFalse(root.node("追更").config[SemanticsProperties.Selected])
            root.node("分类内容1")
            assertFalse(activity.isFinishing)
        }
    }

    private fun RootForTest.touch(
        start: Offset, end: Offset = start, cancel: Boolean = false, beforeRelease: () -> Unit = {},
    ) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, at: Offset, elapsed: Long) {
            val event = MotionEvent.obtain(down, down + elapsed, action, at.x, at.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            val handled = (this as View).dispatchTouchEvent(event)
            event.recycle()
            // AndroidComposeView reports false for ACTION_CANCEL after cancelling the stream.
            if (action != MotionEvent.ACTION_CANCEL) assertTrue("Touch $action at $at", handled)
        }
        send(MotionEvent.ACTION_DOWN, start, 0)
        if (end != start) {
            send(MotionEvent.ACTION_MOVE, (start + end) / 2f, 16)
            send(MotionEvent.ACTION_MOVE, end, 32)
        }
        beforeRelease()
        send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, end, 48)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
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
    fun followEntriesOpenDetailsAndReturnToTheSameTab() {
        val layouts = listOf(
            ReVeneraWindowClass.COMPACT to false, ReVeneraWindowClass.COMPACT to true,
            ReVeneraWindowClass.MEDIUM to false, ReVeneraWindowClass.EXPANDED to false,
        )
        for ((size, floating) in layouts) {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                val activity = host.get()
                var selected by mutableStateOf(MainTab.HOME)
                val nav = navigation(activity) {
                    if (size == ReVeneraWindowClass.COMPACT) {
                        CompactNavigationBar(selected, floating, true, { selected = it }, {})
                    } else {
                        WideNavigation(size, selected, { selected = it }, {}, {})
                    }
                }
                val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
                root.measureAndLayoutForTest()
                val tabs = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                    .filter { node ->
                        SemanticsProperties.Selected in node.config && MainTab.entries.any { node.hasLabel(it.title) }
                    }
                val compact = size == ReVeneraWindowClass.COMPACT
                val expected = if (compact) MainTab.compactTabs else MainTab.entries
                assertEquals(expected.size, tabs.size)
                expected.forEach { tab -> assertTrue(tabs.any { it.hasLabel(tab.title) }) }
                val last = if (compact) MainTab.CATEGORIES else MainTab.FOLLOW
                val entry = tabs.single { it.hasLabel(last.title) }
                assertTrue(entry.config[SemanticsActions.OnClick].action?.invoke() == true)
                assertEquals(last, selected)
                val rootEntry = nav.currentBackStackEntry
                nav.openBook("s", "1", "", "", "")
                assertTrue(nav.currentDestination!!.hasRoute<ComicDetailsRoute>())
                nav.popBackStack()
                assertSame(rootEntry, nav.currentBackStackEntry)
                assertEquals(last, selected)
                nav.openFollow()
                assertTrue(nav.currentDestination!!.hasRoute<FollowRoute>())
                val follow = nav.currentBackStackEntry
                val comic = ComicDetailsRoute("source", "漫画/1", "书名", "https://example.org/cover")
                nav.openBook(comic.sourceKey, comic.comicId, comic.title, comic.coverUrl, comic.sharedKey)
                assertEquals(comic, nav.currentBackStackEntry!!.toRoute<ComicDetailsRoute>())
                nav.popBackStack()
                assertSame(follow, nav.currentBackStackEntry)
                nav.popBackStack()
                assertEquals(MainTabRoute(0), nav.currentBackStackEntry!!.toRoute<MainTabRoute>())
            }
        }
    }

    private fun SemanticsNode.hasLabel(label: String) =
        label in config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
            config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }

    // Exercise the app's Hilt graph without starting the follow scheduler or WebDAV sync.
    @Implements(ReVeneraApplication::class, isInAndroidSdk = false)
    class NavigationApplicationShadow : ShadowApplication() {
        @Implementation fun onCreate() = Unit
    }

    @Test
    @Config(
        sdk = [33], qualifiers = "w412dp-h900dp",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun settingsFromHomeReturnsThroughTheCategoryList() = checkSettingsNavigation(wide = false)

    @Test
    @Config(
        sdk = [34], qualifiers = "w1024dp-h900dp",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun settingsFromRailReturnsDirectlyToThePreviousScreen() = checkSettingsNavigation(wide = true)

    @Test
    @Config(
        sdk = [34], qualifiers = "w412dp-h900dp",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun customizeHomeFromAppearanceSection() = checkCustomizeHome(wide = false)

    @Test
    @Config(
        sdk = [34], qualifiers = "w1024dp-h900dp",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun customizeHomeFromAppearancePaneSwitchesTabs() = checkCustomizeHome(wide = true)

    @Test
    @Config(
        sdk = [34], qualifiers = "w412dp-h900dp",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun manageHomeModulesFromSettings() = checkHomeModules(wide = false)

    @Test
    @Config(
        sdk = [34], qualifiers = "w1024dp-h900dp",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun manageHomeModulesFromSettingsPane() = checkHomeModules(wide = true)

    @Test
    @Config(
        sdk = [34], qualifiers = "w412dp-h960dp",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun manageHomeModulesInstallAndAddWithoutRestarting() = withHomeShell {
        val activity = (this as View).findViewTreeOnBackPressedDispatcherOwner() as MainActivity
        val uri = Uri.parse("content://modules/weekly.rvp")
        shadowOf(activity.contentResolver).registerInputStreamSupplier(uri) {
            File(checkNotNull(System.getProperty("home.package.weekly"))).inputStream()
        }
        tapAndSettle(node("设置"))
        tapAndSettle(node("模块"))
        tapAndSettle(node("从文件安装模块"))
        val picker = shadowOf(activity).nextStartedActivityForResult.intent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
        shadowOf(activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(uri))
        dialogClick("我已核对发布者指纹")
        dialogClick("安装")
        assertEquals(ToggleableState.Off, node("显示 community.weekly").config[SemanticsProperties.ToggleableState])
        tapAndSettle(node("自定义首页"))
        tapAndSettle(node("添加模块"))
        dialogClick("community.weekly")
        node("拖动community.weekly")
        tapAndSettle(node("完成"))
        node("community.weekly")
        node("v1.2.0 · 未授权")
        tapAndSettle(node("设置"))
        tapAndSettle(node("模块"))
        assertEquals(ToggleableState.On, node("显示 community.weekly").config[SemanticsProperties.ToggleableState])
    }

    private fun RootForTest.dialogClick(label: String) {
        val button = awaitFrame(label) {
            WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                .filterIsInstance<RootForTest>().filter { it !== this }.firstNotNullOfOrNull { root ->
                    root.measureAndLayoutForTest()
                    root.semanticsOwner.getAllSemanticsNodes(true).firstOrNull {
                        it.hasLabel(label) && SemanticsActions.OnClick in it.config &&
                            SemanticsProperties.Disabled !in it.config
                    }
                }
        }
        assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
        frames(34)
    }

    private fun checkHomeModules(wide: Boolean) = withHomeShell { nav ->
        fun openModules() {
            tapAndSettle(node("设置", rail = wide))
            tapAndSettle(node("模块"))
            node("从文件安装模块")
            if (wide) assertTrue(nav.currentBackStackEntry!!.destination.hasRoute<SettingsRoute>())
            else assertEquals(SettingsSectionRoute("modules"), nav.currentBackStackEntry!!.toRoute<SettingsSectionRoute>())
        }
        fun toggle(label: String, enabled: Boolean) = awaitFrame(label) {
            measureAndLayoutForTest()
            semanticsOwner.getAllSemanticsNodes(true).singleOrNull {
                it.hasLabel(label) && it.config.getOrNull(SemanticsProperties.ToggleableState) ==
                    (if (enabled) ToggleableState.On else ToggleableState.Off) && SemanticsProperties.Disabled !in it.config
            }
        }
        val labels = listOf("每日推荐", "快捷入口", "继续阅读")
        openModules()
        for (label in labels) {
            tapAndSettle(toggle(label, true))
            toggle(label, false)
        }
        nav.popBackStack<MainTabRoute>(inclusive = false)
        frames(60)
        assertFalse(semanticsOwner.getAllSemanticsNodes(true).any { it.hasLabel("本地") })
        // With counts and content still disabled, navigation stays available on every window size.
        fun openShelf(label: String) {
            tapAndSettle(node("书库"))
            dialogClick(label)
        }
        openShelf("本地漫画")
        assertTrue(nav.currentDestination!!.hasRoute<LibraryRoute>())
        tapAndSettle(node("下载队列"))
        assertTrue(nav.currentDestination!!.hasRoute<DownloadsRoute>())
        nav.popBackStack<MainTabRoute>(inclusive = false)
        frames(60)
        openShelf("阅读历史")
        assertTrue(nav.currentDestination!!.hasRoute<HistoryRoute>())
        nav.popBackStack<MainTabRoute>(inclusive = false)
        frames(60)
        openShelf("图片收藏")
        assertTrue(nav.currentDestination!!.hasRoute<ImageFavoritesRoute>())
        nav.popBackStack<MainTabRoute>(inclusive = false)
        frames(60)
        openModules()
        labels.forEach { toggle(it, false) }
        tapAndSettle(toggle("快捷入口", false))
        toggle("快捷入口", true)
        tapAndSettle(node("自定义首页"))
        assertTrue(nav.currentBackStackEntry!!.destination.hasRoute<MainTabRoute>())
        node("添加模块")
        node("隐藏快捷入口")
        tapAndSettle(node("完成"))
        node("本地")
    }

    private fun checkCustomizeHome(wide: Boolean) {
        val delivered = mutableListOf<Long>()
        lateinit var saved: Bundle
        // Use the home slot to observe and acknowledge the same request the editor receives.
        withHomeShell(badge = {
            val bridge = LocalHomeEditBridge.current
            LaunchedEffect(bridge?.requestId) {
                bridge?.requestId?.let { id ->
                    delivered += id
                    bridge.consume(id)
                }
            }
        }) { nav ->
            val root = checkNotNull(nav.currentBackStackEntry)
            val handle = root.savedStateHandle
            if (wide) {
                tapAndSettle(node("发现", rail = true))
                assertTrue(node("发现", rail = true).config[SemanticsProperties.Selected])
            }
            tapAndSettle(node("设置", rail = wide))
            val settings = checkNotNull(nav.currentBackStackEntry)
            assertTrue(settings.destination.hasRoute<SettingsRoute>())
            tapAndSettle(node("外观"))
            if (wide) {
                assertSame(settings, nav.currentBackStackEntry)
            } else {
                assertEquals(SettingsSectionRoute("appearance"), nav.currentBackStackEntry!!.toRoute<SettingsSectionRoute>())
            }
            val customize = checkNotNull(node("自定义首页").config[SemanticsActions.OnClick].action)
            assertTrue(customize())
            assertSame(root, nav.currentBackStackEntry)
            assertTrue(root.destination.hasRoute<MainTabRoute>())
            assertNull(nav.previousBackStackEntry)
            val id = checkNotNull(handle.get<Long>("customizeHome"))
            assertTrue(id > 0)
            // A second click from the exiting settings composition cannot create a new request.
            customize()
            assertEquals(id, handle.get<Long>("customizeHome"))
            frames(60)
            // Only active HOME receives the bridge. The editor replaces the selected tab when mounted.
            assertEquals(listOf(id), delivered)
            val nodes = semanticsOwner.getAllSemanticsNodes(true)
            assertTrue(nodes.any { it.hasLabel(MainTab.HOME.title) && it.config.getOrNull(SemanticsProperties.Selected) == true } ||
                nodes.any { it.hasLabel("添加模块") && SemanticsActions.OnClick in it.config })
            assertNull(handle.get<Long>("customizeHome"))
            saved = checkNotNull(nav.saveState())
        }
        // Rebuild the stack at the opposite width, without retaining the old ViewModelStore.
        RuntimeEnvironment.setQualifiers(if (wide) "+w412dp-h900dp-port" else "+w900dp-h412dp-land")
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val nav = navigation(host.get(), saved)
            val handle = checkNotNull(nav.currentBackStackEntry).savedStateHandle
            assertNull(handle.get<Long>("customizeHome"))
            nav.navigate(SettingsRoute)
            nav.customizeHome(checkNotNull(nav.currentBackStackEntry))
            assertTrue(checkNotNull(handle.get<Long>("customizeHome")) > delivered.single())
        }
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h800dp-port",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun predictiveSettingsBackPreviewsTheSameRootInsetsOnCancelAndCommit() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { host ->
            val activity = host.get()
            val root = activity.root
            val original = root.node("首页", rail = true).boundsInRoot
            assertTrue(root.node("设置").config[SemanticsActions.OnClick].action!!.invoke())
            root.frames(32)
            val settings = root.node("外观").boundsInRoot
            val back = activity.onBackPressedDispatcher
            fun preview() {
                back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
                root.frames(2)
                back.dispatchOnBackProgressed(BackEventCompat(100f, 80f, 0.55f, BackEventCompat.EDGE_LEFT))
                root.frames(6)
                val moved = root.node("外观").boundsInRoot
                assertTrue("Settings did not move: $settings -> $moved", moved.left > settings.left)
                assertEquals((root as View).width / 4f * .55f, moved.left - settings.left, 1f)
                assertEquals(settings.top, moved.top, 1f)
                val bar = root.node("首页", rail = true).boundsInRoot
                assertEquals(original.top, bar.top, 1f)
                assertEquals(original.bottom, bar.bottom, 1f)
            }
            preview()
            back.dispatchOnBackCancelled()
            root.frames(32)
            assertEquals(settings, root.node("外观").boundsInRoot)
            preview()
            back.onBackPressed()
            root.frames(32)
            assertEquals(original, root.node("首页", rail = true).boundsInRoot)
            assertFalse(activity.isFinishing)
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

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h800dp-port",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun homeStripFollowOpensAnIndependentRouteAndReturnsHome() = withHomeShell { nav ->
        val home = nav.currentBackStackEntry
        assertTrue(node("首页", rail = true).config[SemanticsProperties.Selected])
        tapAndSettle(shortcut("追更"))
        assertTrue(nav.currentDestination!!.hasRoute<FollowRoute>())
        node("追更设置")
        tapAndSettle(node("返回"))
        assertSame(home, nav.currentBackStackEntry)
        assertTrue(node("首页", rail = true).config[SemanticsProperties.Selected])
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h800dp-port",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun homeStripLocalOpensDownloadsFromTheLibraryToolbarAndBack() = withHomeShell { nav ->
        val home = nav.currentBackStackEntry
        assertFalse(semanticsOwner.getAllSemanticsNodes(true).any { it.hasLabel("下载队列") })
        tapAndSettle(shortcut("本地"))
        assertTrue(nav.currentDestination!!.hasRoute<LibraryRoute>())
        val library = nav.currentBackStackEntry
        node("本地漫画")
        val downloads = node("下载队列")
        assertTrue("下载队列" in downloads.config[SemanticsProperties.ContentDescription])
        tapAndSettle(downloads)
        assertTrue(nav.currentDestination!!.hasRoute<DownloadsRoute>())
        node("暂无下载任务")
        tapAndSettle(node("返回"))
        assertSame(library, nav.currentBackStackEntry)
        tapAndSettle(node("返回"))
        assertSame(home, nav.currentBackStackEntry)
        shortcut("本地")
    }

    private fun RootForTest.frames(count: Int) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(count) {
            Snapshot.sendApplyNotifications()
            main.idleFor(Duration.ofMillis(16))
            measureAndLayoutForTest()
        }
    }

    private fun RootForTest.badgeCount(id: String) = semanticsOwner.getAllSemanticsNodes(false).count {
        it.config.getOrNull(SemanticsProperties.TestTag) == "settings.$id.badge"
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h850dp-mdpi",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun settingsSectionSharesBoundsAndPredictiveBackCanCancelOrCommit() {
        lateinit var shared: SharedTransitionScope
        withHomeShell(badge = { shared = checkNotNull(LocalSharedTransitionScope.current) }) { nav ->
            assertTrue(node("设置").config[SemanticsActions.OnClick].action!!.invoke())
            frames(40)
            val parent = nav.currentBackStackEntry
            assertEquals(1, badgeCount("appearance"))
            assertTrue(node("外观").config[SemanticsActions.OnClick].action!!.invoke())
            frames(5)
            val detail = nav.currentBackStackEntry
            assertNotSame("二级设置没有独立栈条目", parent, detail)
            assertEquals(SettingsSectionRoute("appearance"), detail!!.toRoute<SettingsSectionRoute>())
            assertTrue("设置卡片未共享", shared.isTransitionActive)
            frames(60)
            assertFalse(shared.isTransitionActive)
            assertEquals(1, badgeCount("appearance"))
            val original = node("颜色模式").boundsInRoot
            val back = checkNotNull((this as View).findViewTreeOnBackPressedDispatcherOwner()).onBackPressedDispatcher
            fun preview() {
                back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
                frames(2)
                back.dispatchOnBackProgressed(BackEventCompat(100f, 80f, .55f, BackEventCompat.EDGE_LEFT))
                frames(6)
                assertSame(detail, nav.currentBackStackEntry)
                assertTrue("返回未共享", shared.isTransitionActive)
                assertEquals(2, badgeCount("appearance")) // One per visible destination.
            }
            preview()
            back.dispatchOnBackCancelled()
            frames(40)
            assertSame(detail, nav.currentBackStackEntry)
            assertEquals(original, node("颜色模式").boundsInRoot)
            assertEquals(1, badgeCount("appearance"))
            assertFalse(shared.isTransitionActive)
            preview()
            back.onBackPressed()
            frames(40)
            assertSame(parent, nav.currentBackStackEntry)
            assertEquals(1, badgeCount("appearance"))
            assertFalse(shared.isTransitionActive)
            node("调试")
        }
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h850dp-mdpi",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun settingsSectionTracksTheSameParentAcrossTheDualPaneBreakpoint() {
        var width by mutableStateOf(719.dp)
        lateinit var shared: SharedTransitionScope
        withHomeShell(
            badge = { shared = checkNotNull(LocalSharedTransitionScope.current) },
            modifier = { Modifier.requiredSize(width, 850.dp) },
        ) { nav ->
            nav.navigate(SettingsRoute)
            frames(40)
            val parent = nav.currentBackStackEntry
            assertTrue(node("外观").config[SemanticsActions.OnClick].action!!.invoke())
            frames(60)
            assertNotSame(parent, nav.currentBackStackEntry)
            width = 720.dp
            frames(6)
            assertFalse(shared.isTransitionActive)
            frames(40)
            assertSame(parent, nav.currentBackStackEntry)
            assertEquals(1, badgeCount("appearance"))
            node("颜色模式")
            assertTrue(node("网络").config[SemanticsActions.OnClick].action!!.invoke())
            frames(6)
            assertSame(parent, nav.currentBackStackEntry)
            node("代理")
            assertFalse(shared.isTransitionActive)
            width = 719.dp
            frames(60)
            assertSame(parent, nav.previousBackStackEntry)
            assertEquals(SettingsSectionRoute("network"), nav.currentBackStackEntry!!.toRoute<SettingsSectionRoute>())
            assertEquals(1, badgeCount("network"))
            node("代理")
            assertTrue(nav.popBackStack())
            frames(60)
            assertSame(parent, nav.currentBackStackEntry)
            node("调试")
        }
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h850dp-mdpi",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun settingsSectionWithoutParentIsReplacedByTheSettingsList() = withHomeShell { nav ->
        val home = nav.currentBackStackEntry
        nav.navigate(SettingsSectionRoute("appearance"))
        frames(48)
        assertTrue(nav.currentDestination!!.hasRoute<SettingsRoute>())
        assertSame(home, nav.previousBackStackEntry)
        node("外观")
        assertTrue(nav.popBackStack())
        frames(40)
        assertSame(home, nav.currentBackStackEntry)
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

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h850dp-mdpi",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun restoredSectionMovesBetweenAChildRouteAndTheSelectedPane() {
        ShadowChoreographer.setPaused(true)
        // Discard each Activity and its ViewModelStore. Restore only its saved navigation state.
        var saved: Bundle? = null
        fun atWidth(width: Int, check: RootForTest.(MainActivity) -> Unit) {
            RuntimeEnvironment.setQualifiers("+w${width}dp")
            val controller = Robolectric.buildActivity(MainActivity::class.java)
            (saved?.let(controller::setup) ?: controller.setup()).use { host ->
                host.get().root.check(host.get())
                // Snapshot before destroying the old composition, as the system does on process death.
                val parcel = Parcel.obtain()
                try {
                    parcel.writeBundle(Bundle().also { host.pause().saveInstanceState(it) })
                    parcel.setDataPosition(0)
                    saved = parcel.readBundle(MainActivity::class.java.classLoader)
                } finally {
                    parcel.recycle()
                }
            }
        }
        atWidth(400) {
            assertTrue(node("设置").config[SemanticsActions.OnClick].action!!.invoke())
            frames(40)
            assertTrue(node("外观").config[SemanticsActions.OnClick].action!!.invoke())
            frames(60)
            node("颜色模式")
        }
        atWidth(720) {
            node("颜色模式")
            frames(60)
            assertEquals(1, badgeCount("appearance"))
            assertTrue(node("网络").config[SemanticsActions.OnClick].action!!.invoke())
            node("代理")
            frames(60)
            assertEquals(1, badgeCount("network"))
        }
        atWidth(400) { activity ->
            node("代理")
            frames(60)
            assertEquals(1, badgeCount("network"))
            assertEquals(0, badgeCount("appearance"))
            activity.onBackPressedDispatcher.onBackPressed()
            frames(60)
            node("调试")
            activity.onBackPressedDispatcher.onBackPressed()
            frames(60)
            node("本地")
            assertFalse(activity.isFinishing)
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

    private fun withHomeShell(
        badge: (@Composable () -> Unit)? = null,
        appearance: () -> AppearanceSettings = { AppearanceSettings() },
        modifier: () -> Modifier = { Modifier },
        contrast: Boolean = false,
        check: RootForTest.(NavHostController) -> Unit,
    ) {
        // Use one frame clock from Activity setup through the final Compose frame in @After.
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(MainActivity::class.java).setup().use { host ->
            val activity = host.get()
            lateinit var nav: NavHostController
            activity.setContent {
                ReVeneraTheme {
                    nav = rememberNavController()
                    CompositionLocalProvider(LocalHomeLogoBadge provides badge) {
                        val content = @Composable { ReVeneraAppShell(appearance(), activity.downloads, nav, null, modifier()) }
                        if (contrast) {
                            MaterialTheme(
                                colorScheme = MaterialTheme.colorScheme.copy(
                                    surface = Color.Black, background = Color.Black, surfaceContainerLow = Color.White,
                                ),
                                content = content,
                            )
                        } else content()
                    }
                }
            }
            val root = activity.root
            root.node("本地")
            root.check(nav)
        }
    }

    private fun RootForTest.shortcut(label: String) = awaitFrame(label) {
        measureAndLayoutForTest()
        semanticsOwner.getAllSemanticsNodes(true).singleOrNull {
            it.hasLabel(label) && SemanticsProperties.StateDescription in it.config &&
                SemanticsActions.OnClick in it.config && SemanticsProperties.Selected !in it.config
        }
    }

    private fun RootForTest.tapAndSettle(node: SemanticsNode) {
        assertFalse(node.boundsInRoot.isEmpty)
        touch(node.boundsInRoot.center)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h800dp-port",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    fun homeOffersAnIconOnlyAfterEightTapsInSupportedBuilds() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { host ->
            val activity = host.get()
            val root = activity.root
            root.node("本地")
            val logo = root.node("ReVenera")
            val icons = activity.appIconController.icons
            val tap = logo.config.getOrNull(SemanticsActions.OnClick)?.action
            assertEquals(BuildConfig.REVENERA_DRAGON_ICON, tap != null)
            assertEquals(2, icons.value.size)
            if (!BuildConfig.REVENERA_DRAGON_ICON) {
                assertNull(tap)
                assertNull(logo.config.getOrNull(SemanticsProperties.StateDescription))
                assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
                assertFalse(root.semanticsOwner.getAllSemanticsNodes(true).any {
                    it.hasLabel("白龙娘") || it.hasLabel("你发现了白龙娘！") || it.hasLabel("使用白龙娘")
                })
                return
            }
            repeat(7) { assertTrue(checkNotNull(tap).invoke()) }
            assertEquals(2, icons.value.size)
            assertTrue(checkNotNull(tap).invoke())
            val extra = icons.value.single { it.id !in setOf("write", "classic") }
            assertFalse(extra.selected)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
            val dialog = checkNotNull(ShadowDialog.getLatestDialog()).window!!.decorView
                .allViews.filterIsInstance<RootForTest>().single()
            dialog.node("你发现了白龙娘！")
            assertTrue(dialog.node("使用白龙娘").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(extra.id, icons.value.single { it.selected }.id)
        }
    }

    @Test
    @Config(
        sdk = [34], qualifiers = "w400dp-h800dp-port",
        application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
    )
    @Suppress("DEPRECATION")
    fun documentPickerBypassesOnePromptButNextBackgroundReturnRequiresAuthentication() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { host ->
            val activity = host.get()
            val root = activity.root
            root.node("本地")
            val enableLock = activity.lifecycleScope.launch {
                activity.appSettingsStore.update { it.copy(authorizationRequired = true) }
            }
            awaitFrame("开启锁定") { enableLock.takeIf { it.isCompleted && !it.isCancelled } }
            assertTrue(root.node("设置").config[SemanticsActions.OnClick].action!!.invoke())
            val appearanceId = root.node("外观").id

            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip")
            activity.startActivityForResult(picker, 42, null)
            host.pause()
            assertEquals(appearanceId, root.node("外观").id)
            assertFalse(root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).any { it.hasLabel("应用已锁定") })
            assertNull(ShadowBiometricPrompt.getCurrentPrompt())
            host.stop().restart().start()
            shadowOf(activity).receiveResult(picker, Activity.RESULT_CANCELED, null)
            host.resume()
            root.node("外观")
            assertNull(ShadowBiometricPrompt.getCurrentPrompt())

            host.pause()
            root.node("应用已锁定")
            host.stop().restart().start().resume()
            root.node("正在验证身份…")
            ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
            root.node("外观")
        }
    }

    private fun checkSettingsNavigation(wide: Boolean) {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { host ->
            val root = host.get().root
            val main = shadowOf(Looper.getMainLooper())
            fun click(label: String, rail: Boolean = false) {
                assertTrue(label, root.node(label, rail).config[SemanticsActions.OnClick].action?.invoke() == true)
                main.idleFor(Duration.ofMillis(500))
            }

            click("设置", rail = wide)
            click("调试")
            click("管理漫画源")
            root.node("源列表")
            click("返回")
            click("JavaScript 求值器")
            root.node("运行")
            click("返回")
            root.node("重载漫画源")
            if (!wide) {
                click("返回")
                root.node("外观")
            }
            click("返回")
            root.node("本地")
        }
    }

    private val ComponentActivity.root: RootForTest
        get() {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            return window.decorView.allViews.filterIsInstance<RootForTest>().single()
        }

    // Pump the UI while the initial DataStore snapshot loads.
    private inline fun <T : Any> awaitFrame(label: String, lookup: () -> T?): T {
        val main = shadowOf(Looper.getMainLooper())
        repeat(300) {
            Snapshot.sendApplyNotifications()
            main.idleFor(Duration.ofMillis(32))
            lookup()?.let { return it }
            Thread.sleep(2) // DataStore uses real IO threads, independent of Robolectric's virtual time.
        }
        error("等待「$label」超时")
    }

    private fun RootForTest.node(label: String, rail: Boolean = false): SemanticsNode =
        awaitFrame(label) {
            measureAndLayoutForTest()
            semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).firstOrNull {
                it.hasLabel(label) && (!rail || SemanticsProperties.Selected in it.config)
            }
        }

    private fun send(text: String) =
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

    private fun navigation(
        activity: ComponentActivity,
        state: Bundle? = null,
        home: @Composable (TestNavHostController) -> Unit = {},
    ): TestNavHostController {
        val nav = TestNavHostController(activity)
        nav.navigatorProvider.addNavigator(ComposeNavigator())
        nav.navigatorProvider.addNavigator(DialogNavigator())
        if (state != null) nav.restoreState(state)
        activity.setContent {
            NavHost(nav, startDestination = MainTabRoute(0)) {
                composable<MainTabRoute> { home(nav) }
                composable<SettingsRoute> {}
                composable<FollowRoute> {}
                composable<ComicDetailsRoute> {}
                composable<CategoryComicsRoute> {}
                composable<SearchRoute> {}
                composable<ReaderRootRoute> {}
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        return nav
    }
}
