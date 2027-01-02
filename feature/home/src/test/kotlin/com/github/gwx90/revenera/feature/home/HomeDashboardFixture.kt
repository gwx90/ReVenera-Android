package com.github.gwx90.revenera.feature.home

import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.designsystem.HomeEditActions
import com.github.gwx90.revenera.core.designsystem.HomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalHomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalHomeLogoBadge
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalThemeRevealOrigin
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.feature.home.ui.HomeDataStreams
import com.github.gwx90.revenera.feature.home.ui.HomeRoute
import com.github.gwx90.revenera.feature.home.ui.HomeModule
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.resetMain
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer

@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class HomeDashboardFixture : HomeFixture() {
    protected val feedback = mutableListOf<String>()
    protected val origins = mutableListOf<Offset>()
    protected lateinit var recreate: () -> RootForTest
        private set

    class DashboardActivity : ComponentActivity() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(android.widget.FrameLayout(this))
        }
    }

    protected fun withDashboard(
        onLogoEasterEgg: (() -> Unit)? = null,
        navigate: (String) -> Unit = {},
        visible: () -> Boolean = { true },
        dockSearch: () -> Boolean = { false },
        dockInset: () -> Dp = { 0.dp },
        bridge: () -> HomeEditBridge? = { null },
        extra: HomeModule? = null,
        store: ImplicitDataStore = environment.implicit,
        data: HomeDataStreams = streams,
        awaitContent: Boolean = true,
        check: (RootForTest) -> Unit,
    ) {
        // Compose and the lifecycle collector share Robolectric's main looper in the UI tests.
        Dispatchers.resetMain()
        ShadowChoreographer.setPaused(true)
        cancelViewModel()
        openHome(store, extra, data)
        val haptics = object : ReVeneraHaptics {
            override fun tap() { feedback += "tap" }
            override fun select() { feedback += "select" }
            override fun longPress() { feedback += "long" }
        }
        Robolectric.buildActivity(DashboardActivity::class.java).setup().use { controller ->
            val content: @Composable () -> Unit = {
                CompositionLocalProvider(
                    LocalHomeEditBridge provides bridge(),
                    LocalFloatingDockInset provides dockInset(),
                    LocalDockSearchShown provides dockSearch(),
                    LocalHomeLogoBadge provides { Text("测试徽标") },
                    LocalReVeneraHaptics provides haptics,
                    LocalThemeRevealOrigin provides { origins += it },
                ) {
                    if (visible()) HomeRoute(
                        onOpenComic = { source, id, _, _, key -> navigate("open/$source/$id/$key") },
                        onResumeComic = { source, id, ep, page, group -> navigate("resume/$source/$id/$ep/$page/$group") },
                        onOpenHistory = { navigate("history") }, onOpenSources = { navigate("sources") },
                        onOpenSearch = { navigate("search") }, onOpenSettings = { navigate("settings") },
                        viewModel = viewModel,
                        onOpenLibrary = { navigate("shelf") },
                        onOpenImageFavorites = { navigate("images") },
                        onLogoEasterEgg = onLogoEasterEgg,
                        onOpenFollow = { navigate("follow") },
                    )
                }
            }
            fun attach(): RootForTest {
                val activity = controller.get()
                // Keep long-press timeouts and injected MotionEvents on Robolectric's clock.
                val recomposer = Recomposer(activity.lifecycleScope.coroutineContext)
                activity.lifecycleScope.launch(AndroidUiDispatcher.Main) { recomposer.runRecomposeAndApplyChanges() }
                activity.setContent(recomposer, content)
                fun composeRoot() = activity.window.decorView.allViews.filterIsInstance<RootForTest>().singleOrNull()
                awaitUntil {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    composeRoot() != null
                }
                return requireNotNull(composeRoot())
            }
            recreate = {
                val before = controller.get()
                controller.configurationChange(Configuration(before.resources.configuration).apply {
                    orientation = Configuration.ORIENTATION_LANDSCAPE
                    val width = screenWidthDp
                    screenWidthDp = screenHeightDp
                    screenHeightDp = width
                })
                assertTrue(controller.get() !== before)
                controller.visible()
                attach()
            }
            val root = attach()
            awaitUntil {
                root.frame()
                root.shows("ReVenera") && (!awaitContent || (viewModel.state.value.dailyCacheChecked && root.shows("历史")))
            }
            check(root)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
    }

    protected fun RootForTest.frame(ms: Long = 16) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        measureAndLayoutForTest()
    }

    protected fun RootForTest.shows(label: String) = semanticsOwner.getAllSemanticsNodes(true).any {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } ||
            label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    protected fun RootForTest.node(label: String) =
        semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
            it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == label ||
                label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }

    protected fun RootForTest.click(label: String) {
        assertTrue(label, node(label).config[SemanticsActions.OnClick].action!!.invoke())
        frame(80)
    }

    protected fun RootForTest.popup(): RootForTest {
        fun find() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
            .filterIsInstance<RootForTest>().singleOrNull { it !== this }
        awaitUntil { frame(64); find() != null }
        return requireNotNull(find()).apply { frame(500) }
    }

    protected class EditBar {
        val request = mutableStateOf<Long?>(null)
        val consumed = mutableListOf<Long>()
        var actions: HomeEditActions? = null
        fun bridge() = HomeEditBridge(request.value, { consumed += it; request.value = null }, { actions = it })
    }

    protected fun RootForTest.moduleBounds(id: String) = semanticsOwner.getAllSemanticsNodes(false)
        .single { it.config.getOrNull(SemanticsProperties.TestTag) == "home.module.$id" }.boundsInRoot

    protected fun RootForTest.press(start: Offset, end: Offset = start) {
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, point: Offset) {
            val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = 1f; size = 1f }
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer),
                arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                val handled = (this as View).dispatchTouchEvent(e)
                // Entering edit mode removes the blank-space detector before the up event.
                if (action == MotionEvent.ACTION_DOWN) assertTrue(handled)
            } finally {
                e.recycle()
            }
        }
        event(MotionEvent.ACTION_DOWN, start)
        frame(640)
        if (end != start) {
            repeat(8) {
                event(MotionEvent.ACTION_MOVE, start + (end - start) * ((it + 1) / 8f))
                frame(32)
            }
            frame(360)
        }
        event(MotionEvent.ACTION_UP, end)
        frame(96)
    }
}
