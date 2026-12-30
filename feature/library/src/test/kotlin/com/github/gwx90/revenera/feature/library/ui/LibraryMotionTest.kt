package com.github.gwx90.revenera.feature.library.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.gwx90.revenera.core.designsystem.*
import com.github.gwx90.revenera.feature.details.ui.ComicCover
import java.time.Duration
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComicTileHapticsTest.CoverApp::class)
class LibraryMotionTest {
    private val main = shadowOf(Looper.getMainLooper())
    private lateinit var view: View

    private fun frames(count: Int) = repeat(count) {
        Snapshot.sendApplyNotifications()
        main.idleFor(Duration.ofMillis(16))
        (view as RootForTest).measureAndLayoutForTest()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tileOverlayKeepsCornersWhenOpeningAndReturning() {
        ShadowChoreographer.setPaused(true)
        var detail by mutableStateOf(false)
        lateinit var shared: SharedTransitionScope
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                view = LocalView.current
                MaterialTheme(colorScheme = lightColorScheme(surfaceContainerHighest = Color.Red)) {
                    SharedTransitionLayout(Modifier.fillMaxSize().background(Color.White)) {
                        shared = this
                        AnimatedContent(detail, Modifier.fillMaxSize()) { open ->
                            CompositionLocalProvider(
                                LocalDensity provides Density(1f),
                                LocalSharedTransitionScope provides shared,
                                LocalAnimatedVisibilityScope provides this,
                            ) {
                                Box(Modifier.fillMaxSize()) {
                                    if (open) Box(Modifier.sharedComicCover("test").size(166.dp).background(Color.Red))
                                    else ComicTile("", "src", "id", "书名", {}, Modifier.width(100.dp), sharedKey = "test")
                                }
                            }
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(100))
            frames(3)
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(pixels)
            for (open in listOf(true, false)) {
                detail = open
                frames(3)
                repeat(5) {
                    frames(1)
                    assertTrue(shared.isTransitionActive)
                    view.draw(canvas)
                    assertEquals(Color.Red.toArgb(), pixels.getPixel(56, 56))
                    assertEquals(Color.White.toArgb(), pixels.getPixel(1, 1))
                }
                frames(45)
                assertFalse(shared.isTransitionActive)
            }
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test
    @Config(qualifiers = "w360dp-h560dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    fun portraitDetailAndWideTileKeepAllCornersInFlight() {
        ShadowChoreographer.setPaused(true)
        var detail by mutableStateOf(false)
        lateinit var shared: SharedTransitionScope
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                view = LocalView.current
                MaterialExpressiveTheme(
                    motionScheme = MotionScheme.expressive(),
                    colorScheme = lightColorScheme(surfaceContainerHighest = Color.Red),
                ) {
                    SharedTransitionLayout(Modifier.fillMaxSize().background(Color.White)) {
                        shared = this
                        val spring = spatialSpec<IntOffset>()
                        AnimatedContent(detail, Modifier.fillMaxSize(), transitionSpec = {
                            val enter = slideInHorizontally(spring) { if (targetState) it / 4 else -it / 10 }
                            val exit = slideOutHorizontally(spring) { if (targetState) -it / 10 else it / 4 }
                            enter togetherWith exit
                        }) { open ->
                            CompositionLocalProvider(
                                LocalSharedTransitionScope provides shared,
                                LocalAnimatedVisibilityScope provides this,
                            ) {
                                if (open) Box(Modifier.fillMaxSize().padding(start = 16.dp, top = 80.dp)) {
                                    Box(Modifier.size(112.dp, 158.dp)) {
                                        ComicCover("", "src", "id", Modifier.sharedComicCover("wide").fillMaxSize())
                                    }
                                } else LazyVerticalGrid(
                                    columns = GridCells.Fixed(1),
                                    contentPadding = PaddingValues(start = 12.dp, top = 112.dp, end = 12.dp),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    item(key = "wide") {
                                        SwipeRemoval({}, Modifier.animateItem()) {
                                            ComicTile("", "src", "id", "书名", {}, aspectRatio = 1.6f, sharedKey = "wide")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(100))
            frames(3)
            val window = host.get().window
            val pixels = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
            val handler = Handler(Looper.getMainLooper())
            val red = Color.Red.toArgb()

            // Use PixelCopy to check the moving cover's rounded corners in the hardware overlay.
            fun checkCover(frame: Int): Pair<Int, Int> {
                var result = -1
                PixelCopy.request(window, pixels, { result = it }, handler)
                main.idle()
                assertEquals(PixelCopy.SUCCESS, result)

                // Scan through the detail cover's centre, which stays inside both covers throughout.
                val cx = 16 + 112 / 2
                val cy = 80 + 158 / 2
                assertEquals(red, pixels.getPixel(cx, cy))
                val left = (0..cx).first { pixels.getPixel(it, cy) == red }
                val right = (pixels.width - 1 downTo cx).first { pixels.getPixel(it, cy) == red }
                val top = (0..cy).first { pixels.getPixel(cx, it) == red }
                val bottom = (pixels.height - 1 downTo cy).first { pixels.getPixel(cx, it) == red }
                for (y in listOf(top + 1, bottom - 1)) {
                    for (x in listOf(left + 1, right - 1)) {
                        assertNotEquals("detail=$detail frame=$frame square corner at ($x, $y)", red, pixels.getPixel(x, y))
                    }
                }
                return right - left + 1 to bottom - top + 1
            }

            assertEquals(336 to 210, checkCover(0))
            for (open in listOf(true, false)) {
                detail = open
                val middle = mutableSetOf<Int>()
                for (frame in 1..60) {
                    frames(1)
                    val (width, _) = checkCover(frame)
                    if (shared.isTransitionActive && width in 140..308) middle += width
                    if (!shared.isTransitionActive && middle.isNotEmpty()) break
                }
                assertTrue("Missing intermediate frames: $middle", middle.size >= 3)
                assertFalse(shared.isTransitionActive)
                assertEquals(if (open) 112 to 158 else 336 to 210, checkCover(-1))
            }
        }
        main.idleFor(Duration.ofMillis(64))
    }

    private fun sendTouch(start: Long, action: Int, x: Float) {
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, view.height / 2f, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        view.dispatchTouchEvent(event)
        event.recycle()
        frames(1)
    }

    private fun drag(
        fraction: Float,
        end: Int = MotionEvent.ACTION_UP,
        fast: Boolean = false,
        beforeRelease: () -> Unit = {},
    ) {
        val start = SystemClock.uptimeMillis()
        val from = view.width * (if (fraction < 0) 0.9f else 0.1f)
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        val distance = view.width * fraction + if (fraction < 0) -slop else slop
        sendTouch(start, MotionEvent.ACTION_DOWN, from)
        for (step in 1..4) sendTouch(start, MotionEvent.ACTION_MOVE, from + distance * step / 4)
        if (!fast) frames(10)
        beforeRelease()
        sendTouch(start, end, from + distance)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun removalBackgroundOnlyColorsTheExposedRoundedEdge() {
        ShadowChoreographer.setPaused(true)
        var radius by mutableStateOf(12.dp)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                view = LocalView.current
                MaterialTheme(colorScheme = lightColorScheme(errorContainer = Color.Blue, error = Color.Red)) {
                    CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides true) {
                        SwipeRemoval({ fail() }, Modifier.background(Color.White), shape = RoundedCornerShape(radius)) {
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(96))
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(pixels)
            for (r in listOf(12.dp, 20.dp, 24.dp)) {
                radius = r
                frames(3)
                for (fraction in listOf(.3f, -.6f)) {
                    drag(fraction, MotionEvent.ACTION_CANCEL) {
                        view.draw(canvas)
                        val edge = if (fraction > 0) 0 else view.width - 1
                        val inset = if (fraction > 0) 1 else -1
                        assertEquals(Color.White.toArgb(), pixels.getPixel(edge + inset, 1))
                        val expected = if (fraction > 0) Color.Blue else Color.Red
                        assertEquals(expected.toArgb(), pixels.getPixel(edge + inset * r.value.toInt(), 1))
                        assertEquals(Color.White.toArgb(), pixels.getPixel(view.width - 1 - edge, 64))
                    }
                    frames(6)
                }
            }
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test fun slowThresholdFlingCancelAndUndoInBothDirections() {
        ShadowChoreographer.setPaused(true)
        var visible by mutableStateOf(true)
        var rtl by mutableStateOf(false)
        var removed = 0
        lateinit var item: LayoutCoordinates
        fun x() = item.positionInRoot().x
        val controller = RemovalController()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                view = LocalView.current
                val hidden by controller.hidden.collectAsState()
                val holder = rememberSaveableStateHolder()
                CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    if (visible && "row" !in hidden) holder.SaveableStateProvider("row") {
                        SwipeRemoval({
                            assertTrue(controller.stage(setOf("row"), 15_000) { fail() })
                            removed++
                        }, Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxSize().onGloballyPositioned { item = it })
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(96))
            try {
                // Save this keyed row while the pointer is still down beyond halfway.
                drag(.72f) {
                    assertTrue(x() > view.width / 2)
                    visible = false
                    frames(3)
                }
                visible = true
                frames(40)
                assertEquals(0, removed)
                assertEquals(0f, x(), 1f)
                for (direction in listOf(1f, -1f)) {
                    rtl = direction < 0
                    frames(3)
                    val before = removed
                    drag(.39f * direction) { assertEquals(.39f * direction * view.width, x(), 1f) }
                    frames(40)
                    assertEquals(before, removed)
                    assertEquals(0f, x(), 1f)
                    drag(.73f * direction, end = MotionEvent.ACTION_CANCEL)
                    // A tap during the return must not authorize the previous cancelled drag.
                    val tap = SystemClock.uptimeMillis()
                    sendTouch(tap, MotionEvent.ACTION_DOWN, view.width / 2f)
                    sendTouch(tap, MotionEvent.ACTION_UP, view.width / 2f)
                    frames(40)
                    assertEquals("Tap after cancel", before, removed)
                    assertEquals(0f, x(), 1f)
                    for (fast in listOf(false, true)) {
                        val expected = removed + 1
                        val distance = (if (fast) .24f else .41f) * direction
                        drag(distance, fast = fast) {
                            assertEquals(distance * view.width, x(), 1f)
                            assertEquals(expected - 1, removed)
                        }
                        frames(40)
                        assertEquals("rtl=$rtl fling=$fast", expected, removed)
                        controller.undo()
                        frames(40)
                        assertEquals(expected, removed)
                        assertTrue(controller.hidden.value.isEmpty())
                        assertEquals(0f, x(), 1f)
                    }
                }
            } finally {
                if ("row" in controller.hidden.value) controller.undo()
            }
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test fun onlyDirectSingleColumnNeighborsFollowTheFingerAndReleaseOnCancelOrThreshold() {
        ShadowChoreographer.setPaused(true)
        var rtl by mutableStateOf(false)
        var reduced by mutableStateOf(false)
        var columns by mutableStateOf(1)
        var middleEnabled by mutableStateOf(true)
        val positions = mutableMapOf<Int, LayoutCoordinates>()
        val compositions = IntArray(5)
        var neighbors: SwipeNeighborState? = null
        fun x(index: Int) = positions.getValue(index).positionInRoot().x
        fun assertRest() = (0..4).forEach { assertEquals("row $it", 0f, x(it), 1f) }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                view = LocalView.current
                val grid = rememberLazyGridState()
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                    LocalReduceMotion provides reduced,
                    LocalDensity provides Density(1f),
                ) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val rowHeight = maxHeight / 5
                        ProvideSwipeNeighbors(grid) {
                            neighbors = LocalSwipeNeighbors.current
                            LazyVerticalGrid(GridCells.Fixed(columns), state = grid) {
                                items(5, key = { "row$it" }) { index ->
                                    SwipeRemoval(
                                        onRemove = { fail("Cancelled swipe removed row $index") },
                                        modifier = Modifier.height(rowHeight),
                                        enabled = index != 2 || middleEnabled,
                                        itemKey = "row$index",
                                    ) {
                                        SideEffect { compositions[index]++ }
                                        Box(Modifier.fillMaxSize().onGloballyPositioned { positions[index] = it })
                                    }
                                }
                            }
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(96))
            frames(3)
            for (direction in listOf(1f, -1f)) {
                rtl = direction < 0
                frames(3)
                val before = compositions.copyOf()
                drag(.32f * direction, MotionEvent.ACTION_CANCEL) {
                    assertEquals(0f, x(0), 1f)
                    assertEquals(0f, x(4), 1f)
                    assertEquals(view.width * .32f * direction, x(2), 1f)
                    assertTrue(x(1) * direction > 1f && abs(x(1)) <= 18f)
                    assertEquals(x(1), x(3), 1f)
                    assertEquals(before[1], compositions[1])
                    assertEquals(before[3], compositions[3])
                }
                frames(40)
                assertRest()
                drag(.55f * direction, MotionEvent.ACTION_CANCEL) {
                    frames(35)
                    assertTrue(abs(x(2)) >= view.width * .4f)
                    assertEquals(0f, x(1), 1f)
                    assertEquals(0f, x(3), 1f)
                }
                frames(40)
                assertRest()
            }
            rtl = false
            frames(3)
            // Crossing back just under 40% must not immediately reattach the neighbors.
            val down = SystemClock.uptimeMillis()
            val start = view.width * .1f
            val slop = ViewConfiguration.get(view.context).scaledTouchSlop
            fun move(fraction: Float) = sendTouch(down, MotionEvent.ACTION_MOVE, start + slop + view.width * fraction)
            sendTouch(down, MotionEvent.ACTION_DOWN, start)
            move(.22f)
            move(.45f)
            frames(40)
            move(.38f)
            frames(3)
            assertEquals(0f, x(1), 1f)
            move(.32f)
            frames(3)
            assertTrue(x(1) > 1f)
            sendTouch(down, MotionEvent.ACTION_CANCEL, start)
            frames(40)
            assertRest()
            val state = requireNotNull(neighbors)
            state.drag("row1", 1000f)
            frames(2)
            assertEquals(18f, x(0), .1f)
            middleEnabled = false
            frames(3)
            assertEquals("Disposing a non-owner", 18f, x(0), .1f)
            middleEnabled = true
            frames(3)
            state.drag("row2", 70f)
            frames(2)
            assertTrue(x(1) > 0f)
            middleEnabled = false
            frames(3)
            assertRest()
            middleEnabled = true
            reduced = true
            frames(3)
            assertNull(neighbors)
            drag(.31f, MotionEvent.ACTION_CANCEL) {
                assertEquals(0f, x(1), 1f)
                assertEquals(0f, x(3), 1f)
            }
            frames(40)
            assertRest()
            reduced = false
            columns = 2
            frames(5)
            val initial = List(5, ::x)
            requireNotNull(neighbors).drag("row2", 80f)
            frames(3)
            assertEquals(initial, List(5, ::x))
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test fun swipeThresholdCancellationAndReducedMotionKeepOneDecision() {
        ShadowChoreographer.setPaused(true)
        var reduced by mutableStateOf(false)
        var ticks = 0
        var removed = 0
        val feedback = object : ReVeneraHaptics {
            override fun select() { ticks++ }
            override fun tap() = error("Unexpected tap")
            override fun longPress() = error("Unexpected long press")
        }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                view = LocalView.current
                CompositionLocalProvider(LocalReVeneraHaptics provides feedback, LocalReduceMotion provides reduced) {
                    SwipeRemoval({ removed++ }, Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize()) }
                }
            }
            main.idleFor(Duration.ofMillis(96))
            fun swipe(end: Int, vararg moves: Float) {
                val down = SystemClock.uptimeMillis()
                sendTouch(down, MotionEvent.ACTION_DOWN, view.width * .1f)
                moves.forEach { sendTouch(down, MotionEvent.ACTION_MOVE, view.width * it) }
                sendTouch(down, end, view.width * moves.last())
            }
            // Release slowly here. A high-velocity short swipe intentionally dismisses.
            drag(.38f)
            frames(40)
            assertEquals(0, ticks)
            assertEquals(0, removed)
            drag(.7f, MotionEvent.ACTION_CANCEL) { assertEquals(1, ticks) }
            frames(40)
            assertEquals(1, ticks)
            assertEquals(0, removed)
            swipe(MotionEvent.ACTION_UP, .35f, .8f, .3f, .8f)
            assertEquals(2, ticks)
            assertEquals(0, removed)
            frames(40)
            assertEquals(1, removed)
            reduced = true
            frames(3)
            swipe(MotionEvent.ACTION_UP, .35f, .8f)
            frames(3)
            assertEquals(3, ticks)
            assertEquals(2, removed)
            frames(4)
            // Reducing animation must not turn a flick back toward the centre into a delete.
            swipe(MotionEvent.ACTION_UP, .6f, .89f, .77f, .55f)
            frames(40)
            assertEquals(2, removed)
        }
        main.idleFor(Duration.ofMillis(64))
    }
}
