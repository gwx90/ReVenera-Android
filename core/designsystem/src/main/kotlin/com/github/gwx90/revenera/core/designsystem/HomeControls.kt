package com.github.gwx90.revenera.core.designsystem

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal const val LogoIntervalMillis = 1600L
internal const val LogoTapCount = 8
private val LogoShape = AbsoluteRoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp)

internal fun nextLogoTap(count: Int, elapsedMillis: Long): Int =
    if (elapsedMillis in 0..LogoIntervalMillis && count < LogoTapCount) count + 1 else 1

val LocalHomeLogoBadge: ProvidableCompositionLocal<(@Composable () -> Unit)?> =
    staticCompositionLocalOf { null }

@Composable
fun HomeLogoMark(modifier: Modifier = Modifier, onEasterEggUnlocked: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val logoPresses = remember { MutableInteractionSource() }
    val press = remember { mutableFloatStateOf(0f) }
    val interaction = if (onEasterEggUnlocked == null) Modifier else {
        val haptics = LocalReVeneraHaptics.current
        var count by remember { mutableIntStateOf(0) }
        var last by remember { mutableLongStateOf(0L) }
        LaunchedEffect(last, count) {
            if (count > 0) {
                delay(LogoIntervalMillis + 1)
                count = 0
            }
        }
        Modifier.drawBehind {
            if (count > 0) {
                val pitch = 5.4.dp.toPx()
                repeat(LogoTapCount) { index ->
                    drawRoundRect(
                        if (index < count) colors.primary else colors.outlineVariant,
                        Offset(center.x + (index - 3.5f) * pitch - 2.dp.toPx(), size.height - 3.dp.toPx()),
                        Size(4.dp.toPx(), 3.dp.toPx()), CornerRadius(1.5.dp.toPx()),
                    )
                }
            }
        }.shortcutPress(press).clickable(logoPresses, null, role = Role.Button) {
            val now = SystemClock.uptimeMillis()
            count = nextLogoTap(count, now - last)
            last = now
            if (count == LogoTapCount) {
                count = 0
                haptics.tap()
                onEasterEggUnlocked()
            } else haptics.select()
        }.semantics {
            if (count > 0) stateDescription = "$count / $LogoTapCount"
        }
    }
    Box(
        modifier.size(48.dp).semantics { contentDescription = "ReVenera" }.then(interaction),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().padding(4.dp).graphicsLayer {
                scaleX = 1f - 0.16f * press.floatValue
                scaleY = scaleX
                shape = LogoShape
                clip = true
            }.background(colors.primary).indication(logoPresses, ripple(color = colors.onPrimary)),
            contentAlignment = Alignment.Center,
        ) {
            val badge = LocalHomeLogoBadge.current
            CompositionLocalProvider(LocalContentColor provides colors.onPrimary) {
                if (badge != null) badge() else Text("R", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
fun DayNightMorphIcon(
    dark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFollowSystem: (() -> Unit)? = null,
) {
    val phase = animateFloatAsState(
        if (dark) 1f else 0f, spatialSpec(), label = "DayNight",
    )
    val report = LocalThemeRevealOrigin.current
    val tint = MaterialTheme.colorScheme.primary
    val haptics = LocalReVeneraHaptics.current
    var anchor by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var menu by remember { mutableStateOf(false) }
    val cutout = remember { Path() }
    Box(modifier) {
        Canvas(
            Modifier.size(48.dp).pressFeedback(0.90f).clip(CircleShape)
                .onGloballyPositioned { anchor = it }
                .pointerInput(report) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
                        anchor?.takeIf { it.isAttached }?.let { report(it.localToRoot(up.position)) }
                    }
                }
                .semantics { contentDescription = if (dark) "切换至日间" else "切换至夜间" }
                .combinedClickable(
                    interactionSource = null, indication = ripple(),
                    role = Role.Button,
                    hapticFeedbackEnabled = false,
                    onLongClickLabel = if (onFollowSystem != null) "主题选项" else null,
                    onLongClick = if (onFollowSystem == null) null else {
                        { haptics.longPress(); menu = true }
                    },
                    onClick = { haptics.tap(); onClick() },
                ),
        ) {
            val t = phase.value.coerceIn(0f, 1f)
            val unit = size.minDimension / 48f
            val radius = (6.5f + 4f * t) * unit
            cutout.rewind()
            cutout.addOval(Rect(center + Offset(1f, -1f) * ((18f - 13.5f * t) * unit), radius * 0.91f))
            clipPath(cutout, ClipOp.Difference) { drawCircle(tint, radius) }
            repeat(8) { index ->
                rotate(index * 45f + t * 45f) {
                    drawLine(
                        tint, center - Offset(0f, unit * 10f), center - Offset(0f, unit * (13f - 3f * t)),
                        2f * unit, StrokeCap.Round, alpha = 1f - t,
                    )
                }
            }
            val star = center + Offset(7f, -7f) * unit
            repeat(4) {
                rotate(it * 90f, pivot = star) {
                    drawLine(tint, star, star + Offset(0f, 3f * unit * t), 1.6f * unit, StrokeCap.Round, alpha = t)
                }
            }
        }
        if (onFollowSystem != null) {
            ReVeneraMenu(expanded = menu, onDismissRequest = { menu = false }) {
                ReVeneraMenuAction(text = "跟随系统", onClick = {
                    menu = false
                    haptics.select()
                    onFollowSystem()
                })
            }
        }
    }
}
