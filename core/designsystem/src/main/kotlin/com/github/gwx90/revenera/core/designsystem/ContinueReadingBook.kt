@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

class RecentReadingBook(
    val title: String,
    val position: String,
    val onOpen: () -> Unit,
    val cover: @Composable () -> Unit,
)

/** Supply only the cover artwork. The book opens details and the separate play button resumes. */
@Composable
fun ContinueReadingBook(
    title: String,
    position: String,
    progress: Float?,
    onOpen: () -> Unit,
    onResume: (() -> Unit)?,
    modifier: Modifier = Modifier,
    recent: List<RecentReadingBook> = emptyList(),
    openLabel: String? = "打开详情",
    cover: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalReVeneraHaptics.current
    val height = LocalWindowInfo.current.containerDpSize.height
    val width = when {
        height < 480.dp -> 40.dp
        height < 540.dp -> 52.dp
        else -> 64.dp
    }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1 else -1
    val book = remember { mutableFloatStateOf(0f) }
    val reduce = LocalReduceMotion.current
    val shape = RoundedCornerShape(ReVeneraRadii.DetailedComicCover)
    val segment = Modifier.clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerHigh)
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth().then(segment).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).shortcutPress(book).clickable(null, ripple(), enabled = openLabel != null,
                    role = Role.Button, onClickLabel = openLabel) {
                    haptics.tap()
                    onOpen()
                }.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(Modifier.size(width, width * 1.375f).clearAndSetSemantics {}) {
                    for (i in 2 downTo 1) {
                        Box(Modifier.matchParentSize().graphicsLayer {
                            val spread = direction * i * (if (reduce) 1f else 1f - book.floatValue)
                            translationX = 3.dp.toPx() * spread
                            rotationZ = 3.72f * spread
                        }.background(if (i == 2) colors.primaryContainer else colors.primary, shape))
                    }
                    Box(Modifier.fillMaxSize().clip(shape), propagateMinConstraints = true) { cover() }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = if (width < 64.dp) 1 else 2, overflow = TextOverflow.Ellipsis)
                    if (position.isNotEmpty()) {
                        Text(position, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (progress != null && progress.isFinite()) {
                        ReVeneraWavyProgressIndicator(progress, Modifier.fillMaxWidth())
                    }
                }
            }
            if (onResume != null) ResumeButton(Modifier.size(if (width < 52.dp) 48.dp else 56.dp)) { haptics.tap(); onResume() }
        }
        if (recent.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                recent.take(2).forEach { item ->
                    Row(
                        Modifier.weight(1f).fillMaxHeight().then(segment)
                            .clickable(null, ripple(), enabled = openLabel != null, role = Role.Button, onClickLabel = openLabel) {
                                haptics.tap()
                                item.onOpen()
                            }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.size(40.dp, 55.dp).clip(shape).clearAndSetSemantics {}, propagateMinConstraints = true) {
                            item.cover()
                        }
                        Column {
                            Text(item.title, style = MaterialTheme.typography.labelMediumEmphasized,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (item.position.isNotEmpty()) {
                                Text(item.position, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResumeButton(modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val press = remember { mutableFloatStateOf(0f) }
    val turn = remember { Animatable(0f) }
    val spring = spatialSpec<Float>(MotionPace.SLOW)
    val reduce = LocalReduceMotion.current
    LaunchedEffect(reduce) { if (!reduce) turn.animateTo(1f, spring) }
    val page = remember { Path() }
    val book = remember {
        Path().apply {
            moveTo(12f, 6f)
            quadraticTo(8f, 3f, 2f, 4f)
            lineTo(2f, 18f)
            quadraticTo(8f, 17f, 12f, 20f)
            quadraticTo(16f, 17f, 22f, 18f)
            lineTo(22f, 4f)
            quadraticTo(16f, 3f, 12f, 6f)
            close()
            lineTo(12f, 20f)
        }
    }
    Box(
        modifier.graphicsLayer { rotationZ = 90f }.clip(MaterialShapes.Arch.toShape())
            .background(colors.primary).semantics { contentDescription = "继续阅读" }
            .shortcutPress(press).clickable(null, ripple(color = colors.onPrimary), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(28.dp)) {
            // Undo the arch rotation for the glyph. Only drawing observes the animation.
            val fraction = if (reduce) 1f else (turn.value - .5f * press.floatValue).coerceIn(0f, 1f)
            val x = 22f - 20f * fraction
            val lift = 4f * fraction * (1f - fraction)
            page.rewind()
            page.moveTo(12f, 6f)
            page.quadraticTo(12f, 5f - 4f * lift, x, 4f - 3f * lift)
            page.lineTo(x, 18f - 3f * lift)
            page.quadraticTo(12f, 19f - 4f * lift, 12f, 20f)
            page.close()
            rotate(-90f) {
                scale(size.width / 24f, pivot = Offset.Zero) {
                    drawPath(book, colors.onPrimary, style = Stroke(1.6f, join = StrokeJoin.Round))
                    drawPath(page, colors.onPrimary)
                }
            }
        }
    }
}
