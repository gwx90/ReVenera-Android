package com.github.gwx90.revenera.feature.home

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.key.Keyer
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.LocalSourceNames
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsRoute
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsViewModel
import com.github.gwx90.revenera.feature.details.ui.ComicImageLoaderEntryPoint
import com.github.gwx90.revenera.feature.home.ui.DailyLabels
import com.github.gwx90.revenera.feature.home.ui.DailySection
import com.github.gwx90.revenera.feature.home.ui.HomeUiState
import dagger.hilt.internal.GeneratedComponent
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

class HomeCoverApp : Application(), GeneratedComponent, ComicImageLoaderEntryPoint {
    val requests = ConcurrentLinkedQueue<String>()
    private val loader by lazy {
        ImageLoader.Builder(this).components {
            add(Keyer<ComicImage> { image, _ ->
                requests.add(image.url)
                image.cacheKey
            })
        }.build()
    }
    override fun imageLoader() = loader
    override fun onTerminate() {
        loader.shutdown()
        super.onTerminate()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = HomeCoverApp::class, qualifiers = "w400dp-h800dp-port")
class DailySectionTest {
    private val a = Comic("1", "甲", "feed", subtitle = "作者", tags = listOf("冒险", "连载"))
    private val b = Comic("1", "乙", "other")
    private val c = Comic("3", "丙", "feed")
    private val state = mutableStateOf(HomeUiState(daily = listOf(a, b, c),
        dailySources = mapOf("feed" to "漫画社", "other" to "画室")))
    private val opened = mutableListOf<Comic>()
    private val settledKeys = mutableListOf<Pair<String, String>>()
    private val feedback = mutableListOf<String>()
    private val haptics = object : ReVeneraHaptics {
        override fun tap() { feedback += "tap" }
        override fun select() { feedback += "select" }
        override fun longPress() { feedback += "long" }
    }
    private var changes = 0
    private var selection: DailySelection? = null
    private lateinit var root: RootForTest

