package com.github.gwx90.revenera.feature.reader

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Point
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.recyclerview.widget.RecyclerView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder
import com.github.gwx90.revenera.core.datastore.ReaderConfigResolver
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraFavoriteIcon
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraLikeIcon
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.model.ReaderMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(SkiaImageRegionDecoder::class, isInAndroidSdk = false)
class BlockedRegionInit {
    companion object {
        val entered = CompletableDeferred<File>()
        val finish = CountDownLatch(1)
        val recycledWhilePinned = CompletableDeferred<Boolean>()
    }

    private var pending: File? = null

    @Implementation
    fun init(context: Context, uri: Uri): Point {
        val file = File(checkNotNull(uri.path))
        if (entered.complete(file)) {
            pending = file
            check(finish.await(10, TimeUnit.SECONDS))
        }
        return Point(1, 1)
    }

    @Implementation
    fun recycle() {
        pending?.let { recycledWhilePinned.complete(it.exists()) }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ReaderCanvasInteractionTest : ReaderUiFixture() {
    @Test
    fun readerRequestsWideGamutAndRestoresThePreviousWindowMode() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val reader = ComposeView(activity)
        try {
            activity.window.colorMode = ActivityInfo.COLOR_MODE_HDR
            activity.setContentView(reader)
            reader.setContent { ReaderRoute("reader_test", "id", 1, 1, null, {}, vm) }
            assertEquals(ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT, activity.window.colorMode)
            reader.disposeComposition()
            assertEquals(ActivityInfo.COLOR_MODE_HDR, activity.window.colorMode)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun switchingLiveCanvasesKeepsPageAndTheVolumeListenerFollowsResume() {
        withLiveReader { activity, awaitUi ->
            val root = activity.window.decorView
            assertTrue(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
            assertTrue(volume.dispatch(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN)))
            assertEquals(2, (vm.state.value as ReaderState.Reading).page)
            vm.canvas(ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING)
            awaitUi { root.allViews.any { it is SubsamplingScaleImageView } }
            assertEquals(2, (vm.state.value as ReaderState.Reading).page)
            vm.canvas(ReaderCanvas.COMPOSE_TELEPHOTO)
            awaitUi { root.allViews.none { it is RecyclerView } }
            assertEquals(2, (vm.state.value as ReaderState.Reading).page)
        }
    }

    @Test
    @Config(
        shadows = [BlockedRegionInit::class],
        instrumentedPackages = ["com.davemorrissey.labs.subscaleview.decoder"],
    )
    fun nativeHolderRecycledDuringTilesInitReleasesThePendingDecoder() {
        val request = ComicImage("https://reader.invalid/native-init")
        runBlocking { downloader.load(request).close() }
        val pages = ChapterPages(CoroutineScope(Dispatchers.Main), listOf(request), downloader::load)
        try {
            withUi(content = {
                NativeReaderCanvas(pages, 1, ReaderMode.CONTINUOUS_TOP_TO_BOTTOM, Modifier.fillMaxSize()) {}
            }) { activity, awaitUi, _ ->
                val root = activity.window.decorView
                awaitUi { root.allViews.any { it is SubsamplingScaleImageView } }
                val file = runBlocking { withTimeout(5000) { BlockedRegionInit.entered.await() } }
                val list = root.allViews.filterIsInstance<RecyclerView>().single()
                cache.remove(request.cacheKey)
                list.adapter = null
                assertEquals(0, list.childCount)
                assertTrue(file.exists())
                assertFalse(BlockedRegionInit.recycledWhilePinned.isCompleted)
                BlockedRegionInit.finish.countDown()
                awaitUi { BlockedRegionInit.recycledWhilePinned.isCompleted && !file.exists() }
                assertTrue(BlockedRegionInit.recycledWhilePinned.getCompleted())
            }
        } finally {
            BlockedRegionInit.finish.countDown()
            pages.close()
        }
    }

    @Test
    fun reactionIconsDrawInFlightFramesWithoutRecomposition() {
        val active = mutableStateOf(false)
        withUi(content = {
            ReVeneraFavoriteIcon(active.value)
            ReVeneraLikeIcon(active.value, Modifier.offset(x = 64.dp))
        }) { activity, frame, recomposer ->
            frame { true }
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            fun draw() = Bitmap.createBitmap(120, 48, Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
            active.value = true
            repeat(3) { frame { true } }
            val before = recomposer.changeCount
            val first = draw()
            repeat(6) { frame { true } }
            assertFalse(first.sameAs(draw()))
            assertEquals(before, recomposer.changeCount)
        }
    }

    @Test
    fun zoomPanAndPullMoveTheLayerWithoutRecomposition() {
        val config = ReaderConfigResolver().readerConfig(runBlocking { settings.current() }, "id", "reader_test")
        val motion = ReaderMotion(config.mode)
        lateinit var layer: LayoutCoordinates
        withUi(content = {
            Box(
                Modifier.fillMaxSize().readerGestures(config, false, motion, {}, {}, { _, _ -> }, {})
                    .onGloballyPositioned { layer = it },
            )
            PullIndicator(motion, config.mode)
        }) { _, frame, recomposer ->
            frame { true }
            val before = recomposer.changeCount
            val start = layer.localToRoot(Offset.Zero)
            repeat(8) {
                motion.transform(Size(360f, 800f), Offset(180f, 400f), 1.05f, Offset(1f, 2f))
                frame { true }
            }
            assertTrue(layer.localToRoot(Offset.Zero).x < start.x)
            motion.reset()
            repeat(8) {
                motion.onPostScroll(Offset.Zero, Offset(-8f, -8f), NestedScrollSource.UserInput)
                frame { true }
            }
            assertTrue(motion.pull != 0f)
            assertEquals(start, layer.localToRoot(Offset.Zero))
            assertEquals(before, recomposer.changeCount)
        }
    }

    @Test
    fun rtlSliderAnnouncesStopsAndSeeksOncePerAccessibilityChange() {
        val seeks = mutableListOf<Int>()
        var ticks = 0
        val feedback = object : ReVeneraHaptics {
            override fun tap() = error("Unexpected tap")
            override fun longPress() = error("Unexpected long press")
            override fun select() { ticks++ }
        }
        withUi(content = {
            CompositionLocalProvider(LocalReVeneraHaptics provides feedback) {
                ReaderPageSlider(page = 2, count = 5, rtl = true, seek = { seeks.add(it) })
            }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun slider() = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("阅读页码") == true
            }
            val info = slider().config[SemanticsProperties.ProgressBarRangeInfo]
            assertEquals(1f..5f, info.range)
            assertEquals(3, info.steps)
            assertEquals(2f, info.current, 0f)
            assertTrue(slider().config[SemanticsActions.SetProgress].action!!.invoke(3.8f))
            frame { slider().config[SemanticsProperties.ProgressBarRangeInfo].current == 4f }
            assertFalse(slider().config[SemanticsActions.SetProgress].action!!.invoke(4f))
            assertEquals(listOf(4), seeks)
            assertEquals(1, ticks)
        }
    }

    @Test
    fun rtlSliderMapsTheRightEdgeToPageOneAndCommitsOnlyOnRelease() {
        val seeks = mutableListOf<Int>()
        withUi(content = {
            ReaderPageSlider(page = 3, count = 5, rtl = true, seek = { seeks.add(it) })
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val bounds = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
                SemanticsProperties.ProgressBarRangeInfo in it.config
            }.boundsInRoot
            val bitmap = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
            fun thumbWidth(): Int {
                bitmap.eraseColor(Color.Transparent.toArgb())
                (root as View).draw(android.graphics.Canvas(bitmap))
                // Sample the thumb above the 16 dp track, away from tick marks and the page label.
                return (0 until bounds.right.toInt()).count { x ->
                    bitmap.getPixel(x, bounds.center.y.toInt() - 14) ushr 24 > 128
                }
            }
            val resting = thumbWidth()
            assertTrue("Missing slider thumb", resting > 0)
            // Material extends the semantics bounds beyond both ends of the touchable track.
            val inset = bounds.width * 0.1f
            for ((x, page) in listOf(bounds.right - inset to 1, bounds.left + inset to 5)) {
                val time = SystemClock.uptimeMillis()
                fun touch(action: Int) {
                    val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, bounds.center.y, 0)
                    val handled = (root as View).dispatchTouchEvent(event)
                    event.recycle()
                    assertTrue(handled)
                    frame { true }
                }
                val before = seeks.size
                touch(MotionEvent.ACTION_DOWN)
                repeat(12) { frame { true } }
                val held = thumbWidth()
                assertTrue("Thumb width $resting -> $held", held in 1 until resting)
                assertEquals(before, seeks.size)
                touch(MotionEvent.ACTION_UP)
                frame { seeks.size > before }
                assertEquals(page, seeks.last())
            }
            assertEquals(listOf(1, 5), seeks)
        }
    }

    @Test
    fun singlePageSliderCannotSeekPastTheEnd() {
        withUi(content = {
            ReaderPageSlider(page = 1, count = 1, rtl = false) { error("Single page seek") }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val slider = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
                SemanticsProperties.ProgressBarRangeInfo in it.config
            }.config
            assertTrue(SemanticsProperties.Disabled in slider)
            assertEquals(1f..1f, slider[SemanticsProperties.ProgressBarRangeInfo].range)
            slider.getOrNull(SemanticsActions.SetProgress)?.action?.invoke(2f)
        }
    }
}
