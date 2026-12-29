@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.favorites.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import kotlinx.coroutines.CancellationException

internal val ImageFavoriteItem.positionLabel: String get() = "第 $ep 话 · 第 $page 页"

@Composable
internal fun ImageFavoritePicture(
    item: ImageFavoriteItem, media: ImageFavoriteMedia, modifier: Modifier, full: Boolean = false,
) = key(item) {
    val haptics = LocalReVeneraHaptics.current
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(attempt) {
        model = null
        failed = false
        try {
            model = media.model(item, attempt > 0)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            failed = true
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            failed -> TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); attempt++ }) { Text("重新加载") }
            model == null -> ReVeneraLoadingIndicator(Modifier.size(24.dp))
            else -> AsyncImage(
                model, item.positionLabel, media.loader, Modifier.fillMaxSize(),
                contentScale = if (full) ContentScale.Fit else ContentScale.Crop,
                onError = { if (attempt == 0 && item.imageKey.isNotBlank()) attempt++ else failed = true },
            )
        }
    }
}

@Composable
internal fun ImageFavoriteViewer(
    group: ImageGroup, start: String, media: ImageFavoriteMedia, close: () -> Unit,
    save: (ImageFavoriteItem) -> Unit, read: (ImageFavoriteItem) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val pager = rememberPagerState(group.pages.indexOfFirst { it.key == start }) { group.pages.size }
    val current = group.pages.getOrNull(pager.currentPage) ?: return
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("关闭", color = Color.White) }
                Text("${pager.currentPage + 1} / ${group.pages.size}", color = Color.White, modifier = Modifier.weight(1f))
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); save(current) }) { Text("保存原图", color = Color.White) }
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); read(current) }) { Text("阅读", color = Color.White) }
            }
            HorizontalPager(pager, Modifier.weight(1f), key = { group.pages[it].key }) { index ->
                var scale by remember { mutableFloatStateOf(1f) }
                var offset by remember { mutableStateOf(Offset.Zero) }
                var center by remember { mutableStateOf(Offset.Zero) }
                val transform = rememberTransformableState { centroid, zoom, pan, _ ->
                    val previous = scale
                    scale = (scale * zoom).coerceIn(1f, 10f)
                    val pivot = if (centroid.isSpecified) centroid - center else Offset.Zero
                    val next = (offset - pivot) * (scale / previous) + pivot + pan
                    val bound = center * (scale - 1f)
                    offset = Offset(next.x.coerceIn(-bound.x, bound.x), next.y.coerceIn(-bound.y, bound.y))
                }
                Box(
                    Modifier.fillMaxSize().clipToBounds()
                        .onSizeChanged { center = Offset(it.width / 2f, it.height / 2f) }
                        .transformable(transform, canPan = { scale > 1f })
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                haptics.tap()
                                scale = if (scale > 1f) 1f else 2f
                                offset = Offset.Zero
                            })
                        },
                ) {
                    ImageFavoritePicture(
                        group.pages[index], media,
                        Modifier.fillMaxSize().graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            val dx = size.width * (scale - 1f) / 2f
                            val dy = size.height * (scale - 1f) / 2f
                            translationX = offset.x.coerceIn(-dx, dx)
                            translationY = offset.y.coerceIn(-dy, dy)
                        }, full = true,
                    )
                }
            }
            Text(current.positionLabel,
                Modifier.align(Alignment.CenterHorizontally).padding(12.dp), color = Color.White)
        }
    }
}
