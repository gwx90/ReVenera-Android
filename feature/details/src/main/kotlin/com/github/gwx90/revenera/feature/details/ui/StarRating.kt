@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.details.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import kotlin.math.roundToInt

/** Display stars in the header and editor using the same fractional fill. */
@Composable
internal fun StarRow(stars: Double, modifier: Modifier = Modifier, large: Boolean = false) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { index ->
            val fill = (stars - index).toFloat().coerceIn(0f, 1f)
            Box(if (large) Modifier.weight(1f) else Modifier, contentAlignment = Alignment.Center) {
                val size = Modifier.size(if (large) 36.dp else 20.dp)
                Icon(Icons.Filled.Star, null, size, tint = MaterialTheme.colorScheme.outlineVariant)
                Icon(
                    Icons.Filled.Star, null,
                    size.drawWithContent {
                        val start = if (layoutDirection == LayoutDirection.Rtl) 1f - fill else 0f
                        clipRect(left = start * this.size.width, right = (start + fill) * this.size.width) {
                            this@drawWithContent.drawContent()
                        }
                    },
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
internal fun RatingDialog(stars: Double, dismiss: () -> Unit, submit: (Int) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var rating by rememberSaveable { mutableIntStateOf((stars * 2).roundToInt().coerceIn(0, 10)) }
    fun choose(value: Int): Boolean {
        val next = value.coerceIn(1, 10)
        if (next == rating) return false
        rating = next
        haptics.select()
        return true
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("评分") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                StarRow(
                    stars = rating / 2.0,
                    large = true,
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                        .semantics {
                            contentDescription = "选择星级"
                            progressBarRangeInfo = ProgressBarRangeInfo(rating / 2f, 0f..5f, steps = 9)
                            setProgress { choose((it * 2).roundToInt()) }
                        }
                        .focusable()
                        .pointerInput(haptics, rtl) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                var change = down
                                while (change.pressed && !change.isConsumed) {
                                    val fraction = change.position.x / size.width
                                    val progress = if (rtl) 1f - fraction else fraction
                                    choose((progress * 10).toInt() + 1)
                                    change.consume()
                                    change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                }
                            }
                        },
                )
                Text(if (rating == 0) "请选择星级" else "${rating / 2.0} 星", style = MaterialTheme.typography.titleMediumEmphasized)
            }
        },
        confirmButton = {
            Button(shapes = ButtonDefaults.shapes(), enabled = rating > 0, onClick = {
                haptics.tap()
                submit(rating)
            }) { Text("提交") }
        },
        dismissButton = {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); dismiss() }) { Text("取消") }
        },
    )
}
