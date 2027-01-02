package com.github.gwx90.revenera.feature.reader

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.allViews
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class ReaderUiFixture : ReaderFixture() {
    protected fun RootForTest.control(label: String) = semanticsOwner.getAllSemanticsNodes(true).firstOrNull {
        SemanticsActions.OnClick in it.config &&
            (label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label })
    }

    protected fun RootForTest.label(text: String) = semanticsOwner.getAllSemanticsNodes(false).firstOrNull {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { value -> value.text == text }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    protected fun withLiveReader(
        reduce: Boolean = false,
        haptics: ReVeneraHaptics = RecordingHaptics(),
        test: (ComponentActivity, (() -> Boolean) -> Unit) -> Unit,
    ) {
        // Real Room and QuickJS I/O must finish before the virtual UI frame clock starts.
        runBlocking { open() }
        withUi(content = {
            CompositionLocalProvider(LocalReduceMotion provides reduce, LocalReVeneraHaptics provides haptics) {
                MaterialExpressiveTheme {
                    ReaderRoute("reader_test", "id", 1, 1, 2, {}, vm)
                }
            }
        }) { activity, awaitUi, _ ->
            awaitUi { volume.listener != null }
            test(activity, awaitUi)
        }
    }

    protected fun withUi(
        widthPx: Int = 360,
        content: @Composable () -> Unit,
        test: (ComponentActivity, (() -> Boolean) -> Unit, Recomposer) -> Unit,
    ) {
        Dispatchers.setMain(StandardTestDispatcher(main.scheduler))
        val clock = BroadcastFrameClock()
        val ui = StandardTestDispatcher(main.scheduler) + clock
        val recomposer = Recomposer(ui)
        val runner = CoroutineScope(ui).launch { recomposer.runRecomposeAndApplyChanges() }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = activity.window.decorView
        fun awaitUi(ready: () -> Boolean) {
            repeat(240) {
                main.scheduler.advanceTimeBy(16)
                Snapshot.sendApplyNotifications()
                clock.sendFrame(main.scheduler.currentTime * 1_000_000L)
                main.scheduler.runCurrent()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, widthPx, 800)
                root.allViews.filterIsInstance<RootForTest>().forEach { it.measureAndLayoutForTest() }
                if (ready()) return
                // Image decode, release and cache I/O run on real threads.
                // Give them time between probes without skipping virtual frames.
                Thread.sleep(8)
            }
            error("UI did not settle in " + vm.state.value)
        }
        try {
            activity.setContent(recomposer, content)
            test(activity, ::awaitUi, recomposer)
            controller.pause()
            awaitUi { volume.listener == null }
            assertFalse(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
        } finally {
            controller.stop().destroy()
            recomposer.cancel()
            runner.cancel()
            main.scheduler.runCurrent()
        }
    }
}
