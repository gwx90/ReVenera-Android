package com.github.gwx90.revenera.feature.library.ui

import android.app.Application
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
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import coil3.EventListener
import coil3.ImageLoader
import coil3.request.ImageRequest
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.feature.details.ui.ComicImageLoaderEntryPoint
import dagger.hilt.internal.GeneratedComponent
import java.io.File
import java.time.Duration
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComicTileHapticsTest.CoverApp::class)
class ComicTileHapticsTest {
    class CoverApp : Application(), GeneratedComponent, ComicImageLoaderEntryPoint {
        val fileRequests = mutableSetOf<File>()
        private val loader by lazy {
            ImageLoader.Builder(this).eventListener(object : EventListener() {
                override fun onStart(request: ImageRequest) {
                    (request.data as? File)?.let(fileRequests::add)
                }
            }).build()
        }
        override fun imageLoader() = loader
        override fun onTerminate() {
            loader.shutdown()
            super.onTerminate()
        }
    }

    @Test fun tapAndLongPressEachRequestOneEffect() = exercise(true)
    @Test fun mutedTileStillOpensWithoutSystemFeedback() = exercise(false)

    private fun exercise(enabled: Boolean) {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        val actions = mutableListOf<String>()
        val feedback = mutableListOf<String>()
        val probe = object : ReVeneraHaptics, HapticFeedback {
            override fun tap() { feedback += "tap" }
            override fun select() { feedback += "select" }
            override fun longPress() { feedback += "long" }
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { feedback += "platform" }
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
                    // Keep Compose's default long press observable even under a muted theme.
                    CompositionLocalProvider(
                        LocalHapticFeedback provides probe,
                        LocalReVeneraHaptics provides if (enabled) probe else LocalReVeneraHaptics.current,
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            ComicTile("", "local", "1", "History", { actions += "open" },
                                Modifier.width(120.dp), onLongClick = { actions += "details" })
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(64))
            fun gesture(hold: Long, end: Int = MotionEvent.ACTION_UP) {
                val down = SystemClock.uptimeMillis()
                fun send(action: Int) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        view.width / 2f, view.height / 2f, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    val handled = view.dispatchTouchEvent(event)
                    event.recycle()
                    if (action == MotionEvent.ACTION_DOWN) assertTrue(handled)
                }
                send(MotionEvent.ACTION_DOWN)
                main.idleFor(Duration.ofMillis(hold))
                send(end)
                main.idleFor(Duration.ofMillis(64))
            }
            gesture(32, MotionEvent.ACTION_CANCEL)
            main.idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong()))
            assertTrue(actions.isEmpty() && feedback.isEmpty())
            gesture(32)
            assertEquals(listOf("open"), actions)
            assertEquals(if (enabled) listOf("tap") else emptyList(), feedback)
            gesture(ViewConfiguration.getLongPressTimeout() + 64L)
            assertEquals(listOf("open", "details"), actions)
            assertEquals(if (enabled) listOf("tap", "long") else emptyList(), feedback)
            assertNull(vibrator.vibrationAttributesFromLastVibration)
        }
        main.idleFor(Duration.ofMillis(64))
    }
}
