package com.github.gwx90.revenera.core.designsystem

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Material counts the stops between the two endpoints. */
fun steppedSliderState(value: Int, range: IntRange): SliderState {
    require(!range.isEmpty())
    return SliderState(
        value.coerceIn(range).toFloat(),
        steps = (range.last - range.first - 1).coerceAtLeast(0),
        trackRange = range.first.toFloat()..range.last.toFloat(),
    )
}

@Composable
fun ExpressiveSlider(
    state: SliderState,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onValueChangeFinished: (Int) -> Unit = {},
) {
    val interactions = remember { MutableInteractionSource() }
    val haptics = LocalReVeneraHaptics.current
    val active = enabled && state.trackRange.start < state.trackRange.endInclusive
    Slider(
        state = state,
        onValueChange = { state.value = it.roundToInt().toFloat() },
        onValueChangeFinished = {
            if (active) {
                haptics.select()
                onValueChangeFinished(state.value.roundToInt())
            }
        },
        modifier = modifier.semantics { contentDescription = label },
        enabled = active,
        interactionSource = interactions,
        thumb = { SliderDefaults.Thumb(interactionSource = interactions, enabled = active) },
        track = {
            SliderDefaults.Track(
                sliderState = it,
                modifier = Modifier.height(16.dp),
                enabled = active,
                thumbTrackGapSize = 8.dp,
                drawTick = { offset, tickColor ->
                    if (size.width / (state.steps + 1) >= 4.dp.toPx()) drawCircle(tickColor, 1.dp.toPx(), offset)
                },
            )
        },
    )
}
