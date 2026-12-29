package com.github.gwx90.revenera.core.designsystem

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.view.Choreographer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

enum class ReVeneraHapticKind(val priority: Int) {
    TAP(1),
    SELECT(2),
    LONG_PRESS(3),
}

/**
 * Keeps one semantic haptic per interaction frame. More specific feedback
 * replaces a generic event, with long-press always winning.
 */
class HapticCoalescer(
    private val enabled: () -> Boolean = { true },
) {
    private var pending: ReVeneraHapticKind? = null

    @Synchronized
    fun offer(kind: ReVeneraHapticKind): ReVeneraHapticKind? {
        if (!enabled()) {
            pending = null
            return null
        }
        if (kind.priority >= (pending?.priority ?: Int.MIN_VALUE)) pending = kind
        return pending
    }

    @Synchronized
    fun drain(): ReVeneraHapticKind? {
        val result = if (enabled()) pending else null
        pending = null
        return result
    }

    @Synchronized
    fun clear() {
        pending = null
    }
}

interface ReVeneraHaptics {
    fun tap()
    fun select()
    fun longPress()
}

val LocalReVeneraHaptics = staticCompositionLocalOf<ReVeneraHaptics> { NoOpReVeneraHaptics }
val LocalReduceMotion = staticCompositionLocalOf { false }

private object NoOpReVeneraHaptics : ReVeneraHaptics {
    override fun tap() = Unit
    override fun select() = Unit
    override fun longPress() = Unit
}

class AndroidReVeneraHaptics(
    context: Context,
    enabled: () -> Boolean,
) : ReVeneraHaptics {
    private val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    private val frames = Choreographer.getInstance()
    private val touch = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
    private var scheduled = false
    private val coalescer = HapticCoalescer(enabled)
    private val flush = Choreographer.FrameCallback {
        scheduled = false
        coalescer.drain()?.let(::play)
    }

    override fun tap() = queue(ReVeneraHapticKind.TAP)

    override fun select() = queue(ReVeneraHapticKind.SELECT)

    override fun longPress() = queue(ReVeneraHapticKind.LONG_PRESS)

    private fun queue(kind: ReVeneraHapticKind) {
        if (vibrator == null || coalescer.offer(kind) == null || scheduled) return
        scheduled = true
        frames.postFrameCallback(flush)
    }

    private fun play(kind: ReVeneraHapticKind) {
        try {
            val device = vibrator?.takeIf { it.hasVibrator() } ?: return
            val effect = when (kind) {
                ReVeneraHapticKind.TAP -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                ReVeneraHapticKind.SELECT -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                ReVeneraHapticKind.LONG_PRESS -> {
                    val tick = VibrationEffect.Composition.PRIMITIVE_TICK
                    val click = VibrationEffect.Composition.PRIMITIVE_CLICK
                    if (device.areAllPrimitivesSupported(tick, click)) {
                        VibrationEffect.startComposition().addPrimitive(tick).addPrimitive(click, 1f, 90).compose()
                    } else {
                        VibrationEffect.createWaveform(longArrayOf(0, 10, 90, 18), intArrayOf(0, 75, 0, 150), -1)
                    }
                }
            }
            device.vibrate(effect, touch)
        } catch (_: RuntimeException) {
            // A missing or unavailable actuator must never interrupt an action.
        }
    }

    fun close() {
        frames.removeFrameCallback(flush)
        scheduled = false
        coalescer.clear()
    }
}

@Composable
fun rememberSystemReduceMotion(): Boolean {
    val context = LocalContext.current
    var reduceMotion by remember(context) { mutableStateOf(readReduceMotion(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduceMotion = readReduceMotion(context)
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        context.contentResolver.registerContentObserver(uri, false, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return reduceMotion
}

private fun readReduceMotion(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f
}.getOrDefault(false)
