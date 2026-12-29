package com.github.gwx90.revenera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.designsystem.ReVeneraShapes
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.core.designsystem.ReVeneraTypography
import com.github.gwx90.revenera.core.designsystem.ThemeReveal
import com.github.gwx90.revenera.core.model.ThemeColorKey
import com.github.gwx90.revenera.core.model.ThemeMode
import java.time.Duration
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeFeedbackTest {
    private fun advance(ms: Long = 64) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    @After fun finishPostedFrames() = advance()

    @Test
    fun composeFeedbackIsSilentWhenDisabledAndRestoredOnReenable() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val enabled = mutableStateOf(true)
            val calls = mutableListOf<HapticFeedbackType>()
            val platform = object : HapticFeedback {
                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                    calls += hapticFeedbackType
                }
            }
            lateinit var feedback: HapticFeedback
            host.get().setContent {
                CompositionLocalProvider(LocalHapticFeedback provides platform) {
                    ReVeneraTheme(color = ThemeColorKey.PURPLE, hapticFeedback = enabled.value) {
                        feedback = LocalHapticFeedback.current
                    }
                }
            }
            for (on in listOf(true, false, true)) {
                enabled.value = on
                advance()
                if (on) assertSame(platform, feedback)
                feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                assertEquals(if (on) listOf(HapticFeedbackType.LongPress) else emptyList(), calls)
                calls.clear()
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test
    fun revealDrawsNewCentreAndOldCornerThenDropsTheFrameOnLock() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val mode = mutableStateOf(ThemeMode.LIGHT)
            val locked = mutableStateOf(false)
            lateinit var view: View
            val palettes = mutableListOf<Pair<Int, Int>>()
            val scope = host.get().lifecycleScope
            val clock = BroadcastFrameClock()
            val recomposer = Recomposer(scope.coroutineContext + clock)
            scope.launch(clock) { recomposer.runRecomposeAndApplyChanges() }
            var time = 0L
            fun tick(ms: Long = 64, draw: () -> Unit = {}) {
                repeat((ms / 16).toInt()) {
                    Snapshot.sendApplyNotifications()
                    time += 16_000_000
                    clock.sendFrame(time)
                    advance(16)
                    draw()
                }
            }
            host.get().setContent(recomposer) {
                ReVeneraTheme(themeMode = mode.value, color = ThemeColorKey.PURPLE) {
                    val target = MaterialTheme.colorScheme.surface.toArgb()
                    val motion = MaterialTheme.motionScheme
                    ThemeReveal(locked.value, Modifier.fillMaxSize()) {
                        val shown = MaterialTheme.colorScheme.surface
                        SideEffect { palettes += target to shown.toArgb() }
                        assertSame(motion, MaterialTheme.motionScheme)
                        assertEquals(ReVeneraShapes, MaterialTheme.shapes)
                        assertEquals(ReVeneraTypography, MaterialTheme.typography)
                        view = LocalView.current
                        Box(Modifier.fillMaxSize().graphicsLayer().background(shown))
                    }
                }
            }
            tick()
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            fun sample(): Pair<Int, Int> {
                bitmap.eraseColor(0)
                view.draw(canvas)
                return bitmap.getPixel(view.width / 2, view.height / 2) to bitmap.getPixel(4, 4)
            }
            val day = palettes.last().first
            assertEquals(day to day, sample())
            mode.value = ThemeMode.DARK
            val samples = mutableListOf<Pair<Int, Int>>()
            repeat(8) {
                tick(32)
                samples += sample()
            }
            val night = palettes.last().first
            assertTrue(night != day)
            assertTrue("Palette sequence $palettes", (night to day) in palettes)
            assertTrue("Pixel samples $samples", (night to day) in samples)
            locked.value = true
            tick(32)
            assertEquals(night to night, sample())
            mode.value = ThemeMode.LIGHT
            tick()
            assertEquals(day to day, sample())
            locked.value = false
            tick()
            assertEquals(day to day, sample())
            mode.value = ThemeMode.DARK
            // Robolectric's manual clock does not draw the view. Render each frame so the
            // one-shot recorder receives the same draw pass as it would on a device.
            tick(128) { sample() }
            assertEquals(night to day, sample())
            mode.value = ThemeMode.LIGHT
            tick(128) { sample() }
            assertEquals(day to night, sample())
            host.pause()
            tick(32)
            assertEquals(day to day, sample())
            host.resume()
            tick(480)
            assertEquals(day to day, sample())
        }
    }
}
