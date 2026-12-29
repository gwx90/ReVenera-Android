package com.github.gwx90.revenera.core.image

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import com.github.gwx90.revenera.core.jsengine.JsImageCanvasBridge
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class ImageBudgetExceeded : IllegalStateException("图片占用的内存已超出限制")

@Singleton
class BitmapImageCanvasBridge @Inject constructor() : JsImageCanvasBridge {
    companion object {
        const val MAX_PIXELS: Long = 16_777_216L
        // Four full ARGB_8888 pages or two RGBA_F16 pages.
        private const val MAX_LIVE_BYTES = 256L * 1024 * 1024
    }

    private val images = mutableMapOf<Long, Bitmap>()
    private val random = SecureRandom()
    private var liveBytes = 0L
    private val replace = Paint(0).apply { blendMode = BlendMode.SRC }

    /** ImageDecoder may choose RGBA_F16 even for an sRGB source. Reserve the worst case. */
    internal inner class DecodeReservation(width: Int, height: Int) : AutoCloseable {
        private var bytes = width.toLong() * height * 8

        init {
            synchronized(this@BitmapImageCanvasBridge) {
                checkSize(width, height, bytes)
                liveBytes += bytes
            }
        }

        override fun close() = synchronized(this@BitmapImageCanvasBridge) {
            liveBytes -= bytes
            bytes = 0L
        }
    }

    /** Input stays caller-owned. QuickJS ImageFrame releases everything except input and result. */
    internal suspend fun withInput(
        input: Bitmap,
        reservation: DecodeReservation? = null,
        run: suspend (Long) -> Long,
    ): Bitmap {
        currentCoroutineContext().ensureActive()
        require(!input.isRecycled && input.isMutable) { "图片已释放或不可修改" }
        val key = synchronized(this) {
            // Replace the estimate with allocationByteCount without letting another decode claim the gap.
            reservation?.close()
            checkSize(input.width, input.height, input.allocationByteCount.toLong())
            register(input)
        }
        try {
            val output = run(key)
            try {
                currentCoroutineContext().ensureActive()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (output != key) release(output)
                throw cancelled
            }
            if (output == key) return input
            return checkNotNull(remove(output))
        } finally {
            remove(key)
        }
    }

    private fun checkSize(width: Int, height: Int, bytes: Long) {
        require(width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS) { "图片尺寸无效或过大" }
        if (images.size >= 1024 || liveBytes + bytes > MAX_LIVE_BYTES) throw ImageBudgetExceeded()
    }

    private fun register(bitmap: Bitmap): Long {
        // Opaque positive handles exactly representable by a JS Number.
        var key: Long
        do {
            key = random.nextLong().ushr(11)
        } while (key == 0L || key in images)
        images[key] = bitmap
        liveBytes += bitmap.allocationByteCount
        return key
    }

    @Synchronized
    private fun remove(key: Long): Bitmap? = images.remove(key)?.also {
        liveBytes -= it.allocationByteCount
    }

    override fun release(key: Long) {
        remove(key)?.recycle()
    }

    @Synchronized
    override fun width(key: Long): Int = images[key]?.width ?: 0

    @Synchronized
    override fun height(key: Long): Int = images[key]?.height ?: 0

    private fun allocate(width: Int, height: Int, source: Bitmap? = null): Bitmap {
        val config = source?.config ?: Bitmap.Config.ARGB_8888
        val bytesPerPixel = if (config == Bitmap.Config.RGBA_F16) 8 else 4
        checkSize(width, height, width.toLong() * height * bytesPerPixel)
        val colorSpace = source?.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
        return createBitmap(width, height, config, true, colorSpace)
    }

    @Synchronized
    override fun empty(width: Int, height: Int): Long = register(allocate(width, height))

    private fun Bitmap.region(x: Int, y: Int, w: Int, h: Int): Rect {
        require(w > 0 && h > 0 && x in 0..(width - w) && y in 0..(height - h)) { "裁剪区域超出图片范围" }
        return Rect(x, y, x + w, y + h)
    }

    private inline fun Bitmap.draw(width: Int, height: Int, block: Canvas.() -> Unit): Long {
        val output = allocate(width, height, this)
        try {
            Canvas(output).block()
            return register(output)
        } catch (failure: Throwable) {
            output.recycle()
            throw failure
        }
    }

    @Synchronized
    override fun copyRange(key: Long, x: Int, y: Int, width: Int, height: Int): Long {
        val source = images.getValue(key)
        val region = source.region(x, y, width, height)
        return source.draw(width, height) {
            drawBitmap(source, region, Rect(0, 0, width, height), replace)
        }
    }

    @Synchronized
    override fun copyAndRotate90(key: Long): Long {
        val source = images.getValue(key)
        return source.draw(source.height, source.width) {
            translate(source.height.toFloat(), 0f)
            rotate(90f)
            drawBitmap(source, null, Rect(0, 0, source.width, source.height), replace)
        }
    }

    @Synchronized
    override fun fillImageAt(target: Long, x: Int, y: Int, source: Long) {
        val bitmap = images.getValue(source)
        fillImageRangeAt(target, x, y, source, 0, 0, bitmap.width, bitmap.height)
    }

    @Synchronized
    override fun fillImageRangeAt(
        target: Long, x: Int, y: Int, source: Long, srcX: Int, srcY: Int, width: Int, height: Int,
    ) {
        val src = images.getValue(source)
        val dst = images.getValue(target)
        val from = src.region(srcX, srcY, width, height)
        val to = dst.region(x, y, width, height)
        Canvas(dst).drawBitmap(src, from, to, replace)
    }
}