    private fun render(
        reduceMotion: Boolean = false,
        scale: Float = 1f,
        content: @Composable () -> Unit = {
            DailySection(state.value, { changes++ }, { selection = it }, { _, id ->
                settledKeys += id
                state.value = state.value.copy(selectedDailyKey = id)
            }) { book, key ->
                assertEquals(sharedCoverKey("home.daily", book.sourceKey, book.id), key)
                opened += book
            }
        },
        check: () -> Unit,
    ) {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                CompositionLocalProvider(
                    LocalReVeneraHaptics provides haptics,
                    LocalReduceMotion provides reduceMotion,
                    LocalDensity provides Density(LocalDensity.current.density, scale),
                    content = content,
                )
            }
            frames()
            root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            check()
        }
    }

    @After fun finishPostedFrames() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    private fun frames(ms: Long = 64) {
        repeat((ms / 16).toInt()) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (::root.isInitialized) root.measureAndLayoutForTest()
        }
    }

    private fun nodes() = root.semanticsOwner.getAllSemanticsNodes(true)
    private fun named(name: String) = nodes().filter {
        name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }
    private fun button(name: String) = named(name).single { !it.boundsInRoot.isEmpty }
    private fun click(name: String) = assertTrue(name, button(name).config[SemanticsActions.OnClick].action?.invoke() == true)
    private fun hasText(value: String) = nodes().any {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == value }
    }

    private fun assertPage(page: Int, count: Int) {
        val pager = nodes().single { SemanticsProperties.HorizontalScrollAxisRange in it.config }
        assertEquals("第 ${page} 本，共 ${count} 本", pager.config[SemanticsProperties.StateDescription])
        assertFalse(hasText("$page/$count"))
    }

    @Test fun slowDetailsMatchesThePosterBeforeTheSourceRepliesAndKeepsTheCoverNode() {
        val app = ApplicationProvider.getApplicationContext<HomeCoverApp>()
        HomeTestEnvironment(app).use { env ->
            runBlocking {
                env.manager.install("""
                    class Feed extends ComicSource {
                        key = 'feed'; name = 'Feed'; version = '1.0.0';
                        comic = { async loadInfo(id) {
                            await new Promise(resolve => globalThis.release = resolve);
                            return {title:'详情已返回', cover:'updated'};
                        }};
                    }
                """.trimIndent(), "feed.js")
            }
            val vm = ComicDetailsViewModel(env.manager, env.history, env.favorites, env.settings,
                EhTagAssetLoader(app), env.local, dagger.Lazy { error("No save expected") })
            val book = a.copy(cover = "preview")
            val deck = mutableStateOf(state.value.copy(daily = listOf(b, book, c)))
            val target = mutableStateOf("")
            lateinit var shared: SharedTransitionScope
            try {
                render(content = {
                    SharedTransitionLayout {
                        shared = this
                        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                            AnimatedContent(target.value) { key ->
                                CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                                    if (key.isEmpty()) {
                                        DailySection(deck.value, {}, {}, { _, id ->
                                            deck.value = deck.value.copy(selectedDailyKey = id)
                                        }) { _, selected -> target.value = selected }
                                    } else {
                                        ComicDetailsRoute(
                                            book.sourceKey, book.id, {}, { _, _, _ -> }, { _, _, _, _, _ -> },
                                            { _, _, _ -> }, initialTitle = book.title, initialCoverUrl = book.cover,
                                            viewModel = vm, sharedKey = key,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }) {
                    swipe("乙")
                    assertPage(2, 3)
                    app.requests.clear()
                    click("甲")
                    frames(96)
                    assertTrue(vm.state.value.loading)
                    assertTrue("missing shared cover while loading", shared.isTransitionActive)
                    assertTrue("no initial cover request", book.cover in app.requests)
                    val first = nodes().single { SemanticsActions.OnLongClick in it.config }
                    assertTrue(SemanticsProperties.Disabled in first.config)
                    assertFalse(first.boundsInRoot.isEmpty)
                    val deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos()
                    while (vm.state.value.loading && System.nanoTime() < deadline) {
                        runBlocking { env.manager.evaluateDebugJs("if (globalThis.release) globalThis.release(); true") }
                        frames(32)
                    }
                    frames(400)
                    assertTrue(hasText("详情已返回"))
                    assertTrue("no updated cover request", "updated" in app.requests)
                    assertTrue(nodes().any { it.id == first.id && SemanticsProperties.Disabled !in it.config })
                    assertFalse(shared.isTransitionActive)
                    target.value = ""
                    frames(96)
                    assertTrue("missing reverse transition", shared.isTransitionActive)
                    assertPage(2, 3)
                    assertEquals("打开详情", button("甲").config[SemanticsActions.OnClick].label)
                    frames(400)
                    assertFalse(shared.isTransitionActive)
                }
            } finally {
                vm.viewModelScope.cancel()
            }
        }
    }

    // The action is magenta. Neither the neutral surface nor the red artwork is.
    private fun captionStrength(bitmap: Bitmap): Int {
        val card = button("甲").boundsInRoot
        var strength = 0
        for (y in card.top.toInt() until card.bottom.toInt()) {
            for (x in card.left.toInt() + 116 until card.right.toInt()) {
                val pixel = bitmap.getPixel(x, y)
                strength = maxOf(strength, android.graphics.Color.blue(pixel) - android.graphics.Color.green(pixel))
            }
        }
        return strength
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun returningPosterKeepsItsFullCornerRadiusInTheOverlay() {
        val deck = state.value.copy(daily = listOf(a))
        val detail = mutableStateOf(true)
        lateinit var shared: SharedTransitionScope
        render(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MaterialTheme(colorScheme = lightColorScheme(primaryContainer = Color.Red, primary = Color.Magenta)) {
                    SharedTransitionLayout(Modifier.fillMaxSize().background(Color.White)) {
                        shared = this
                        AnimatedContent(detail.value, Modifier.fillMaxSize(),
                            transitionSpec = { EnterTransition.None togetherWith fadeOut() },
                        ) { showingDetail ->
                            CompositionLocalProvider(
                                LocalSharedTransitionScope provides shared,
                                LocalAnimatedVisibilityScope provides this,
                            ) {
                                Box(Modifier.fillMaxSize()) {
                                    if (showingDetail) {
                                        Box(Modifier.align(Alignment.TopCenter).padding(top = 48.dp)
                                            .size(112.dp, 158.dp)
                                            .sharedComicCover(sharedCoverKey("home.daily", a.sourceKey, a.id))
                                            .fillMaxSize().background(Color.Red))
                                    } else DailySection(deck, {}, {}, { _, _ -> }) { _, _ -> }
                                }
                            }
                        }
                    }
                }
            }
        }) {
            val view = root as View
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            fun red(x: Int, y: Int) = bitmap.getPixel(x, y) == Color.Red.toArgb()
            detail.value = false
            frames(16)
            var flyingFrames = 0
            while (shared.isTransitionActive && flyingFrames < 45) {
                view.draw(canvas)
                assertTrue("metadata flashed on return frame $flyingFrames", captionStrength(bitmap) < 20)
                if (flyingFrames in 3..7) {
                    val left = (0 until bitmap.width).first { red(it, 112) }
                    val right = (0 until bitmap.width).last { red(it, 112) }
                    val center = (left + right) / 2
                    val top = (0 until bitmap.height).first { red(center, it) }
                    val bottom = (0 until bitmap.height).last { red(center, it) }
                    // (6, 6) would be filled by the header's 16dp arc, never by the card's 28dp arc.
                    for (x in listOf(left + 6, right - 6)) for (y in listOf(top + 6, bottom - 6)) {
                        assertFalse("lost 28dp arc at $x,$y on frame $flyingFrames", red(x, y))
                    }
                }
                flyingFrames++
                frames(16)
            }
            assertTrue("missing first frame or cover flight", flyingFrames >= 8)
            assertFalse(shared.isTransitionActive)
            val samples = List(30) {
                view.draw(canvas)
                captionStrength(bitmap).also { frames(16) }
            }
            assertTrue("expected gradual caption fade: $samples",
                samples.first() < 20 && samples.last() > 230 && samples.any { it in 30..220 })
            val art = cover()
            assertTrue("shade on cover", red(art.center.x.toInt(), art.bottom.toInt() - 12))

            fun reverseTo(showDetail: Boolean) {
                detail.value = showDetail
                repeat(4) { frame ->
                    frames(16)
                    assertTrue(shared.isTransitionActive)
                    view.draw(canvas)
                    assertTrue("metadata flashed while reversing on frame $frame", captionStrength(bitmap) < 20)
                }
            }
            reverseTo(true)
            reverseTo(false)
            reverseTo(true)
            frames(640)
            assertFalse(shared.isTransitionActive)
            assertTrue(named("甲").isEmpty())
            reverseTo(false)
            frames(800)
            view.draw(canvas)
            assertEquals(samples.last(), captionStrength(bitmap))
            assertFalse(shared.isTransitionActive)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun unrelatedTransitionsAndReducedMotionNeverHideThePosterCaption() {
        val home = mutableStateOf(false)
        val reduce = mutableStateOf(false)
        val deck = state.value.copy(daily = listOf(a))
        lateinit var scope: SharedTransitionScope
        render(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MaterialTheme(colorScheme = lightColorScheme(primaryContainer = Color.Red, primary = Color.Magenta)) {
                    SharedTransitionLayout(Modifier.fillMaxSize().background(Color.White)) {
                        scope = this
                        // A parent fade (even a snap) starts at alpha zero and masks the first frame.
                        AnimatedContent(home.value, transitionSpec = { EnterTransition.None togetherWith fadeOut() }) { atHome ->
                            CompositionLocalProvider(
                                LocalSharedTransitionScope provides scope,
                                LocalAnimatedVisibilityScope provides this,
                            ) {
                                Box(Modifier.fillMaxSize()) {
                                    // Keep the scope active even when the daily cover cannot match.
                                    Box(Modifier.align(Alignment.BottomStart).size(if (atHome) 100.dp else 32.dp)
                                        .sharedComicCover("another").fillMaxSize().background(Color.Blue))
                                    if (atHome) CompositionLocalProvider(LocalReduceMotion provides reduce.value) {
                                        DailySection(deck, {}, {}, { _, _ -> }) { _, _ -> }
                                    } else if (reduce.value) {
                                        Box(Modifier.size(100.dp)
                                            .sharedComicCover(sharedCoverKey("home.daily", a.sourceKey, a.id))
                                            .fillMaxSize().background(Color.Red))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }) {
            val view = root as View
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            for (reduced in listOf(false, true)) {
                reduce.value = reduced
                frames()
                home.value = true
                repeat(5) { frame ->
                    frames(16)
                    assertTrue(scope.isTransitionActive)
                    view.draw(Canvas(pixels))
                    assertTrue("caption missing with reduceMotion=$reduced at frame $frame",
                        captionStrength(pixels) > 230)
                    val art = cover()
                    assertEquals(Color.Red.toArgb(), pixels.getPixel(art.center.x.toInt(), art.bottom.toInt() - 12))
                }
                frames(480)
                home.value = false
                frames(480)
            }
        }
    }

    private fun cover() = root.semanticsOwner.getAllSemanticsNodes(false).single {
        it.config.getOrNull(SemanticsProperties.TestTag) == "daily.cover"
    }.boundsInRoot

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun editorialCardHasASharpPortraitAndNoArrows() = render {
        assertTrue(named("上一张").isEmpty() && named("下一张").isEmpty())
        assertPage(1, 3)
        val item = button("甲").boundsInRoot
        val art = cover()
        assertTrue(item.width > item.height)
        assertEquals(156f, item.height, 1f)
        assertEquals(92f, art.width, 1f)
        assertEquals(.75f, art.width / art.height, .006f)
        assertTrue(art.right < item.center.x)
        assertFalse(root.semanticsOwner.getAllSemanticsNodes(false).any {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == "今日精选" }
        })
        for (label in listOf("查看详情", "甲", "作者  ·  漫画社", "冒险")) {
            val text = root.semanticsOwner.getAllSemanticsNodes(false).single { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
            }
            assertTrue(text.boundsInRoot.left >= art.right && text.boundsInRoot.bottom <= item.bottom)
        }
    }

    @Test fun titleAndControlsShareTheCardAboveThePager() = render {
        val heading = nodes().single {
            it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "每日推荐"
        }
        val card = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == "daily.card" }.boundsInRoot
        val book = button("甲").boundsInRoot
        assertEquals(cover().left + 20f + 8f, heading.boundsInRoot.left, 1f)
        for (control in listOf(heading, button("换一批"), button("筛选"))) {
            val bounds = control.boundsInRoot
            assertTrue(bounds.top >= card.top && bounds.bottom <= book.top)
            assertTrue(bounds.left >= card.left && bounds.right <= card.right)
        }
        assertEquals(book.bottom, card.bottom, 1f)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun emptyLoadingAndLoadedCardsReserveTheSameSpace() = render {
        fun cardHeight() = nodes().single {
            it.config.getOrNull(SemanticsProperties.TestTag) == "daily.card"
        }.size.height
        val height = cardHeight()
        state.value = state.value.copy(daily = emptyList(), dailyLoading = true)
        frames()
        assertEquals(height, cardHeight())
        assertEquals(1, named("正在加载每日推荐").size)
        state.value = state.value.copy(dailyLoading = false)
        frames()
        assertEquals(height, cardHeight())
        assertTrue(hasText("暂无推荐，试试调整筛选条件"))
        assertTrue(SemanticsActions.OnClick in button("换一批").config)
        assertTrue(SemanticsActions.OnClick in button("筛选").config)
    }

    @Test fun filtersKeepMissingSourceUntilExplicitReset() = render {
        val original = DailySelection(sources = listOf("missing"), tags = listOf("travel"))
        state.value = state.value.copy(dailySelection = original, daily = emptyList())
        frames()
        click("筛选")
        frames(192)
        val dialog = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
            .filterIsInstance<RootForTest>().single { it !== root }
        fun option(label: String) = dialog.semanticsOwner.getAllSemanticsNodes(true).single {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
        }
        assertTrue(option("使用全部漫画源").config[SemanticsActions.OnClick].action!!.invoke())
        frames()
        state.value = state.value.copy(dailySources = emptyMap())
        frames()
        assertNull(selection)
        assertTrue(option("应用").config[SemanticsActions.OnClick].action!!.invoke())
        assertEquals(original.copy(sources = emptyList()), selection)
    }

    @Test fun translatedPosterAndFilterKeepTheOriginalTagAndBook() = render(content = {
        CompositionLocalProvider(LocalSourceNames provides mapOf("feed" to "中文源")) {
            DailySection(state.value, {}, { selection = it }, { _, _ -> }) { book, key ->
                assertEquals(sharedCoverKey("home.daily", book.sourceKey, book.id), key)
                opened += book
            }
        }
    }) {
        val raw = "Language:UnknownCase"
        val book = a.copy(tags = listOf(raw))
        state.value = state.value.copy(
            daily = listOf(book), dailyLabels = DailyLabels(emptyList(), "zh-CN"),
            dailySelection = DailySelection(tags = listOf(raw)),
        )
        frames()
        assertEquals("作者  ·  中文源", button("甲").config[SemanticsProperties.StateDescription])
        val translated = "语言:UnknownCase"
        assertTrue(root.semanticsOwner.getAllSemanticsNodes(false).any {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == translated }
        })
        click("甲")
        assertEquals(listOf(book), opened)
        click("筛选")
        frames(192)
        val dialog = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
            .filterIsInstance<RootForTest>().single { it !== root }
        fun option(label: String) = dialog.semanticsOwner.getAllSemanticsNodes(true).single {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
        }
        assertTrue(option("中文源").config[SemanticsActions.OnClick].action!!.invoke())
        frames()
        assertEquals(ToggleableState.On, option(translated).config[SemanticsProperties.ToggleableState])
        assertTrue(option("应用").config[SemanticsActions.OnClick].action!!.invoke())
        assertEquals(listOf("feed"), selection?.sources)
        assertEquals(listOf(raw), selection?.tags)
    }

    @Test fun iconActionsStayAccessibleWhenRefreshingOrDisabled() = render {
        for (name in listOf("换一批", "筛选")) {
            assertFalse("文字按钮 $name", hasText(name))
            assertTrue(SemanticsActions.OnClick in button(name).config)
        }
        click("换一批")
        assertEquals(1, changes)
        state.value = state.value.copy(dailyLoading = true)
        frames(240)
        assertTrue(SemanticsProperties.Disabled in button("换一批").config)
        assertTrue(SemanticsActions.OnClick in button("筛选").config)
        state.value = state.value.copy(dailyLoading = false, daily = emptyList(), dailySelection = DailySelection(false))
        frames()
        assertTrue(named("换一批").isEmpty())
        click("筛选")
        frames(192)
        val dialog = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
            .filterIsInstance<RootForTest>().single { it !== root }
        val options = dialog.semanticsOwner.getAllSemanticsNodes(true)
        val toggle = options.single { SemanticsProperties.ToggleableState in it.config &&
            it.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty() }
        assertTrue(toggle.config[SemanticsActions.OnClick].action!!.invoke())
        frames()
        fun option(label: String) = dialog.semanticsOwner.getAllSemanticsNodes(true).single {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
        }
        val source = option("漫画社")
        assertTrue(source.config[SemanticsActions.OnClick].action!!.invoke())
        frames()
        assertEquals(ToggleableState.On, option("漫画社").config[SemanticsProperties.ToggleableState])
        val input = dialog.semanticsOwner.getAllSemanticsNodes(true).single { SemanticsActions.SetText in it.config }
        assertTrue(input.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("  travel  ")))
        frames()
        assertTrue(option("应用").config[SemanticsActions.OnClick].action!!.invoke())
        assertEquals(listOf("tap", "tap", "select", "select", "tap"), feedback)
        assertEquals(listOf("feed"), selection?.sources)
        assertEquals(listOf("travel"), selection?.tags)
        assertTrue(selection?.enabled == true)
    }

    private fun touch(start: Offset, end: Offset = start, during: () -> Unit = {}) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, point: Offset) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            val handled = (root as View).dispatchTouchEvent(event)
            event.recycle()
            assertTrue("Touch $action at $point", handled)
            frames(16)
        }
        send(MotionEvent.ACTION_DOWN, start)
        if (start != end) {
            send(MotionEvent.ACTION_MOVE, (start + end) / 2f)
            send(MotionEvent.ACTION_MOVE, end)
        }
        during()
        send(MotionEvent.ACTION_UP, end)
    }

    private fun swipe(label: String, forward: Boolean = true, during: () -> Unit = {}) {
        val bounds = button(label).boundsInRoot
        val offset = Offset(bounds.width * if (forward) .34f else -.34f, 0f)
        touch(bounds.center + offset, bounds.center - offset, during)
        frames(640)
    }

    @Test fun dragMovesBothCardsBeforeReleaseAndManualBatchChoosesFirstUnseenBook() = render {
        val main = button("甲").boundsInRoot
        swipe("甲") {
            val old = button("甲").boundsInRoot
            val next = button("乙").boundsInRoot
            assertTrue(old.width < main.width && next.width > 0f)
            assertTrue(old.center.x < main.center.x && next.center.x > main.center.x)
            assertEquals(a.sourceKey to a.id, state.value.selectedDailyKey)
        }
        assertPage(2, 3)
        assertTrue(opened.isEmpty())
        click("换一批")
        val fresh = Comic("4", "丁", "feed")
        state.value = state.value.copy(dailyBatch = 1, daily = listOf(fresh, b), selectedDailyKey = fresh.sourceKey to fresh.id)
        frames()
        assertPage(1, 2)
        touch(button("丁").boundsInRoot.center)
        assertEquals(listOf(fresh), opened)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun largeTypeGrowsWithoutChangingTheCoverOrClippingTheActions() = render(scale = 2f) {
        state.value = state.value.copy(daily = listOf(a) + List(9) { b.copy(id = it.toString()) })
        frames()
        val action = root.semanticsOwner.getAllSemanticsNodes(false).single {
            it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "查看详情"
        }
        assertFalse(action.boundsInRoot.isEmpty)
        assertEquals(action.size.height.toFloat(), action.boundsInRoot.height, 1f)
        assertTrue(action.boundsInRoot.bottom < button("甲").boundsInRoot.bottom)
        assertTrue(button("甲").size.height > 156)
        assertEquals(92f, cover().width, 1f)
        assertTrue(named("上一张").isEmpty() && named("下一张").isEmpty())
        assertPage(1, 10)
        assertTrue(hasText("每日推荐"))
        assertTrue(button("换一批").boundsInRoot.right <= button("筛选").boundsInRoot.left)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun longTitleUsesTwoLinesAndKeepsAnAccessibleFullTitle() = render(scale = 2f) {
        val title = "长篇连载的漫画书名".repeat(6)
        state.value = state.value.copy(daily = listOf(a.copy(title = title)))
        frames()
        val text = root.semanticsOwner.getAllSemanticsNodes(false).single {
            it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == title
        }
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
        assertEquals(2, layouts.single().lineCount)
        assertTrue(layouts.single().isLineEllipsized(1))
        val action = root.semanticsOwner.getAllSemanticsNodes(false).single {
            it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "查看详情"
        }
        assertTrue(text.boundsInRoot.bottom <= action.boundsInRoot.top)
        assertEquals(action.size.height.toFloat(), action.boundsInRoot.height, 1f)
        assertEquals("打开详情", button(title).config[SemanticsActions.OnClick].label)
    }

    @Test fun swipeOpensTheSameBookAndSurvivesReordering() = render {
        assertEquals("作者  ·  漫画社", button("甲").config[SemanticsProperties.StateDescription])
        val full = button("甲").boundsInRoot.width
        swipe("甲")
        assertEquals(b.sourceKey to b.id, state.value.selectedDailyKey)
        assertTrue(opened.isEmpty())
        assertPage(2, 3)
        assertEquals(full, button("乙").boundsInRoot.width, 1f)
        assertEquals("打开详情", button("乙").config[SemanticsActions.OnClick].label)
        state.value = state.value.copy(daily = listOf(c, a, b))
        frames()
        assertPage(3, 3)
        click("乙")
        assertEquals(listOf(b), opened)
        state.value = state.value.copy(daily = listOf(c, a))
        frames()
        assertPage(1, 2)
        click("丙")
        assertEquals(listOf(b, c), opened)
    }

    @Test fun wrapsInBothDirectionsAndRebasesAfterCompleteTurns() = render(reduceMotion = true) {
        swipe("甲", forward = false)
        assertPage(3, 3)
        repeat(23) {
            swipe(listOf("丙", "甲", "乙")[it % 3])
            assertPage(it % 3 + 1, 3)
        }
        click("乙")
        assertEquals(listOf(b), opened)
        assertEquals(List(24) { "select" } + "tap", feedback)
        val expected = listOf(a, c) + List(23) { listOf(a, b, c)[it % 3] }
        assertEquals("report each book once across rebases and clicks",
            expected.map { it.sourceKey to it.id }, settledKeys)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-port")
    fun narrowScreenCentersASingleCardWithoutEnablingSwipes() = render {
        assertTrue(named("上一张").isEmpty() && named("下一张").isEmpty())
        val width = button("甲").boundsInRoot.width
        state.value = state.value.copy(daily = listOf(b))
        frames()
        val single = button("乙").boundsInRoot
        assertEquals((root as View).width / 2f, single.center.x, 1f)
        assertEquals(width, single.width, 1f)
        assertEquals(.75f, cover().width / cover().height, .006f)
        assertTrue(nodes().none { SemanticsActions.ScrollToIndex in it.config })
        click("乙")
        assertEquals(listOf(b), opened)
    }
}
