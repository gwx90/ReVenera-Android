package com.github.gwx90.revenera.feature.reader

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.model.ReaderMode
import java.time.Duration
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeSpreadsTest {
    @Test
    fun fullAndRegionDecodersPreserveOpaqueColors() {
        val context = RuntimeEnvironment.getApplication()
        val file = context.cacheDir.resolve("reader-rgb.png")
        // The same opaque green as the offline CBZ probe. RGB_565 turns it into #10AA63.
        file.writeBytes(Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEElEQVR4nGMQWpUGRAwQCgAedgSJ3NthEgAAAABJRU5ErkJggg==",
        ))
        val uri = Uri.fromFile(file)
        PageLease { file.delete() }.use { lease ->
            val bitmap = leasedBitmapDecoder(lease).decode(context, uri)
            val decoder = LeasedRegionDecoder(lease)
            try {
                decoder.init(context, uri)
                val tile = decoder.decodeRegion(Rect(0, 0, 2, 2), 1)
                assertEquals(0xff12aa66.toInt(), bitmap.getPixel(0, 0))
                assertEquals(0xff12aa66.toInt(), tile.getPixel(0, 0))
            } finally {
                decoder.recycle()
            }
        }
    }

    @Test
    fun rtlPairsMeetAtGutterAndJumpByScreenWithoutRetainingOldTiles() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = activity.window.decorView
        val images = (1..6).map { ComicImage("page$it") }
        val bitmaps = images.mapIndexed { index, _ ->
            Bitmap.createBitmap(40 + index * 10, 500, Bitmap.Config.ARGB_8888)
        }
        val pages = ChapterPages(activity.lifecycleScope, images) {
            ReaderImageHandle.DecodedBitmap(bitmaps[images.indexOf(it)])
        }
        val layout = mutableStateOf(SpreadLayout(6, columns = 2, firstSingle = true, rtl = true))
        val shown = mutableListOf<Int>()
        fun list() = root.allViews.filterIsInstance<RecyclerView>().single()
        fun tiles(screen: Int) = list().findViewHolderForAdapterPosition(screen - 1)?.itemView
            ?.allViews?.filterIsInstance<SubsamplingScaleImageView>()?.toList().orEmpty()
        // Decoding runs on IO, independently of Robolectric's virtual main clock.
        fun settle(screen: Int, expected: List<Int>, jumped: Boolean = false) {
            repeat(240) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, 800, 480)
                val views = tiles(screen)
                if (views.map { it.getSWidth() } == expected && views.all { it.width > 0 } &&
                    (!jumped || shown.lastOrNull() == screen)) return
                Thread.yield()
            }
            error("Screen $screen expected $expected, found ${tiles(screen).map { it.getSWidth() }}, callbacks $shown")
        }
        try {
            activity.setContent {
                NativeReaderCanvas(
                    pages, 2, ReaderMode.GALLERY_RIGHT_TO_LEFT, Modifier.fillMaxSize(), layout.value,
                ) { shown += it }
            }
            settle(2, listOf(60, 50))
            val original = list()
            assertEquals(4, original.adapter?.itemCount)
            val pair = tiles(2)
            val left = pair.first().parent as View
            val right = pair.last().parent as View
            assertEquals(left.width, pair.first().right)
            assertEquals(0, pair.last().left)
            assertEquals(left.right, right.left)
            assertTrue(pair.first().width < left.width)

            pages.jumpTo(4)
            settle(4, listOf(90), jumped = true)
            assertEquals(original.width, tiles(4).single().width)
            assertFalse(left.allViews.any { it === pair.first() })
            assertFalse(right.allViews.any { it === pair.last() })

            pages.jumpTo(2)
            settle(2, listOf(60, 50), jumped = true)

            layout.value = SpreadLayout(6, columns = 4)
            settle(2, listOf(80, 90))
            assertEquals(null, original.adapter)
            pages.jumpTo(1)
            settle(1, listOf(40, 50, 60, 70), jumped = true)
            pages.close()
            assertFalse(list().allViews.any { it is SubsamplingScaleImageView })
            assertFalse(bitmaps.any { it.isRecycled })
        } finally {
            pages.close()
            controller.pause().stop().destroy()
        }
    }
}
