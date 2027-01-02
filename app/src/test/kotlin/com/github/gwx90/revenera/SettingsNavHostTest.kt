package com.github.gwx90.revenera

import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import java.time.Duration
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
import org.robolectric.shadows.ShadowChoreographer

internal class SettingsNavHostTest : NavHostFixture() {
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
}
