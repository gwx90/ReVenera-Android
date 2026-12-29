package com.github.gwx90.revenera.feature.reader

import android.graphics.Bitmap
import android.os.Build
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.model.ReaderMode
import java.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderCanvasTest {
    @After
    fun finishPostedComposeFrames() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    @Test
    @Config(sdk = [33, 34, 35])
    fun switchingCanvasesAndLeavingMidScrollReturnThePreviousVote() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
        val pages = ChapterPages(activity.lifecycleScope, List(3) { ComicImage("page$it") }) {
            ReaderImageHandle.DecodedBitmap(bitmap)
        }
        val canvas = mutableStateOf<ReaderCanvas?>(ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING)
        val state = ScrollableState { it }
        val edges = mutableListOf<Boolean>()
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(activity.lifecycleScope.coroutineContext + clock)
        val runner = activity.lifecycleScope.launch(clock) { recomposer.runRecomposeAndApplyChanges() }
        var time = 0L
        val report: (Boolean) -> Unit = { edges.add(it) }
        lateinit var compose: View
        fun frame() {
            repeat(4) {
                Snapshot.sendApplyNotifications()
                time += 16_000_000
                clock.sendFrame(time)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            }
        }
        try {
            activity.setContent(recomposer) {
                CompositionLocalProvider(LocalReaderScrolling provides report) {
                    compose = LocalView.current
                    when (canvas.value) {
                        ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING ->
                            NativeReaderCanvas(pages, 1, ReaderMode.CONTINUOUS_TOP_TO_BOTTOM, Modifier.fillMaxSize()) {}
                        ReaderCanvas.COMPOSE_TELEPHOTO -> ScrollRate(state)
                        null -> Unit
                    }
                }
            }
            frame()
            val list = activity.window.decorView.allViews.filterIsInstance<RecyclerView>().single()
            val nativeIdle = if (Build.VERSION.SDK_INT >= 35) list.requestedFrameRate else 0f
            val composeIdle = if (Build.VERSION.SDK_INT >= 35) compose.requestedFrameRate else 0f
            list.smoothScrollBy(0, 250, null, 3000)
            assertEquals(listOf(true), edges)
            canvas.value = ReaderCanvas.COMPOSE_TELEPHOTO
            frame()
            assertEquals(null, list.adapter)
            assertEquals(listOf(true, false), edges)
            if (Build.VERSION.SDK_INT >= 35) assertEquals(nativeIdle, list.requestedFrameRate, 0f)
            val moving = activity.lifecycleScope.launch { state.scroll { awaitCancellation() } }
            repeat(3) { frame() }
            assertTrue(state.isScrollInProgress)
            assertEquals(listOf(true, false, true), edges)
            if (Build.VERSION.SDK_INT >= 35) assertEquals(120f, compose.requestedFrameRate, 0f)
            canvas.value = null
            frame()
            moving.cancel()
            frame()
            assertEquals(listOf(true, false, true, false), edges)
            if (Build.VERSION.SDK_INT >= 35) assertEquals(composeIdle, compose.requestedFrameRate, 0f)
        } finally {
            pages.close()
            controller.pause().stop().destroy()
            recomposer.cancel()
            runner.cancel()
        }
    }

    @Test
    fun longStripScrollsWithViewportSizedDecoderAndReleasesOnDetach() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
        val pages = ChapterPages(activity.lifecycleScope, List(3) { ComicImage("page$it") }) {
            ReaderImageHandle.DecodedBitmap(bitmap)
        }
        val root = activity.window.decorView
        val shown = mutableListOf<Int>()
        fun frame() {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            root.measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, 360, 800)
        }
        try {
            activity.setContent {
                NativeReaderCanvas(pages, 1, ReaderMode.CONTINUOUS_TOP_TO_BOTTOM, Modifier.fillMaxSize()) {
                    shown += it
                }
            }
            repeat(3) { frame() }
            val list = root.allViews.filterIsInstance<RecyclerView>().single()
            val row = list.getChildAt(0)
            val tile = row.allViews.filterIsInstance<SubsamplingScaleImageView>().single()
            assertTrue(row.height > list.height)
            assertEquals(list.height, tile.height)
            // Verify the API 35 request, independent of the panel's actual refresh rate.
            val idleRate = list.requestedFrameRate
            list.smoothScrollBy(0, 160)
            assertEquals(RecyclerView.SCROLL_STATE_SETTLING, list.scrollState)
            assertEquals(120f, list.requestedFrameRate, 0f)
            list.stopScroll()
            assertEquals(idleRate, list.requestedFrameRate, 0f)
            list.scrollBy(0, 160)
            assertEquals(160f, tile.translationY)
            list.scrollBy(0, row.height)
            frame()
            assertEquals(2, shown.last())
            assertFalse(row.allViews.any { it === tile })
            assertFalse(bitmap.isRecycled)
            pages.close()
            assertFalse(list.allViews.any { it is SubsamplingScaleImageView })
        } finally {
            pages.close()
            controller.pause().stop().destroy()
        }
        assertFalse(bitmap.isRecycled)
    }
}
