package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Observe before the scroll container delays press interactions. Click handlers own all actions. */
internal suspend fun PointerInputScope.observePress(update: (Boolean) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        update(true)
        try {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                if (change.id != down.id || !change.pressed || change.isConsumed ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                ) break
            }
        } finally {
            update(false)
        }
    }
}

@Composable
internal fun Modifier.shortcutPress(amount: MutableFloatState): Modifier {
    val spring = spatialSpec<Float>(MotionPace.FAST)
    val reduce = LocalReduceMotion.current
    return pointerInput(amount, reduce, spring) {
        coroutineScope {
            var rebound: Job? = null
            try {
                observePress { pressed ->
                    rebound?.cancel()
                    if (pressed) amount.floatValue = 1f
                    else if (reduce) amount.floatValue = 0f
                    else rebound = launch {
                        animate(1f, 0f, animationSpec = spring) { value, _ -> amount.floatValue = value }
                    }
                }
            } finally {
                amount.floatValue = 0f
            }
        }
    }
}
