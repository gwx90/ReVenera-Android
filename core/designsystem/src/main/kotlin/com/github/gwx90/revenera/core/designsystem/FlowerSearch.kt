@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.material3.toPath
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.rectangle

private val searchShape by lazy {
    RoundedPolygon.rectangle(width = 1f, height = 1f, rounding = CornerRounding(22f / 64f)).normalized()
}
private val squareToCircle by lazy { Morph(searchShape, MaterialShapes.Circle) }

@Composable
internal fun FlowerSearchButton(onSearch: (Rect) -> Unit) {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val shape = searchShape.toShape()
    val haptics = LocalReVeneraHaptics.current
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(64.dp).onGloballyPositioned { bounds = it.boundsInRoot() }
            .pressFeedback(0.94f).clip(shape)
            .background(scheme.primary)
            .clickable(interactionSource = null, indication = ripple(color = scheme.onPrimary), role = Role.Button) { haptics.tap(); onSearch(bounds) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Search, "搜索", tint = scheme.onPrimary)
    }
}

internal fun searchContentAlpha(progress: Float) = ((progress - 0.42f) / 0.58f).coerceIn(0f, 1f)

/** Full-window destination. The navigation host drives backProgress from 0 to 1 and handles cancellation. */
@Composable
fun FlowerSearchTransition(
    origin: Rect,
    backProgress: () -> Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (LocalReduceMotion.current || origin.isEmpty) {
        Box(modifier) { content() }
        return
    }
    // Returning from a search result uses the host's pop transition, without a second bloom.
    var opened by rememberSaveable(origin) { mutableStateOf(false) }
    val enter = remember(origin) { Animatable(if (opened) 1f else 0f) }
    val bloom = spatialSpec<Float>(MotionPace.SLOW)
    LaunchedEffect(enter) {
        if (!opened) {
            opened = true
            enter.animateTo(1f, bloom)
        }
    }
    fun progress() = enter.value.coerceIn(0f, 1f) * (1f - backProgress().coerceIn(0f, 1f))
    val path = remember { Path() }
    val matrix = remember { Matrix() }
    val icon = rememberVectorPainter(Icons.Filled.Search)
    val scheme = MaterialTheme.colorScheme
    val tint = remember(scheme.onPrimary) { ColorFilter.tint(scheme.onPrimary) }
    Box(modifier.drawWithContent {
        val t = progress()
        if (t >= 1f) {
            drawContent()
            return@drawWithContent
        }
        val morph = (t / 0.42f).coerceAtMost(1f)
        val start = origin.minDimension / 2
        val radius = start + (revealRadius(origin.center, size) - start) * t
        if (morph < 1f) {
            // MaterialShapes are normalized to a unit square. Only transform the mask, not the page.
            matrix.reset()
            matrix.translate(origin.center.x - radius, origin.center.y - radius)
            matrix.scale(2f * radius, 2f * radius)
            squareToCircle.toPath(morph, path).transform(matrix)
        } else {
            path.rewind()
            path.addOval(Rect(origin.center, radius))
        }
        clipPath(path) {
            drawRect(lerp(scheme.primary, scheme.surface, morph))
            if (morph < 1f) with(icon) {
                translate(origin.center.x - intrinsicSize.width / 2, origin.center.y - intrinsicSize.height / 2) {
                    draw(intrinsicSize, alpha = 1f - morph, colorFilter = tint)
                }
            }
            this@drawWithContent.drawContent()
        }
    }) {
        Box(Modifier.graphicsLayer {
            alpha = searchContentAlpha(progress())
            translationY = 8.dp.toPx() * (1f - alpha)
        }) { content() }
    }
}
