package com.github.gwx90.revenera

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.allViews
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.DialogNavigator
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.testing.TestNavHostController
import com.github.gwx90.revenera.core.datastore.AppearanceSettings
import com.github.gwx90.revenera.core.designsystem.LocalHomeLogoBadge
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
internal abstract class NavHostFixture {
    @After
    fun finishPostedComposeFrames() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    protected fun RootForTest.touch(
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

    protected fun SemanticsNode.hasLabel(label: String) =
        label in config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
            config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }

    protected fun RootForTest.frames(count: Int) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(count) {
            Snapshot.sendApplyNotifications()
            main.idleFor(Duration.ofMillis(16))
            measureAndLayoutForTest()
        }
    }

    protected fun RootForTest.badgeCount(id: String) = semanticsOwner.getAllSemanticsNodes(false).count {
        it.config.getOrNull(SemanticsProperties.TestTag) == "settings.$id.badge"
    }

    protected fun withHomeShell(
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

    protected fun RootForTest.shortcut(label: String) = awaitFrame(label) {
        measureAndLayoutForTest()
        semanticsOwner.getAllSemanticsNodes(true).singleOrNull {
            it.hasLabel(label) && SemanticsProperties.StateDescription in it.config &&
                SemanticsActions.OnClick in it.config && SemanticsProperties.Selected !in it.config
        }
    }

    protected fun RootForTest.tapAndSettle(node: SemanticsNode) {
        assertFalse(node.boundsInRoot.isEmpty)
        touch(node.boundsInRoot.center)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    protected val ComponentActivity.root: RootForTest
        get() {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            return window.decorView.allViews.filterIsInstance<RootForTest>().single()
        }

    // Pump the UI while the initial DataStore snapshot loads.
    protected inline fun <T : Any> awaitFrame(label: String, lookup: () -> T?): T {
        val main = shadowOf(Looper.getMainLooper())
        repeat(300) {
            Snapshot.sendApplyNotifications()
            main.idleFor(Duration.ofMillis(32))
            lookup()?.let { return it }
            Thread.sleep(2) // DataStore uses real IO threads, independent of Robolectric's virtual time.
        }
        error("等待「$label」超时")
    }

    protected fun RootForTest.node(label: String, rail: Boolean = false): SemanticsNode =
        awaitFrame(label) {
            measureAndLayoutForTest()
            semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).firstOrNull {
                it.hasLabel(label) && (!rail || SemanticsProperties.Selected in it.config)
            }
        }

    protected fun navigation(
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

// Exercise the app's Hilt graph without starting the follow scheduler or WebDAV sync.
@Implements(ReVeneraApplication::class, isInAndroidSdk = false)
internal class NavigationApplicationShadow : ShadowApplication() {
    @Implementation fun onCreate() = Unit
}
