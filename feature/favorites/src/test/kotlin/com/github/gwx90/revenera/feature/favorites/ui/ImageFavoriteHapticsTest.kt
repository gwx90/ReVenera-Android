package com.github.gwx90.revenera.feature.favorites.ui

import android.os.Looper
import android.os.SystemClock
import android.os.VibratorManager
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraRadii
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.feature.library.ui.ProvideSwipeNeighbors
import com.github.gwx90.revenera.feature.library.ui.SwipeRemoval
import java.time.Duration
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageFavoriteHapticsTest {
    @After fun drainFrames() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))

    @Test fun previewLongPressAndSelectionHaveDistinctFeedback() = exercise(true)
    @Test fun mutedGesturesStillPreviewAndToggle() = exercise(false)

    @Test fun scrollingTheImageStripDoesNotRemoveItsGroup() {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        val row = LazyListState()
        var removals = 0
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            lateinit var view: View
            host.get().setContent {
                view = LocalView.current
                val grid = rememberLazyGridState()
                val height = with(LocalDensity.current) {
                    host.get().resources.displayMetrics.heightPixels.toDp()
                }
                ProvideSwipeNeighbors(grid) {
                    LazyVerticalGrid(GridCells.Fixed(1), state = grid) {
                        item(key = "group") {
                            SwipeRemoval({ removals++ }, shape = RoundedCornerShape(ReVeneraRadii.Card), itemKey = "group") {
                                LazyRow(Modifier.height(height), state = row) {
                                    items(3) { Box(Modifier.fillParentMaxSize().imageFavoriteGestures(false, {}, {})) }
                                }
                            }
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(96))
            val start = SystemClock.uptimeMillis()
            fun send(action: Int, x: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    view.width * x, view.height / 2f, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                view.dispatchTouchEvent(event)
                event.recycle()
                main.idleFor(Duration.ofMillis(16))
            }
            send(MotionEvent.ACTION_DOWN, .9f)
            send(MotionEvent.ACTION_MOVE, .7f)
            send(MotionEvent.ACTION_MOVE, .15f)
            send(MotionEvent.ACTION_UP, .15f)
            main.idleFor(Duration.ofMillis(720))
            assertTrue(row.firstVisibleItemIndex > 0 || row.firstVisibleItemScrollOffset > 0)
            assertEquals(0, removals)
        }
    }

    private fun exercise(enabled: Boolean) {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        var selecting by mutableStateOf(false)
        var previews = 0
        val effects = mutableListOf<String>()
        val probe = object : ReVeneraHaptics, HapticFeedback {
            override fun tap() { effects += "tap" }
            override fun select() { effects += "select" }
            override fun longPress() { effects += "long" }
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { effects += "platform" }
        }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val vibrator = shadowOf(checkNotNull(activity.getSystemService(VibratorManager::class.java)).defaultVibrator)
            vibrator.setHasVibrator(true)
            lateinit var view: View
            // Schedule gesture delays on Robolectric's looper along with touch and frame events.
            val recomposer = Recomposer(activity.lifecycleScope.coroutineContext)
            activity.lifecycleScope.launch(AndroidUiDispatcher.Main) { recomposer.runRecomposeAndApplyChanges() }
            activity.setContent(recomposer) {
                ReVeneraTheme(hapticFeedback = enabled) {
                    view = LocalView.current
                    CompositionLocalProvider(
                        LocalHapticFeedback provides probe,
                        LocalReVeneraHaptics provides if (enabled) probe else LocalReVeneraHaptics.current,
                    ) {
                        Box(Modifier.fillMaxSize().imageFavoriteGestures(
                            selecting, onPreview = { previews++ }, onToggle = { selecting = !selecting },
                        ))
                    }
                }
            }
            main.idleFor(Duration.ofMillis(64))
            fun touch(end: Int = MotionEvent.ACTION_UP, hold: Long = 32L) {
                val start = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, end)) {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 40f, 40f, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    val handled = view.dispatchTouchEvent(event)
                    event.recycle()
                    if (action == MotionEvent.ACTION_DOWN) assertTrue(handled)
                    Snapshot.sendApplyNotifications()
                    main.idleFor(Duration.ofMillis(if (action == MotionEvent.ACTION_DOWN) hold else 64L))
                }
            }
            touch(MotionEvent.ACTION_CANCEL)
            main.idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong()))
            assertEquals(0, previews)
            assertFalse(selecting)
            assertTrue(effects.isEmpty())
            touch()
            assertEquals(1, previews)
            assertFalse(selecting)
            assertEquals(if (enabled) listOf("tap") else emptyList(), effects)
            touch(hold = ViewConfiguration.getLongPressTimeout() + 64L)
            assertTrue(selecting)
            assertEquals(if (enabled) listOf("tap", "long") else emptyList(), effects)
            touch()
            assertFalse(selecting)
            assertEquals(1, previews)
            assertEquals(if (enabled) listOf("tap", "long", "select") else emptyList(), effects)
            assertNull(vibrator.vibrationAttributesFromLastVibration)
        }
    }
}
