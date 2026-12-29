package com.github.gwx90.revenera.push

import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.SurfaceRequest
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.toRect
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.MotionPace
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraRadii
import com.github.gwx90.revenera.core.designsystem.effectsSpec

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun InviteScanScreen(
    surface: SurfaceRequest?,
    permission: Boolean,
    unavailable: Boolean,
    torch: Boolean?,
    onTorch: () -> Unit,
    onRequest: () -> Unit,
    onClose: () -> Unit,
    onFrame: (ScanFrame) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val close = { haptics.tap(); onClose() }
    val loading = permission && !unavailable && surface == null
    val ready = permission && !unavailable && surface != null
    val alpha by animateFloatAsState(if (ready) 1f else 0f, effectsSpec(MotionPace.FAST))
    var bounds by remember { mutableStateOf(IntRect.Zero) }
    val radius = MaterialTheme.shapes.extraLarge.topStart
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (surface != null) CameraXViewfinder(
            surfaceRequest = surface, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
        )
        BoxWithConstraints(Modifier.fillMaxSize().drawBehind {
            if (bounds.isEmpty) return@drawBehind
            val rect = bounds.toRect()
            val corner = CornerRadius(radius.toPx(rect.size, this))
            val shade = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, size))
                addRoundRect(RoundRect(rect, corner))
            }
            drawPath(shade, Color.Black.copy(alpha = .52f))
            drawRoundRect(Color.White, rect.topLeft, rect.size, corner, alpha = alpha, style = Stroke(3.dp.toPx()))
        }.safeDrawingPadding().padding(16.dp)) {
            val wide = maxWidth > maxHeight
            val target: @Composable (Modifier) -> Unit = { modifier ->
                ScanTarget(
                    modifier, loading, torch?.takeIf { permission && !unavailable },
                    onTorch = { haptics.select(); onTorch() },
                ) {
                    bounds = it.bounds
                    onFrame(it)
                }
            }
            val instructions: @Composable (Modifier) -> Unit = { modifier ->
                ScanInstructions(modifier, permission, unavailable, { haptics.tap(); onRequest() }, close)
            }
            if (wide) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    target(Modifier.weight(1f).padding(start = 48.dp))
                    instructions(Modifier.fillMaxWidth(.42f))
                }
            } else {
                val cardHeight = maxHeight * .42f
                Column(Modifier.fillMaxSize()) {
                    target(Modifier.weight(1f).padding(top = 48.dp))
                    instructions(Modifier.heightIn(max = cardHeight))
                }
            }
            FilledTonalIconButton(
                onClick = close, modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes(),
            ) { Icon(Icons.Filled.Close, contentDescription = "关闭扫码") }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScanTarget(
    modifier: Modifier,
    loading: Boolean,
    torch: Boolean?,
    onTorch: () -> Unit,
    onFrame: (ScanFrame) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth * .85f, (maxHeight - 80.dp).coerceAtLeast(0.dp), 340.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(side).onGloballyPositioned {
                onFrame(ScanFrame(it.findRootCoordinates().size, it.boundsInRoot().roundToIntRect()))
            }, contentAlignment = Alignment.Center) {
                if (loading) ReVeneraLoadingIndicator(contained = true)
            }
            // Reserve the same space before the camera reports flash availability.
            Box(Modifier.padding(vertical = 12.dp).size(56.dp)) {
                if (torch != null) FilledTonalIconToggleButton(
                    checked = torch, onCheckedChange = { onTorch() },
                    shapes = IconButtonDefaults.toggleableShapes(),
                    modifier = Modifier.fillMaxSize().semantics { contentDescription = "手电筒" },
                ) { TorchIcon(torch) }
            }
        }
    }
}

@Composable
private fun TorchIcon(on: Boolean) {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(28.dp)) {
        val u = size.width / 24f
        val path = Path().apply {
            moveTo(6 * u, 3 * u)
            lineTo(18 * u, 3 * u)
            lineTo(18 * u, 8 * u)
            lineTo(15 * u, 12 * u)
            lineTo(15 * u, 21 * u)
            lineTo(9 * u, 21 * u)
            lineTo(9 * u, 12 * u)
            lineTo(6 * u, 8 * u)
            close()
            fillType = PathFillType.EvenOdd
            if (on) {
                addRect(Rect(6 * u, 6 * u, 18 * u, 7.5f * u))
                addOval(Rect(10.5f * u, 13 * u, 13.5f * u, 16 * u))
            }
        }
        drawPath(path, tint, style = if (on) Fill else Stroke(1.8f * u))
        if (!on) {
            drawLine(tint, Offset(6 * u, 6.5f * u), Offset(18 * u, 6.5f * u), 1.8f * u)
            drawCircle(tint, 1.5f * u, Offset(12 * u, 14.5f * u))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScanInstructions(
    modifier: Modifier,
    permission: Boolean,
    unavailable: Boolean,
    onRequest: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = RoundedCornerShape(ReVeneraRadii.Card), color = colors.surfaceContainerHigh) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("扫描邀请码", style = MaterialTheme.typography.titleLargeEmphasized)
            Text(
                when {
                    !permission -> "允许使用相机，或返回手动粘贴邀请码"
                    unavailable -> "相机暂不可用，请返回手动粘贴邀请码"
                    else -> "将配对二维码对准取景框"
                },
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (!permission) {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = onRequest) { Text("允许相机") }
                }
                TextButton(shapes = ButtonDefaults.shapes(), onClick = onClose) { Text("返回手动粘贴") }
            }
        }
    }
}
