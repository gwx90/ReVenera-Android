package com.github.gwx90.revenera.feature.details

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
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.feature.details.data.OptionGroup
import com.github.gwx90.revenera.feature.details.ui.ActionBar
import com.github.gwx90.revenera.feature.details.ui.ComicCard
import com.github.gwx90.revenera.feature.details.ui.ComicCardGrid
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsRoute
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsUiState
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsViewModel
import com.github.gwx90.revenera.feature.details.ui.ComicImageLoaderEntryPoint
import com.github.gwx90.revenera.feature.details.ui.ComicOptionChips
import com.github.gwx90.revenera.feature.details.ui.RatingDialog
import com.github.gwx90.revenera.feature.details.ui.comicGridColumns
import dagger.hilt.internal.GeneratedComponent
import java.time.Duration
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DetailsActionsTest {
    @After fun drainWindowCallbacks() {
        frames(4)
    }

    private fun frames(count: Int = 6) {
        repeat(count) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
    }

    private fun button(label: String) = WindowInspector.getGlobalWindowViews().asSequence()
        .flatMap { it.allViews }.filterIsInstance<RootForTest>()
        .flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }.single { node ->
            val config = node.config
            label in config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
        }

    private fun click(label: String) {
        val action = button(label).config
        assertFalse(action.getOrNull(SemanticsProperties.Selected) == true)
        assertTrue(action[SemanticsActions.OnClick].action!!.invoke())
        frames(24)
    }

    @Test fun highlightedDropdownIsAnActionAndItsMenuOwnsSelection() {
        ShadowChoreographer.setPaused(true)
        val group = OptionGroup("Order", linkedMapOf("new" to "New", "hot" to "Hot"))
        val choices = mutableListOf<Pair<Int, String>>()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                ComicOptionChips(listOf(group), listOf("new"), { i, value -> choices += i to value }, true) {
                    mapOf("Order" to "排序", "New" to "最新", "Hot" to "热门").getValue(it)
                }
            }
            frames()
            assertFalse(SemanticsProperties.Selected in button("最新").config)
            click("最新")
            click("热门")
            assertEquals(listOf(0 to "hot"), choices)
        }
    }

    private class Feedback : ReVeneraHaptics {
        val events = mutableListOf<String>()
        override fun tap() { events += "tap" }
        override fun select() { events += "select" }
        override fun longPress() { events += "long" }
    }

    @Test
    @Config(qualifiers = "w400dp-h1000dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun actionIconsBurstOnUserChangesOnly() {
        ShadowChoreographer.setPaused(true)
        val book = ComicDetails("1", "demo", "Test", "")
        val state = mutableStateOf(ComicDetailsUiState(details = book, likeEnabled = true))
        val reduce = mutableStateOf(false)
        val saved = setOf("常用")
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                CompositionLocalProvider(LocalReduceMotion provides reduce.value) {
                    ActionBar(state.value, {}, {}, false, {}, {}, {}, {}, {})
                }
            }
            frames(8)
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun toggle(label: String) = root.semanticsOwner.getAllSemanticsNodes(true).single {
                label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            // Sample the area outside each 24dp vector, inside its touch target.
            fun sparks(label: String): Boolean {
                val center = toggle(label).boundsInRoot.center
                val pixels = Bitmap.createBitmap(24, 4, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(pixels)
                canvas.translate(-center.x, 2f - center.y)
                (root as View).draw(canvas)
                return (13..18).any { x -> pixels.getPixel(x, 2) != pixels.getPixel(19, 2) }
            }
            fun assertBurst(expected: Boolean) {
                val labels = setOf("点赞", "收藏")
                val animated = mutableSetOf<String>()
                repeat(12) {
                    frames(1)
                    labels.filterTo(animated, ::sparks)
                }
                assertEquals(if (expected) labels else emptySet<String>(), animated)
                labels.forEach { label ->
                    assertEquals(label, ToggleableState.On, toggle(label).config[SemanticsProperties.ToggleableState])
                }
                frames(40)
                assertFalse(sparks("点赞") || sparks("收藏"))
            }
            // Neither the delayed Room snapshot nor a duplicate-like correction is a new action.
            state.value = state.value.copy(favoriteFolders = saved, favoritesReady = true, liked = true, likeSyncVersion = 1)
            assertBurst(false)
            state.value = state.value.copy(favoriteFolders = emptySet(), liked = false)
            frames(40)
            state.value = state.value.copy(favoriteFolders = saved, liked = true)
            assertBurst(true)
            state.value = state.value.copy(favoriteFolders = emptySet(), liked = false)
            frames(40)
            state.value = state.value.copy(details = book.copy(sourceKey = "other"), favoriteFolders = saved, liked = true)
            assertBurst(false)
            reduce.value = true
            state.value = state.value.copy(favoriteFolders = emptySet(), liked = false)
            frames(4)
            state.value = state.value.copy(favoriteFolders = saved, liked = true)
            assertBurst(false)
        }
    }

    @Test fun likeAndHalfStarEditorUseSeparateActionsAndSingleHaptics() {
        ShadowChoreographer.setPaused(true)
        val liked = mutableStateOf(false)
        val editor = mutableStateOf(false)
        val feedback = Feedback()
        val ratings = mutableListOf<Int>()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                CompositionLocalProvider(LocalReVeneraHaptics provides feedback) {
                    ActionBar(
                        state = ComicDetailsUiState(likeEnabled = true, liked = liked.value, ratingEnabled = true),
                        onRead = {}, onStartOver = {}, startMenuOpen = false, onStartMenu = {},
                        onFavoriteClick = {}, onFavoriteLongClick = {},
                        onLike = { liked.value = !liked.value }, onRate = { editor.value = true },
                    )
                    if (editor.value) RatingDialog(0.0, dismiss = { editor.value = false }) {
                        ratings += it
                        editor.value = false
                    }
                }
            }
            frames()
            assertEquals(ToggleableState.Off, button("点赞").config[SemanticsProperties.ToggleableState])
            click("点赞")
            assertEquals(ToggleableState.On, button("点赞").config[SemanticsProperties.ToggleableState])
            click("评分")
            assertTrue(SemanticsProperties.Disabled in button("提交").config)
            val stars = button("选择星级")
            val root = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                .filterIsInstance<RootForTest>().single { view ->
                    view.semanticsOwner.getAllSemanticsNodes(true).any { SemanticsActions.SetProgress in it.config }
                } as View
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, fraction: Float) {
                val box = stars.boundsInRoot
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    box.left + fraction * box.width, box.center.y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(root.dispatchTouchEvent(event))
                event.recycle()
                frames(2)
            }
            send(MotionEvent.ACTION_DOWN, .05f)
            assertEquals(.5f, button("选择星级").config[SemanticsProperties.ProgressBarRangeInfo].current)
            send(MotionEvent.ACTION_MOVE, .85f)
            send(MotionEvent.ACTION_UP, .85f)
            assertEquals(4.5f, button("选择星级").config[SemanticsProperties.ProgressBarRangeInfo].current)
            assertEquals(listOf("select", "tap", "select", "select"), feedback.events)
            assertTrue(ratings.isEmpty())
            click("取消")
            assertTrue(ratings.isEmpty())
            click("评分")
            val adjust = button("选择星级").config[SemanticsActions.SetProgress].action!!
            assertTrue(adjust(4.5f))
            frames()
            assertFalse(adjust(4.5f))
            click("提交")
            assertEquals(listOf(9), ratings)
            assertEquals(listOf("tap", "tap", "select", "tap"), feedback.events.takeLast(4))
        }
    }

    @Test fun historyGatesBothReadingActionsAndFavoriteHoldsNeverOpenTheSheet() {
        ShadowChoreographer.setPaused(true)
        val ready = mutableStateOf(false)
        val expanded = mutableStateOf(false)
        val feedback = Feedback()
        val events = mutableListOf<String>()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                CompositionLocalProvider(LocalReVeneraHaptics provides feedback) {
                    ActionBar(
                        state = ComicDetailsUiState(historyReady = ready.value),
                        onRead = { events += "read" }, onStartOver = { events += "restart" },
                        startMenuOpen = expanded.value, onStartMenu = { expanded.value = it },
                        onFavoriteClick = { events += "folders" }, onFavoriteLongClick = { events += "save" },
                        onLike = {}, onRate = {},
                    )
                }
            }
            frames()
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            assertTrue(SemanticsProperties.Disabled in button("读取进度…").config)
            click("更多操作")
            assertFalse(expanded.value)
            ready.value = true
            frames()
            click("开始阅读")
            click("更多操作")
            assertTrue(expanded.value)
            click("从头开始")
            assertFalse(expanded.value)
            assertEquals(listOf("read", "restart"), events)

            fun press(hold: Int) {
                val down = SystemClock.uptimeMillis()
                val center = button("收藏").boundsInRoot.center
                fun send(action: Int) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, center.x, center.y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    assertTrue((root as View).dispatchTouchEvent(event))
                    event.recycle()
                }
                send(MotionEvent.ACTION_DOWN)
                frames(hold)
                send(MotionEvent.ACTION_UP)
                frames()
            }
            assertTrue(SemanticsActions.OnLongClick in button("收藏").config)
            feedback.events.clear()
            press(40)
            assertEquals(listOf("read", "restart", "save"), events)
            press(2)
            assertEquals(listOf("read", "restart", "save", "folders"), events)
            assertEquals(listOf("long", "tap"), feedback.events)
        }
    }

    class CoverApp : Application(), GeneratedComponent, ComicImageLoaderEntryPoint {
        private val loader by lazy { ImageLoader.Builder(this).build() }
        override fun imageLoader() = loader
        override fun onTerminate() {
            loader.shutdown()
            super.onTerminate()
        }
    }

    @Test
    @Config(application = CoverApp::class, qualifiers = "w320dp-h800dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun threeColumnGridAtDoubleFontScaleKeepsMetadataInsideEachCard() {
        ShadowChoreographer.setPaused(true)
        val books = List(3) { Comic(it.toString(), "书名较长需要省略的作品$it", "long_source_name_$it") }
        assertEquals(3, comicGridColumns(320.dp))
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    ComicCardGrid(books, "narrow", Modifier.width(320.dp), comicGridColumns(320.dp)) { _, _, _, _, _ -> }
                }
            }
            frames()
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val cards = root.semanticsOwner.getAllSemanticsNodes(true)
                .filter { SemanticsActions.OnClick in it.config }.sortedBy { it.boundsInRoot.left }
            assertEquals(3, cards.size)
            val labels = root.semanticsOwner.getAllSemanticsNodes(false)
            fun bounds(text: String) = labels.single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
            }.boundsInRoot
            cards.forEachIndexed { index, card ->
                val box = card.boundsInRoot
                assertEquals(cards.first().boundsInRoot.top, box.top, 1f)
                assertTrue(box.width >= 48f && box.height >= 48f && box.right <= 320f)
                val title = bounds(books[index].title)
                val source = bounds(books[index].sourceKey)
                assertTrue(title.top >= box.top + box.width / .7f - 1f)
                assertTrue(source.top >= title.bottom && source.left >= box.left && source.right <= box.right)
            }
        }
    }

    @Test
    @Config(application = CoverApp::class, qualifiers = "w320dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowCardEllipsizesLongSourceOnItsOwnLineBelowTheTitle() {
        ShadowChoreographer.setPaused(true)
        val comic = Comic("1", "很长的标题需要换行显示并在第二行末尾省略", "source_with_a_long_name")
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent { ComicCard(comic, "", { _, _, _, _, _ -> }, Modifier.width(92.dp)) }
            frames()
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val nodes = root.semanticsOwner.getAllSemanticsNodes(false)
            fun text(label: String, lines: Int) = nodes.single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label
            }.also { node ->
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                assertEquals(lines, layouts.single().lineCount)
                assertTrue(layouts.single().isLineEllipsized(lines - 1))
            }.boundsInRoot
            val title = text(comic.title, 2)
            val source = text(comic.sourceKey, 1)
            assertTrue(title.top >= 92f / .7f)
            assertTrue(source.top >= title.bottom && source.right <= 92f)
        }
    }

    @Test
    @Config(application = CoverApp::class, qualifiers = "w400dp-h1000dp-mdpi")
    fun cardSharesCoverWithHeaderAndRelatedCoverOpensItsOwnBook() {
        ShadowChoreographer.setPaused(true)
        val app = ApplicationProvider.getApplicationContext<CoverApp>()
        DetailsTestEnvironment(app).use { env ->
            runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key = 'demo'; name = 'Demo'; version = '1.0.0';
                        comic = {
                            loadInfo(id) {
                                return {title: 'Book', cover: 'cover', tags: {theme: ['travel']},
                                    likesCount: 7, isLiked: false,
                                    recommend: [{id: '2', title: 'Next', cover: 'next'}]};
                            },
                            likeComic(id, target) { return true; }
                        };
                    }
                """.trimIndent(), "demo.js")
            }
            val vm = ComicDetailsViewModel(
                env.manager, env.history, env.favorites, env.settings, EhTagAssetLoader(app),
                env.local, dagger.Lazy { error("Unexpected save") },
            )
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    val target = mutableStateOf<String?>(null)
                    val opened = mutableListOf<String>()
                    val searches = mutableListOf<String>()
                    lateinit var shared: SharedTransitionScope
                    host.get().setContent {
                        SharedTransitionLayout {
                            shared = this
                            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                                AnimatedContent(target.value) { key ->
                                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                                        if (key == null) ComicCard(
                                            Comic("1", "Book", "demo", cover = "cover"), "card",
                                            { _, _, _, _, selected -> target.value = selected }, Modifier.width(140.dp),
                                        ) else ComicDetailsRoute(
                                            "demo", "1", {}, { _, _, _ -> },
                                            { source, id, title, cover, selected ->
                                                opened.addAll(listOf(source, id, title, cover, selected))
                                            }, { _, tag, _ -> searches += tag },
                                            initialCoverUrl = "cover", viewModel = vm, sharedKey = key,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    frames()
                    val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
                    fun nodes() = root.semanticsOwner.getAllSemanticsNodes(true)
                    val card = nodes().single { SemanticsActions.OnClick in it.config }
                    assertEquals(140, card.size.width)
                    val badge = root.semanticsOwner.getAllSemanticsNodes(false).single {
                        it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "demo"
                    }
                    assertTrue("badge belongs at the leading edge", badge.boundsInRoot.center.x < card.boundsInRoot.center.x)
                    val title = root.semanticsOwner.getAllSemanticsNodes(false).single {
                        it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "Book"
                    }
                    // 140dp / 0.7 plus the title's 6dp top padding at mdpi.
                    assertEquals(206f, title.boundsInRoot.top - card.boundsInRoot.top, 0.5f)
                    assertTrue("source badge covers artwork", badge.boundsInRoot.top >= title.boundsInRoot.bottom)
                    assertTrue(badge.boundsInRoot.right <= card.boundsInRoot.right)
                    assertTrue(card.config[SemanticsActions.OnClick].action!!.invoke())
                    assertEquals("card", target.value)
                    frames(5)
                    assertTrue(shared.isTransitionActive)
                    val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
                    while (vm.state.value.loading && System.nanoTime() < deadline) frames(1)
                    frames(45)
                    assertFalse(shared.isTransitionActive)
                    val header = nodes().single { it.size == IntSize(112, 158) && SemanticsActions.OnLongClick in it.config }
                    assertFalse(SemanticsProperties.Disabled in header.config)
                    assertTrue(SemanticsActions.OnClick in header.config)
                    fun likeCounts() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                        .map { it.text }.filter { it.startsWith("点赞 ") }
                    assertEquals(listOf("点赞 7"), likeCounts())
                    assertTrue(button("点赞").config[SemanticsActions.OnClick].action!!.invoke())
                    val likeDeadline = System.nanoTime() + Duration.ofSeconds(4).toNanos()
                    while (vm.state.value.busy && System.nanoTime() < likeDeadline) frames(1)
                    frames(3)
                    assertEquals(listOf("点赞 8"), likeCounts())
                    val clipboard = app.getSystemService(android.content.ClipboardManager::class.java)
                    click("更多")
                    assertTrue(SemanticsProperties.Disabled in button("复制链接").config)
                    click("复制标题")
                    assertEquals("Book", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                    click("更多")
                    click("复制 ID")
                    assertEquals("1", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                    assertTrue(button("travel").config[SemanticsActions.OnLongClick].action!!.invoke())
                    frames()
                    assertEquals("theme:travel", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                    assertTrue(searches.isEmpty())
                    click("travel")
                    assertEquals(listOf("theme:travel"), searches)
                    val related = nodes().single { it.size == IntSize(104, 149) && SemanticsActions.OnClick in it.config }
                    assertTrue(related.config[SemanticsActions.OnClick].action!!.invoke())
                    val origin = sharedCoverKey("details.related", "demo", "1")
                    assertEquals(listOf("demo", "2", "Next", "next", sharedCoverKey(origin, "demo", "2")), opened)
                }
            } finally {
                vm.viewModelScope.cancel()
                frames()
            }
        }
    }
}
