@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph

enum class LibraryEntry(internal val title: String, glyph: String) {
    HISTORY("历史", "M3 4v6h6 M3 10a9 9 0 1 1 1 7 M12 7v5l4 3"),
    LOCAL("本地", "M3 6v15h14 M7 3h14v14H7z M12 3v7l2 -2 2 2V3"),
    FOLLOW("追更", "M4 17h16l-2 -4V9a6 6 0 0 0 -12 0v4z M10 20q2 3 4 0 M2 9q0 -4 3 -6 M22 9q0 -4 -3 -6"),
    IMAGES("图收", "M3 4h18v16H3z M3 17l5 -6 4 4 3 -3 6 6 M16 8a1 1 0 1 1 -2 0a1 1 0 1 1 2 0");

    // Parsed once per entry. Scaling and translation are applied to the canvas, never the path.
    internal val icon by lazy { PathParser().parsePathString(glyph).toPath() }

    internal val morph by lazy {
        val shape = when (this) {
            HISTORY -> MaterialShapes.Cookie9Sided
            LOCAL -> MaterialShapes.Square
            FOLLOW -> MaterialShapes.Sunny
            IMAGES -> MaterialShapes.Clover4Leaf
        }
        Morph(shape, MaterialShapes.Circle)
    }
}

/** Counts follow LibraryEntry order. Keep the label and badge inside the same touch target. */
@Composable
fun LibraryStrip(counts: List<Int>, onClick: ((LibraryEntry) -> Unit)?, modifier: Modifier = Modifier) {
    require(counts.size == LibraryEntry.entries.size)
    val minCell = with(LocalDensity.current) { maxOf(74.dp, 14.sp.toDp() * 5) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = when {
            maxWidth >= minCell * 4 -> 4
            maxWidth >= minCell * 2 -> 2
            else -> 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryEntry.entries.chunked(columns).forEach { entries ->
                Row(Modifier.fillMaxWidth()) {
                    entries.forEach { entry ->
                        LibraryButton(entry, counts[entry.ordinal], onClick, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryButton(entry: LibraryEntry, count: Int, onClick: ((LibraryEntry) -> Unit)?, modifier: Modifier) {
    val updated = entry == LibraryEntry.FOLLOW && count > 0
    val colors = MaterialTheme.colorScheme
    val (paper, ink) = with(colors) {
        when (entry) {
            LibraryEntry.HISTORY -> primary to onPrimary
            LibraryEntry.LOCAL -> secondaryContainer to onSecondaryContainer
            LibraryEntry.FOLLOW -> if (updated) tertiary to onTertiary else tertiaryContainer to onTertiaryContainer
            LibraryEntry.IMAGES -> primaryContainer to onPrimaryContainer
        }
    }
    val tilt = when (entry) {
        LibraryEntry.LOCAL -> -6f
        LibraryEntry.IMAGES -> 8f
        else -> 0f
    }
    val haptics = LocalReVeneraHaptics.current
    val press = remember { mutableFloatStateOf(0f) }
    val rippleSource = remember { MutableInteractionSource() }
    val reduce = LocalReduceMotion.current
    Column(
        modifier.semantics { stateDescription = count.toString() }.shortcutPress(press)
            // The whole cell accepts taps. Its indication belongs only to the moving silhouette.
            .clickable(rippleSource, null, enabled = onClick != null, role = Role.Button) { haptics.tap(); onClick?.invoke(entry) },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(74.dp), contentAlignment = Alignment.Center) {
            Canvas(
                Modifier.size(if (updated) 72.dp else 68.dp).drawWithCache {
                    val path = Path()
                    val matrix = Matrix()
                    onDrawWithContent {
                        val t = if (reduce) 0f else press.floatValue.coerceIn(0f, 1f)
                        matrix.reset()
                        matrix.translate(center.x, center.y)
                        matrix.rotateZ(tilt * (1f - t))
                        matrix.scale(size.width, size.height)
                        matrix.translate(-.5f, -.5f)
                        entry.morph.toPath(t, path).transform(matrix)
                        drawPath(path, paper)
                        clipPath(path) { this@onDrawWithContent.drawContent() }
                    }
                }.indication(rippleSource, ripple(color = ink)),
            ) {
                translate(center.x, center.y) {
                    scale(size.width * .46f / 24f, pivot = Offset.Zero) {
                        translate(-12f, -12f) {
                            drawPath(entry.icon, ink, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }
                }
            }
            if (count > 0) {
                Text(
                    "$count", Modifier.align(Alignment.TopEnd).clearAndSetSemantics {}
                        .border(2.dp, colors.surfaceContainerLow, CircleShape)
                        .background(if (updated) colors.tertiary else colors.surfaceContainerHighest, CircleShape)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    color = if (updated) colors.onTertiary else colors.onSurface,
                    style = MaterialTheme.typography.labelMediumEmphasized, maxLines = 1,
                )
            }
        }
        Text(entry.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLargeEmphasized)
    }
}
