package com.github.gwx90.revenera

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.github.gwx90.revenera.core.designsystem.HomeEditActions
import com.github.gwx90.revenera.core.designsystem.HomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalHomeEditBridge
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog

internal class HomeNavHostTest : NavHostFixture() {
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
}
