package com.github.gwx90.revenera.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun SourceShortcut(
    names: List<String>,
    updates: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { mutableFloatStateOf(0f) }
    val reduce = LocalReduceMotion.current
    val haptics = LocalReVeneraHaptics.current
    var preview by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.widthIn(max = 264.dp).heightIn(min = 62.dp).clip(CircleShape).background(colors.surfaceContainerHigh)
                .shortcutPress(source).combinedClickable(
                    interactionSource = null, indication = ripple(), role = Role.Button,
                    hapticFeedbackEnabled = false,
                    onLongClickLabel = if (names.isEmpty()) null else "预览漫画源",
                    onLongClick = if (names.isEmpty()) null else { { haptics.longPress(); preview = true } },
                    onClick = { haptics.tap(); onClick() },
                ).padding(end = 16.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Match HomeLogoMark's centered slot, including rounding at fractional densities.
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                BookFan { if (reduce) 0f else source.floatValue }
            }
            Column(
                Modifier.weight(1f, fill = false).padding(start = 8.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("漫画源", Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (names.isNotEmpty()) {
                        Badge(containerColor = colors.tertiary, contentColor = colors.onTertiary) { Text("${names.size}") }
                    }
                }
                Text(
                    when {
                        names.isEmpty() -> "Venera 原创 · 社区"
                        updates > 0 -> "$updates 个更新"
                        else -> names.take(2).joinToString(" · ")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updates > 0) colors.tertiary else colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (names.isNotEmpty()) {
            ReVeneraMenu(expanded = preview, onDismissRequest = { preview = false }) {
                FlowRow(
                    Modifier.widthIn(max = 264.dp).heightIn(max = LocalWindowInfo.current.containerDpSize.height * 0.35f)
                        .verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    Arrangement.spacedBy(5.dp), Arrangement.spacedBy(5.dp),
                ) {
                    names.forEach { name ->
                        Text(name, Modifier.background(colors.tertiaryContainer, CircleShape).padding(10.dp, 5.dp),
                            color = colors.onTertiaryContainer, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BookFan(press: () -> Float) {
    val colors = MaterialTheme.colorScheme
    val bolt = remember {
        Path().apply {
            moveTo(3f, -11f)
            lineTo(-5.6f, 0.2f)
            lineTo(0.4f, 0.2f)
            lineTo(-1f, 7.6f)
            lineTo(8.5f, -4f)
            lineTo(2f, -4f)
            close()
        }
    }
    Canvas(Modifier.size(40.dp)) {
        val t = press().coerceIn(0f, 1f)
        val edge = colors.onTertiary
        // Center the stroked fan as it spreads from [-22.47, 21.89] to [-27.69, 25.37].
        val unit = size.minDimension / 56f
        translate(center.x + (.29f + .87f * t) * unit, center.y + (.21f + 1.44f * t) * unit) {
            scale(unit, pivot = Offset.Zero) {
                fun book(x: Float, y: Float, angle: Float, color: Color) {
                    translate(x, y) {
                        rotate(angle, Offset.Zero) {
                            val top = Offset(-13f, -18f)
                            val cover = Size(26f, 36f)
                            drawRoundRect(color, top, cover, CornerRadius(4f))
                            drawRoundRect(colors.surfaceContainerLow, top, cover, CornerRadius(4f), style = Stroke(1.6f))
                        }
                    }
                }
                book(-4.6f - 3f * t, -1f, -19f - 15f * t, colors.secondaryContainer)
                book(0.5f, -2f - 1.8f * t, -5f - 9f * t, colors.primary)
                translate(5.8f + 1.7f * t, 1.4f - 1.3f * t) {
                    rotate(10f + 9f * t, Offset.Zero) {
                        book(0f, 0f, 0f, colors.tertiary)
                        drawRoundRect(edge, Offset(-10f, 12f), Size(22f, 3.4f), CornerRadius(2f))
                        drawLine(edge.copy(alpha = 0.35f), Offset(-9f, -17f), Offset(-9f, 10f), 1.2f)
                        drawPath(bolt, edge)
                    }
                }
            }
        }
    }
}
