package com.github.gwx90.revenera

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.designsystem.ReVeneraWindowClass
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.feature.details.ui.ReadingPoint
import com.github.gwx90.revenera.feature.settings.AuthResult
import com.github.gwx90.revenera.privacy.PrivacyController
import com.github.gwx90.revenera.privacy.PrivacyState
import com.github.gwx90.revenera.push.OPEN_FOLLOW
import java.time.Duration
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt

internal class BrowseNavHostTest : NavHostFixture() {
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

    private fun send(text: String) =
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
}
