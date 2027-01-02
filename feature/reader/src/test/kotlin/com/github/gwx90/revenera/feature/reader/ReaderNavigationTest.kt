package com.github.gwx90.revenera.feature.reader

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import com.github.gwx90.revenera.core.designsystem.ContinueReadingBook
import com.github.gwx90.revenera.core.designsystem.FloatingNavigation
import com.github.gwx90.revenera.core.designsystem.FlowerSearchTransition
import com.github.gwx90.revenera.core.designsystem.LibraryStrip
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.rememberSharedCoverState
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedContainer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ReaderNavigationTest : ReaderUiFixture() {
    @Test
    fun cachedShortcutPathsSurviveWidthChangesAndRemounts() {
        val width = mutableStateOf(340.dp)
        withUi(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    LibraryStrip(listOf(1, 2, 3, 4), {}, Modifier.width(width.value))
                }
            }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val labels = listOf("历史", "本地", "追更", "图收")
            fun render(widthDp: Int, columns: Int): Bitmap {
                width.value = widthDp.dp
                frame { labels.map { root.control(it)!!.boundsInRoot.left }.distinct().size == columns }
                return Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888).also {
                    (root as View).draw(android.graphics.Canvas(it))
                }
            }
            val first = render(340, 4)
            assertEquals("no panel behind stamps", Color.White.toArgb(), first.getPixel(7, 50))
            assertTrue(root.control("历史")!!.boundsInRoot.height >= 88f)
            render(220, 2)
            render(130, 1)
            assertTrue("Drawing a stamp must not mutate its cached path", first.sameAs(render(340, 4)))
        }
    }

    @Test
    fun predictiveSearchClosesToDockButtonAndCancellationRestoresThePage() {
        val back = mutableStateOf(0f)
        val origin = androidx.compose.ui.geometry.Rect(28f, 44f, 92f, 108f)
        withUi(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    Box(Modifier.offset(128.dp, 44.dp).size(64.dp).background(Color.Black, RoundedCornerShape(22.dp)))
                    FlowerSearchTransition(origin, { back.value }, Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().background(Color.Red))
                    }
                }
            }
        }) { activity, frame, _ ->
            frame { true }
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            fun draw() {
                frame { true }
                view.draw(android.graphics.Canvas(bitmap))
            }
            repeat(60) { frame { true } }
            draw()
            assertEquals(Color.Red.toArgb(), bitmap.getPixel(350, 780))
            back.value = 1f
            draw()
            // Compare the anchor silhouette to the dock's rounded square, excluding the central search icon.
            var mismatched = 0
            for (y in 44 until 108) for (x in 28 until 92) {
                if (x in 47..73 && y in 63..89) continue
                val anchor = bitmap.getPixel(x, y) != Color.White.toArgb()
                val square = bitmap.getPixel(x + 100, y) != Color.White.toArgb()
                if (anchor != square) mismatched++
            }
            assertTrue("square mask differs by $mismatched pixels", mismatched < 64)
            back.value = .75f
            draw()
            assertTrue(bitmap.getPixel(180, 100) != Color.White.toArgb())
            assertEquals(Color.White.toArgb(), bitmap.getPixel(350, 780))
            // At the end of the morph, the diagonal and vertical radii match.
            back.value = .58f
            draw()
            val radius = (76 until bitmap.height).first { bitmap.getPixel(60, it) == Color.White.toArgb() } - 76
            val diagonal = (0 until 300).first { bitmap.getPixel(60 + it, 76 + it) == Color.White.toArgb() }
            assertEquals(radius.toFloat(), diagonal * 1.414214f, 2f)
            back.value = 0f
            draw()
            assertEquals(Color.Red.toArgb(), bitmap.getPixel(350, 780))
        }
    }

    @Test
    fun resumeButtonPointsRightAndTurnsOnceUnlessMotionIsReduced() {
        for (reduce in listOf(false, true)) {
            val palette = lightColorScheme()
            withUi(content = {
                CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides reduce) {
                    MaterialTheme(colorScheme = palette) {
                        ContinueReadingBook("标题", "", null, {}, {}) {}
                    }
                }
            }) { activity, frame, _ ->
                frame { true }
                val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
                val button = root.control("继续阅读")!!.boundsInRoot
                fun render(): Bitmap {
                    val output = Bitmap.createBitmap(360, 200, Bitmap.Config.ARGB_8888)
                    (root as View).draw(android.graphics.Canvas(output))
                    return Bitmap.createBitmap(output, button.left.toInt(), button.top.toInt(),
                        button.width.toInt(), button.height.toInt())
                }
                val initial = render()
                val ink = palette.primary.toArgb()
                val y = initial.height / 6
                val left = (0 until initial.width).first { initial.getPixel(it, y) == ink }
                val right = (0 until initial.width).last { initial.getPixel(it, y) == ink }
                assertTrue("Flat left edge, rounded right edge: $left..$right", left + 2 < initial.width - 1 - right)
                repeat(5) { frame { true } }
                assertEquals(reduce, initial.sameAs(render()))
                repeat(50) { frame { true } }
                val still = render()
                repeat(10) { frame { true } }
                assertTrue(still.sameAs(render()))
            }
        }
    }

    @Test
    fun resumeCardKeepsTheParentGuttersAndInsetsArtworkEvenAbove480dp() {
        var coverLeft = -1f
        withUi(widthPx = 560, content = {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                ContinueReadingBook("续读标题", "进度", null, {}, {}, Modifier.padding(horizontal = 12.dp)) {
                    Box(Modifier.fillMaxSize().onGloballyPositioned { coverLeft = it.localToRoot(Offset.Zero).x })
                }
            }
        }) { activity, frame, _ ->
            frame { coverLeft >= 0 }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            assertEquals(12f, root.control("续读标题")!!.boundsInRoot.left, 0f)
            assertEquals(28f, coverLeft, 0f)
            assertEquals(536f, root.control("继续阅读")!!.boundsInRoot.right, 0f)
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private fun dockShape(tab: String) = when (tab) {
        "首页" -> MaterialShapes.Cookie12Sided
        "收藏" -> MaterialShapes.Square
        "发现" -> MaterialShapes.Sunny
        "分类" -> MaterialShapes.Clover4Leaf
        else -> MaterialShapes.Circle // Extra target in the five-tab width test.
    }

    @Test
    fun dockEndsFollowTheOuterCircleEvenOnNarrowTabs() {
        val names = listOf("首页", "收藏", "发现", "分类", "追更")
        val referenceArcs = mutableMapOf<Pair<Int, Boolean>, List<Int>>()
        for ((width, count) in listOf(320 to 5, 320 to 4, 412 to 4, 360 to 4)) {
            val density = if (count == 5) 2.625f else 2f
            val palette = if (count == 5) darkColorScheme() else lightColorScheme()
            val pixels = (width * density).toInt()
            val tabs = names.take(count)
            val direction = mutableStateOf(LayoutDirection.Ltr)
            withUi(widthPx = pixels, content = {
                CompositionLocalProvider(
                    LocalDensity provides Density(density, 2f),
                    LocalLayoutDirection provides direction.value,
                ) {
                    MaterialTheme(colorScheme = palette) {
                        Box(Modifier.fillMaxSize().background(palette.surfaceContainerLow)) {
                            FloatingNavigation(tabs, tabs[1], {}, { it }, shape = ::dockShape, onSearch = {}) { _, _ -> }
                        }
                    }
                }
            }) { activity, frame, _ ->
                frame { true }
                val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
                for (layout in LayoutDirection.entries) {
                    direction.value = layout
                    frame { (root.control("搜索")!!.boundsInRoot.center.x > pixels / 2) == (layout == LayoutDirection.Ltr) }
                    val cells = tabs.map { root.control(it)!!.boundsInRoot }.sortedBy { it.left }
                    val search = root.control("搜索")!!.boundsInRoot
                    assertEquals(layout == LayoutDirection.Ltr, search.left > cells.last().right)
                    assertTrue("$width $cells $search", (cells + search).all { it.width >= 48 * density && it.height >= 48 * density })
                    val margin = when { count == 5 -> 0; width == 320 -> 4; else -> 12 } * density
                    val pad = with(Density(density)) { 4.dp.roundToPx() }
                    assertEquals(margin, minOf(cells.first().left - pad, search.left), 1f)
                    assertEquals(pixels - margin, maxOf(cells.last().right + pad, search.right), 1f)
                    val expected = when (width) { 320 -> 48; 360 -> 54; else -> 67 }
                    assertEquals(expected * density, cells.first().width, 1f)
                    val bitmap = Bitmap.createBitmap(pixels, 800, Bitmap.Config.ARGB_8888)
                    (root as View).draw(android.graphics.Canvas(bitmap))
                    fun sample(x: Float, y: Float) = bitmap.getPixel(x.toInt(), y.toInt())
                    val y = cells.first().center.y
                    assertEquals(palette.surfaceContainerHigh.toArgb(), sample(cells.first().left - pad / 2f, y))
                    assertEquals(palette.surfaceContainerHigh.toArgb(), sample(cells.first().center.x, y))
                    val selected = root.control(tabs[1])!!.boundsInRoot
                    if (count == 4) {
                        val layouts = mutableListOf<TextLayoutResult>()
                        root.label(tabs[1])!!.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                        assertFalse("$width $layout", layouts.single().hasVisualOverflow)
                    }
                    val half = cells.first().width / 2
                    val iconX = if (layout == LayoutDirection.Ltr) selected.left + half else selected.right - half
                    assertEquals(palette.tertiary.toArgb(), sample(iconX, selected.top + 6 * density))
                    assertEquals(palette.surfaceContainerLow.toArgb(), sample(pixels / 2f, 750f))
                    // Measure the single outer capsule, including its 4dp padding.
                    for (left in listOf(true, false)) {
                        val cell = if (left) cells.first() else cells.last()
                        val radius = cell.height.toInt() / 2 + pad
                        val fill = bitmap.getPixel(cell.center.x.toInt(), cell.center.y.toInt())
                        val arc = List(radius) { y ->
                            (0 until radius).count { x ->
                                val px = if (left) cell.left.toInt() - pad + x else cell.right.toInt() + pad - 1 - x
                                bitmap.getPixel(px, cell.top.toInt() - pad + y) != fill
                            }
                        }
                        val ideal = radius * radius * (1 - Math.PI / 4)
                        assertEquals("$width $layout left=$left", ideal, arc.sum().toDouble(), radius * 1.5)
                        // At equal density the 48dp, 54dp and 67dp ends must match scanline by scanline.
                        val reference = referenceArcs.getOrPut(radius to left) { arc }
                        assertEquals("$width $layout left=$left", reference, arc)
                    }
                }
            }
        }
    }

    @Test
    fun connectedTabsKeepLargeLabelsInReachAndSelectOnlyTheTappedButton() {
        val tabs = listOf("首页", "收藏", "发现", "分类")
        val selected = mutableStateOf(tabs.first())
        val changes = mutableListOf<String>()
        withUi(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                FloatingNavigation(tabs, selected.value, { changes += it; selected.value = it }, { it },
                    shape = ::dockShape, onSearch = { error("Tab selected search") }) { _, _ -> }
            }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            frame { root.control("分类") != null }
            val cells = tabs.map { root.control(it)!!.boundsInRoot }
            assertEquals(16f, cells.first().left, 0f)
            assertEquals(94f, cells.first().width, 0f)
            assertTrue(cells.drop(1).all { it.width == 54f })
            assertTrue(cells.all { it.width >= 48 && it.height >= 48 })
            val search = root.control("搜索")!!.boundsInRoot
            assertTrue(search.left - cells.last().right >= 8 && search.width >= 48)
            assertTrue("selected pill must expand: $cells", cells.first().width > cells[1].width)
            fun assertLabel(selected: String) {
                assertEquals(listOf(selected), tabs.filter { root.label(it) != null })
                val layouts = mutableListOf<TextLayoutResult>()
                root.label(selected)!!.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                assertFalse(selected, layouts.single().hasVisualOverflow)
            }
            assertLabel("首页")
            for (tab in tabs.drop(1)) {
                val target = root.control(tab)!!
                assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke())
                repeat(32) { frame { true } }
                assertTrue(root.control(tab)!!.config[SemanticsProperties.Selected])
                assertTrue(tabs.all { root.control(it)!!.boundsInRoot.width >= 48 })
                assertLabel(tab)
            }
            assertEquals(tabs.drop(1), changes)
        }
    }

    @Test
    fun fiveTabsFitANarrowDockWithSearchAndAccessibleNames() {
        val tabs = listOf("首页", "收藏", "发现", "分类", "追更")
        withUi(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                FloatingNavigation(tabs, tabs.last(), {}, { it }, shape = ::dockShape,
                    modifier = Modifier.width(320.dp), onSearch = {}) { _, _ -> }
            }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val cells = (tabs + "搜索").map { root.control(it)!!.boundsInRoot }
            assertTrue(cells.all { it.width >= 48 && it.height >= 48 && it.right <= 320 })
            assertTrue(cells.dropLast(1).zipWithNext().all { (left, right) -> right.left == left.right })
            assertEquals(12f, cells.last().left - cells[tabs.lastIndex].right, 0f) // Tray padding + gap
            assertEquals(64f, cells.last().width, 0f)
            assertTrue(root.control("追更")!!.config[SemanticsProperties.Selected])
            assertTrue(tabs.none { root.label(it) != null })
        }
    }

    @Test
    fun sharedCoverKeepsItsRoundCornersWhileFlyingInBothDirections() {
        val detail = mutableStateOf(false)
        lateinit var shared: SharedTransitionScope
        withUi(content = {
            SharedTransitionLayout(Modifier.fillMaxSize().background(Color.White)) {
                shared = this
                AnimatedContent(detail.value, Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) { large ->
                    CompositionLocalProvider(
                        LocalDensity provides Density(1f),
                        LocalSharedTransitionScope provides shared,
                        LocalAnimatedVisibilityScope provides this,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            val side = if (large) 164.dp else 80.dp
                            Box(Modifier.size(side)) {
                                Box(Modifier.sharedComicCover("same").fillMaxSize().background(Color.Red))
                            }
                            Box(Modifier.offset(y = 200.dp).sharedContainer("section", RoundedCornerShape(24.dp))
                                .size(side).background(Color.Blue))
                        }
                    }
                }
            }
        }) { activity, frame, _ ->
            frame { true }
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            for (large in listOf(true, false)) {
                detail.value = large
                frame { shared.isTransitionActive }
                repeat(5) {
                    frame { true }
                    view.draw(canvas)
                    assertEquals("cover absent", Color.Red.toArgb(), bitmap.getPixel(32, 32))
                    assertEquals("square corner during flight", Color.White.toArgb(), bitmap.getPixel(1, 1))
                    val container = bitmap.getPixel(32, 232)
                    assertTrue("container absent $container", android.graphics.Color.blue(container) > android.graphics.Color.red(container))
                    assertEquals("container clip", Color.White.toArgb(), bitmap.getPixel(3, 203))
                }
                frame { !shared.isTransitionActive }
            }
        }
    }

    @Test
    fun sharedCoverKeepsAllFourCornersAcrossPortraitAndWideBounds() = checkCoverFlight(displaced = false)

    @Test
    fun favoriteCoverMovesDownAndWidensWithoutASecondOverlayClip() = checkCoverFlight(displaced = true)

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private fun checkCoverFlight(displaced: Boolean) {
        fun origin(portrait: Boolean) = when {
            !displaced -> DpOffset.Zero
            portrait -> DpOffset(16.dp, 168.dp)
            else -> DpOffset(12.dp, 324.dp)
        }
        val detail = mutableStateOf(true)
        val covers = mutableMapOf<Boolean, SharedTransitionScope.SharedContentState>()
        lateinit var shared: SharedTransitionScope
        withUi(content = {
            MaterialExpressiveTheme {
                SharedTransitionLayout(Modifier.fillMaxSize().background(Color.White)) {
                    shared = this
                    AnimatedContent(detail.value, Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) { portrait ->
                        CompositionLocalProvider(
                            LocalDensity provides Density(1f),
                            LocalSharedTransitionScope provides shared,
                            LocalAnimatedVisibilityScope provides this,
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                val bounds = if (portrait) Modifier.size(112.dp, 158.dp) else Modifier.size(336.dp, 210.dp)
                                val position = origin(portrait)
                                Box(Modifier.offset(position.x, position.y).then(bounds)) {
                                    val state = checkNotNull(rememberSharedCoverState("book"))
                                    SideEffect { covers[portrait] = state }
                                    Box(Modifier.sharedComicCover(state).fillMaxSize().background(Color.Red))
                                }
                            }
                        }
                    }
                }
            }
        }) { activity, frame, _ ->
            frame { true }
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            for (portrait in listOf(false, true)) {
                detail.value = portrait
                frame { shared.isTransitionActive }
                var middle = 0
                val startedAt = main.scheduler.currentTime
                frame {
                    view.draw(canvas)
                    val red = Color.Red.toArgb()
                    val top = if (displaced) (0 until view.height).first { bitmap.getPixel(64, it) == red } else 0
                    val bottom = (view.height - 1 downTo 0).first { bitmap.getPixel(64, it) == red }
                    val left = if (displaced) (0 until view.width).first { bitmap.getPixel(it, top + 64) == red } else 0
                    val right = (view.width - 1 downTo 0).first { bitmap.getPixel(it, top + 64) == red }
                    assertEquals(red, bitmap.getPixel(left + 1, top + 64))
                    assertEquals(red, bitmap.getPixel(left + 64, top + 1))
                    val width = right - left + 1
                    if (width in 130..315 && (!displaced || top in 180..312)) {
                        val target = covers.getValue(portrait)
                        assertTrue(target.isMatchFound)
                        assertNull("Redundant overlay clip at ($left,$top), width=$width", target.clipPathInOverlay)
                        middle++
                    }
                    for (x in listOf(left + 2, right - 2)) for (y in listOf(top + 2, bottom - 2)) {
                        assertEquals("portrait=$portrait right=$right bottom=$bottom corner=($x,$y)",
                            Color.White.toArgb(), bitmap.getPixel(x, y))
                    }
                    if (!shared.isTransitionActive) {
                        assertEquals(if (portrait) 112 else 336, width)
                        assertEquals(if (portrait) 158 else 210, bottom - top + 1)
                        assertEquals(origin(portrait), DpOffset(left.dp, top.dp))
                    }
                    !shared.isTransitionActive
                }
                assertTrue("缺少飞行中段帧", middle >= 3)
                val elapsed = main.scheduler.currentTime - startedAt
                assertTrue("224px cover transition took ${elapsed}ms", elapsed < 500)
            }
        }
    }
}
