package com.github.gwx90.revenera.push

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.TorchState
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import dagger.hilt.android.AndroidEntryPoint
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@AndroidEntryPoint
class InviteScanActivity : ComponentActivity() {
    @Inject lateinit var settings: AppSettingsStore

    internal companion object {
        const val SCANNED = RESULT_FIRST_USER + 1
        const val BACKGROUNDED = RESULT_FIRST_USER + 2
    }

    private var permission by mutableStateOf(false)
    private var unavailable by mutableStateOf(false)
    private var surface by mutableStateOf<SurfaceRequest?>(null)
    private var torch by mutableStateOf<Boolean?>(null)
    private var camera: Camera? = null
    private val request = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permission = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        permission = hasPermission()
        setContent {
            val appearance by settings.appearance.collectAsStateWithLifecycle(initialValue = null)
            ReVeneraTheme(hapticFeedback = appearance?.hapticFeedback == true) {
                val feedback by rememberUpdatedState(LocalReVeneraHaptics.current)
                var frame by remember { mutableStateOf<ScanFrame?>(null) }
                val target = frame
                if (permission && target != null && !target.bounds.isEmpty) {
                    LaunchedEffect(target) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            bindCamera(target) { text -> if (target == frame) complete(text, feedback) }
                        }
                    }
                }
                InviteScanScreen(
                    surface, permission, unavailable, torch,
                    onTorch = { camera?.cameraControl?.enableTorch(torch != true) },
                    onRequest = { request.launch(Manifest.permission.CAMERA) },
                    onClose = ::finish,
                    onFrame = { frame = it },
                )
            }
        }
        if (!permission && savedInstanceState == null) request.launch(Manifest.permission.CAMERA)
    }

    private fun hasPermission() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        permission = hasPermission()
    }

    override fun onStop() {
        // A trip to the background ends the exemption. Rotation and normal returns do not.
        if (!isFinishing && !isChangingConfigurations) {
            setResult(BACKGROUNDED)
            finish()
        }
        super.onStop()
    }

    private suspend fun CoroutineScope.bindCamera(target: ScanFrame, onRead: (String) -> Unit) {
        unavailable = false
        try {
            val provider = ProcessCameraProvider.awaitInstance(this@InviteScanActivity)
            val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                CameraSelector.DEFAULT_BACK_CAMERA
            } else CameraSelector.DEFAULT_FRONT_CAMERA
            val rotation = display.rotation
            val preview = Preview.Builder().setTargetRotation(rotation).build()
            val analysis = ImageAnalysis.Builder().setTargetRotation(rotation)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            val worker = Executors.newSingleThreadExecutor()
            try {
                preview.setSurfaceProvider { request ->
                    if (isActive) surface = request else request.willNotProvideSurface()
                }
                val mirrored = selector == CameraSelector.DEFAULT_FRONT_CAMERA
                val decoder = InviteDecoder()
                analysis.setAnalyzer(worker) { frame ->
                    val text = frame.use {
                        val degrees = it.imageInfo.rotationDegrees
                        val crop = target.mapTo(it.cropRect, degrees, mirrored) ?: return@use null
                        val y = it.planes[0]
                        decoder.decode(y.buffer, y.rowStride, y.pixelStride, crop, degrees)
                    }
                    // This child runs on Main and is cancelled with this exact foreground session.
                    if (text != null) launch { if (surface != null && !unavailable) onRead(text) }
                }
                val size = target.viewport
                val viewport = ViewPort.Builder(Rational(size.width, size.height), rotation)
                    .setScaleType(ViewPort.FILL_CENTER).build()
                val group = UseCaseGroup.Builder().setViewPort(viewport)
                    .addUseCase(preview).addUseCase(analysis).build()
                val bound = provider.bindToLifecycle(this@InviteScanActivity, selector, group)
                camera = bound
                val info = bound.cameraInfo
                if (info.hasFlashUnit()) info.torchState.observe(this@InviteScanActivity) { torch = it == TorchState.ON }
                info.cameraState.observe(this@InviteScanActivity) { unavailable = it.error != null }
                awaitCancellation()
            } finally {
                camera?.cameraInfo?.torchState?.removeObservers(this@InviteScanActivity)
                camera?.cameraInfo?.cameraState?.removeObservers(this@InviteScanActivity)
                camera = null
                torch = null
                surface = null
                analysis.clearAnalyzer()
                provider.unbind(preview, analysis)
                worker.shutdown()
            }
        } catch (_: Exception) {
            ensureActive()
            unavailable = true
        }
    }

    internal fun complete(text: String, feedback: ReVeneraHaptics) {
        if (isFinishing || lifecycle.currentState != Lifecycle.State.RESUMED) return
        feedback.select()
        setResult(SCANNED, Intent().putExtra(Intent.EXTRA_TEXT, text))
        finish()
    }
}

/** Preview and analysis share the same sensor crop. Undo preview mirroring, then inverse-rotate the bounds. */
internal data class ScanFrame(val viewport: IntSize, val bounds: IntRect) {
    fun mapTo(crop: Rect, rotation: Int, mirrored: Boolean): Rect? {
        if (bounds.isEmpty || viewport.width <= 0 || viewport.height <= 0 || crop.isEmpty) return null
        val w = crop.width()
        val h = crop.height()
        val sideways = rotation == 90 || rotation == 270
        val width = if (sideways) h else w
        val height = if (sideways) w else h
        val scale = maxOf(viewport.width.toFloat() / width, viewport.height.toFloat() / height)
        fun x(px: Int) = ((px - viewport.width / 2f) / scale + width / 2f).roundToInt()
        fun y(px: Int) = ((px - viewport.height / 2f) / scale + height / 2f).roundToInt()
        val left = if (mirrored) width - x(bounds.right) else x(bounds.left)
        val right = if (mirrored) width - x(bounds.left) else x(bounds.right)
        val top = y(bounds.top)
        val bottom = y(bounds.bottom)
        val result = when (rotation) {
            0 -> Rect(left, top, right, bottom)
            90 -> Rect(top, h - right, bottom, h - left)
            180 -> Rect(w - right, h - bottom, w - left, h - top)
            270 -> Rect(w - bottom, left, w - top, right)
            else -> return null
        }
        result.offset(crop.left, crop.top)
        return result.takeIf { it.intersect(crop) }
    }
}

/** One instance per serial analyzer. Reuse the packed Y plane without copying chroma or retaining frames. */
internal class InviteDecoder {
    private val reader = QRCodeReader()
    private var pixels = ByteArray(0)

    fun decode(y: ByteBuffer, rowStride: Int, pixelStride: Int, crop: Rect, rotation: Int): String? {
        val w = crop.width()
        val h = crop.height()
        if (pixels.size != w * h) pixels = ByteArray(w * h)
        val width = if (rotation == 90 || rotation == 270) h else w
        val step = when (rotation) {
            90 -> h
            180 -> -1
            270 -> -h
            else -> 1
        }
        val start = y.position() + crop.top * rowStride + crop.left * pixelStride
        for (row in 0 until h) {
            var src = start + row * rowStride
            var dst = when (rotation) {
                90 -> h - 1 - row
                180 -> (h - row) * w - 1
                270 -> (w - 1) * h + row
                else -> row * w
            }
            repeat(w) {
                pixels[dst] = y.get(src)
                src += pixelStride
                dst += step
            }
        }
        val height = if (width == w) h else w
        val plane = PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false)
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(plane))).text.takeIf(InviteScanner::fits)
        } catch (_: ReaderException) {
            null
        }
    }
}
