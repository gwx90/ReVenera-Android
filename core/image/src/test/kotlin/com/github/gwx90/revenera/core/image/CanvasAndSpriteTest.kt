package com.github.gwx90.revenera.core.image

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import coil3.size.Size
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanvasAndSpriteTest {
    private val bridge = BitmapImageCanvasBridge()
    private val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE, Color.TRANSPARENT, Color.BLACK)

    private fun bitmap() = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888).apply {
        setPixels(colors, 0, 3, 0, 0, 3, 2)
    }

    private fun Bitmap.pixels() = IntArray(width * height).also {
        getPixels(it, 0, width, 0, 0, width, height)
    }

    @Test
    fun rotatesClockwiseAndTransfersOnlyResult() = runBlocking {
        val input = bitmap()
        val result = bridge.withInput(input) { bridge.copyAndRotate90(it) }
        assertEquals(2, result.width)
        assertEquals(3, result.height)
        assertArrayEquals(intArrayOf(Color.WHITE, Color.RED, 0, Color.GREEN, Color.BLACK, Color.BLUE), result.pixels())
        assertArrayEquals(colors, input.pixels())
    }

    @Test
    fun cropPreservesDisplayP3() = runBlocking {
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val input = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888, true, p3)
        val crop = bridge.withInput(input) { bridge.copyRange(it, 1, 0, 2, 2) }
        assertEquals(p3, crop.colorSpace)
    }

    @Test
    fun copiesIndependentRangeAndReplacesEvenTransparentPixels() = runBlocking {
        val input = bitmap()
        val result = bridge.withInput(input) { key ->
            val copy = bridge.copyRange(key, 1, 0, 2, 2)
            try {
                input.eraseColor(Color.RED)
                bridge.fillImageAt(key, 0, 0, copy)
                bridge.fillImageRangeAt(key, 2, 0, copy, 1, 1, 1, 1)
                key
            } finally {
                bridge.release(copy)
            }
        }
        assertSame(input, result)
        assertArrayEquals(intArrayOf(Color.GREEN, Color.BLUE, Color.BLACK, 0, Color.BLACK, Color.RED), result.pixels())
    }

    @Test
    fun decodedInputTradesItsF16ReservationForActualStorage() = runBlocking {
        val input = bitmap()
        val pixels = BitmapImageCanvasBridge.MAX_PIXELS.toInt()
        assertThrows(IllegalArgumentException::class.java) { bridge.DecodeReservation(pixels + 1, 1) }
        bridge.DecodeReservation(pixels, 1).use {
            bridge.DecodeReservation(input.width, input.height).use { ticket ->
                bridge.withInput(input, ticket) { key ->
                    // Only the input's actual 24 bytes should be charged, not the 48-byte estimate.
                    bridge.DecodeReservation(pixels - input.allocationByteCount / 8, 1).use {
                        assertThrows(ImageBudgetExceeded::class.java) { bridge.empty(1, 1) }
                    }
                    key
                }
            }
            bridge.DecodeReservation(pixels, 1).use {
                assertThrows(ImageBudgetExceeded::class.java) { bridge.DecodeReservation(1, 1) }
            }
        }
        assertFalse(input.isRecycled)
    }

    @Test
    fun cancellationDropsTransferredResultAndKeepsInput() = runBlocking {
        val input = bitmap()
        var result = 0L
        launch {
            bridge.withInput(input) { key ->
                result = bridge.copyAndRotate90(key)
                cancel()
                result
            }
        }.join()
        assertEquals(0, bridge.width(result))
        assertArrayEquals(colors, input.pixels())
    }

    @Test
    fun rejectsInvalidBoundsAndDetachesFailedInput() {
        val input = bitmap()
        var handle = 0L
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                bridge.withInput(input) { key ->
                    handle = key
                    bridge.copyRange(key, Int.MAX_VALUE, 0, 1, 1)
                }
            }
        }
        assertFalse(input.isRecycled)
        assertEquals(0, bridge.width(handle))
        assertThrows(IllegalArgumentException::class.java) { bridge.empty(Int.MAX_VALUE, 2) }
        assertThrows(IllegalArgumentException::class.java) { bridge.empty(0, 2) }
        val key = bridge.empty(2, 2)
        try {
            assertThrows(IllegalArgumentException::class.java) { bridge.fillImageAt(key, -1, 0, key) }
            assertThrows(IllegalArgumentException::class.java) {
                bridge.fillImageRangeAt(key, 0, 0, key, 0, 1, 2, 2)
            }
        } finally {
            bridge.release(key)
        }
    }

    @Test
    fun cropsExclusiveEdgesAndPreservesUrlPrefix() = runBlocking {
        val base = "https://example.org/a@2x.png?token=abc"
        val url = "$base@x=1-3&y=0-2"
        val crop = requireNotNull(SpriteCropTransformation.parse(url))
        assertEquals(base, SpriteCropTransformation.strip(url))
        val result = crop.transform(bitmap(), Size.ORIGINAL)
        assertEquals(2, result.width)
        assertEquals(2, result.height)
        assertArrayEquals(intArrayOf(Color.GREEN, Color.BLUE, 0, Color.BLACK), result.pixels())
    }

    @Test
    fun rejectsMalformedAndOutOfBoundsCrops() {
        for (url in listOf("a@x=1-1&y=0-2", "a@x=0-9999999999&y=0-1", "a@x=0-1&y=0-1?x")) {
            assertNull(SpriteCropTransformation.parse(url))
            assertEquals(url, SpriteCropTransformation.strip(url))
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { SpriteCropTransformation(0, 4, 0, 2).transform(bitmap(), Size.ORIGINAL) }
        }
    }
}
