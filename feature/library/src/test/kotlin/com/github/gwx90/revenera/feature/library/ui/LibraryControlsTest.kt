package com.github.gwx90.revenera.feature.library.ui

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.library.LibraryTestEnvironment
import com.github.gwx90.revenera.feature.library.download.DownloadQueue
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h720dp-mdpi", application = ComicTileHapticsTest.CoverApp::class)
class LibraryControlsTest {
    private val app = ApplicationProvider.getApplicationContext<ComicTileHapticsTest.CoverApp>()

    private fun frames(count: Int = 5) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    private fun nodes(merged: Boolean = true) = WindowInspector.getGlobalWindowViews()
        .asSequence().flatMap { it.allViews }.filterIsInstance<RootForTest>().flatMap {
            it.measureAndLayoutForTest()
            it.semanticsOwner.getAllSemanticsNodes(merged)
        }.toList()

    private fun SemanticsNode.hasText(label: String) =
        config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }

    private fun control(label: String) = nodes().single { it.hasText(label) }

    private fun SemanticsNode.click() {
        assertTrue(config[SemanticsActions.OnClick].action!!.invoke())
        frames()
    }

    private fun await(ready: () -> Boolean) {
        val limit = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        do {
            frames()
            if (ready()) return
            Thread.sleep(1)
        } while (System.nanoTime() < limit)
        fail("Timed out waiting for UI state")
    }

    private fun screen(test: LibraryTestEnvironment.(ComponentActivity) -> Unit) {
        ShadowChoreographer.setPaused(true)
        LibraryTestEnvironment(app).use { env ->
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    env.test(host.get())
                }
            } finally {
                frames()
            }
        }
    }

    private fun LibraryTestEnvironment.books(activity: ComponentActivity, read: (String, String) -> Unit) {
        runBlocking {
            for ((title, time) in listOf("Alpha" to 2L, "Beta" to 1L)) {
                database.localComicDao().upsert(LocalComicEntity(
                    title, "local", title, subtitle = "author-$time", directory = app.filesDir.path,
                    cover = "$title.jpg", createdAt = time,
                ))
            }
        }
        val model = ShelfViewModel(app, database)
        activity.setContent { ReVeneraTheme { LibraryRoute({}, read, model) } }
        await { nodes().any { it.hasText("Beta") } }
        frames(30)
    }

    @Test fun narrowTileKeepsSourceAndRemovalBelowTheFullCover() = screen { activity ->
        val source = "Source with a long name"
        var removed = 0
        val active = mutableStateOf(true)
        activity.setContent {
            ReVeneraTheme {
                ComicTile("", source, "1", "Test", { fail() }, Modifier.width(112.dp),
                    aspectRatio = 0.7f, onDelete = { removed++ }, deleteEnabled = active.value)
            }
        }
        frames()
        val tile = control("Test").boundsInRoot
        val badge = nodes(false).single { it.hasText(source) }.boundsInRoot
        fun removeButton() = nodes().single { "移除" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        val remove = removeButton()
        assertTrue(badge.top >= tile.top + 160f)
        assertTrue(remove.boundsInRoot.top >= tile.top + 160f)
        assertTrue(badge.right <= remove.boundsInRoot.left)
        remove.click()
        assertEquals(1, removed)
        active.value = false
        frames()
        assertTrue(SemanticsProperties.Disabled in removeButton().config)
        assertEquals(tile, control("Test").boundsInRoot)
    }

    @Test fun optionalImportFolderKeepsItsDraftSeparateFromSearch() = screen { activity ->
        books(activity) { _, _ -> fail() }
        fun folder() = nodes().single { it.hasText("同时加入收藏夹（可选）") && SemanticsActions.SetText in it.config }
        control("导入").click()
        assertTrue(SemanticsProperties.Disabled !in control("继续").config)
        assertTrue(folder().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("备选夹")))
        frames()
        control("取消").click()
        assertEquals("", nodes().single { SemanticsActions.SetText in it.config }.config[SemanticsProperties.EditableText].text)
        control("导入").click()
        assertEquals("备选夹", folder().config[SemanticsProperties.EditableText].text)
    }

    @Test fun shelfSwipeCancelAndBackRestoreTheCardAndAllowAnotherSwipe() = screen { activity ->
        books(activity) { _, _ -> fail("Unexpected read") }
        val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
        val bounds = control("Alpha").boundsInRoot
        for (back in listOf(false, true)) {
            val start = SystemClock.uptimeMillis()
            fun send(action: Int, fraction: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    bounds.left + bounds.width * fraction, bounds.center.y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                view.dispatchTouchEvent(event)
                event.recycle()
                frames(1)
            }
            send(MotionEvent.ACTION_DOWN, .1f)
            send(MotionEvent.ACTION_MOVE, .32f)
            send(MotionEvent.ACTION_MOVE, .86f)
            send(MotionEvent.ACTION_UP, .86f)
            await { nodes().any { it.hasText("删除 Alpha") } }
            if (back) (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
            else control("取消").click()
            frames(40)
            assertTrue(nodes().none { it.hasText("删除 Alpha") })
            assertEquals(bounds, control("Alpha").boundsInRoot)
        }
        val actions = nodes().flatMap { it.config.getOrNull(SemanticsActions.CustomActions).orEmpty() }
        assertTrue(actions.first { it.label == "删除" }.action())
        await { nodes().any { it.hasText("取消") } }
        control("取消").click()
        assertTrue(nodes().none { it.hasText("撤销") })
    }

    @Test fun firstTapFiltersByAuthorAndSearchClearsFocusBeforeSelection() = screen { activity ->
        books(activity) { _, _ -> fail() }
        fun field() = nodes().single { SemanticsActions.SetText in it.config }
        val center = field().boundsInRoot.center
        val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, center.x, center.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(view.dispatchTouchEvent(event))
            event.recycle()
            frames()
        }
        assertTrue(field().config[SemanticsProperties.Focused])
        val info = EditorInfo()
        val input = checkNotNull(view.onCreateInputConnection(info))
        assertEquals(EditorInfo.IME_ACTION_SEARCH, info.imeOptions and EditorInfo.IME_MASK_ACTION)
        assertTrue(input.commitText("AUTHOR-1", 1))
        await { nodes().none { it.hasText("Alpha") } }
        assertFalse(control("Beta").boundsInRoot.isEmpty)
        assertTrue(input.performEditorAction(EditorInfo.IME_ACTION_SEARCH))
        frames()
        assertFalse(field().config[SemanticsProperties.Focused])
        nodes().single { "清空输入" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.click()
        assertEquals("", field().config[SemanticsProperties.EditableText].text)
        await { nodes().any { it.hasText("Alpha") } }
        nodes().single {
            it.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox && it.parent?.hasText("Beta") == true
        }.click()
        assertTrue(nodes().none { SemanticsActions.SetText in it.config })
        control("取消选择 1").click()
        assertTrue(SemanticsActions.SetText in field().config)
    }

    @Test fun shelfSortGroupsKeepSelectionAndFilesUseTheInjectedLoader() = screen { activity ->
        var opened: Pair<String, String>? = null
        books(activity) { source, id -> opened = source to id }
        assertEquals(setOf(app.filesDir.resolve("Alpha.jpg"), app.filesDir.resolve("Beta.jpg")), app.fileRequests)
        val layouts = mutableListOf<TextLayoutResult>()
        val title = nodes(false).single { it.hasText("Alpha") }
        assertTrue(title.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
        assertEquals(FontWeight.Bold, layouts.single().layoutInput.style.fontWeight)
        fun checked(label: String) = control(label).config[SemanticsProperties.ToggleableState] == ToggleableState.On
        fun first(label: String) {
            frames(40)
            val books = nodes().filter { it.hasText("Alpha") || it.hasText("Beta") }
            assertEquals(2, books.size)
            assertTrue(books.minBy { it.boundsInRoot.left }.hasText(label))
        }
        for (label in listOf("按时间", "按名称", "降序", "升序")) {
            val button = control(label)
            assertEquals(label, button.size.width.toFloat(), button.boundsInRoot.width, 1f)
        }
        assertTrue(checked("按时间") && checked("降序"))
        first("Alpha")
        control("按名称").click()
        assertTrue(checked("按名称") && !checked("按时间"))
        first("Beta")
        control("升序").click()
        assertTrue(checked("升序") && !checked("降序"))
        first("Alpha")
        control("Alpha").click()
        assertEquals("local" to "Alpha", opened)
    }

    @Test
    @Config(qualifiers = "w368dp-h720dp-mdpi")
    fun shelfAlignsWithSearchAndClearsDockOnce() = screen { activity ->
        runBlocking {
            for (i in 1..16) database.localComicDao().upsert(LocalComicEntity(
                "id$i", "local", "Book$i", directory = app.filesDir.path, cover = "$i.jpg", createdAt = i.toLong(),
            ))
        }
        val model = ShelfViewModel(app, database)
        val dock = mutableStateOf(0.dp)
        activity.setContent {
            CompositionLocalProvider(LocalFloatingDockInset provides dock.value) {
                ReVeneraTheme { LibraryRoute({}, { _, _ -> }, model) }
            }
        }
        await { nodes().any { it.hasText("Book16") } }
        frames(30)
        val search = nodes().single { SemanticsActions.SetText in it.config }.boundsInRoot
        val left = control("Book16").boundsInRoot
        val right = control("Book15").boundsInRoot
        assertEquals(search.left, left.left, 1f)
        assertEquals(search.right, right.right, 1f)
        assertEquals(8f, right.left - left.right, 1f)
        fun grid() = nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
        for (inset in listOf(0, 88)) {
            dock.value = inset.dp
            frames()
            assertTrue(grid().config[SemanticsActions.ScrollToIndex].action!!.invoke(16))
            frames(30)
            val last = control("Book1")
            assertEquals(last.size.height.toFloat(), last.boundsInRoot.height, 1f)
            assertEquals(100f + inset, grid().boundsInRoot.bottom - last.boundsInRoot.bottom, 1f)
            assertTrue(model.removals.stage(setOf("pending"), 15_000) { fail() })
            frames()
            val undo = control("撤销")
            assertEquals(56f, undo.boundsInRoot.height, 1f)
            assertTrue(undo.hasText("15"))
            val label = nodes(false).single { it.hasText("撤销") }
            assertTrue(label.boundsInRoot.left - undo.boundsInRoot.left >= 16f)
            // System.nanoTime follows real time even when Robolectric advances the main looper.
            runBlocking {
                withTimeout(3_000) {
                    while (!control("撤销").hasText("14")) {
                        delay(25)
                        frames()
                    }
                }
            }
            assertEquals(16f + inset, grid().boundsInRoot.bottom - undo.boundsInRoot.bottom, 1f)
            undo.click()
            assertTrue(model.removals.hidden.value.isEmpty())
        }
    }

    @Test fun threadsMenuScrollsToSixteenAndKeepsOnlyOneSelection() = screen { activity ->
        val model = DownloadsViewModel(DownloadQueue(app, database) { error("no transfers") }, settings)
        try {
            activity.setContent { ReVeneraTheme { DownloadsRoute({}, model) } }
            frames()
            control("图片并发 5").click()
            frames(30)
            fun selected() = nodes().single { it.config.getOrNull(SemanticsProperties.Selected) == true }
            assertTrue(selected().hasText("5"))
            val scroll = nodes().single {
                SemanticsActions.ScrollBy in it.config &&
                    (it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f
            }.config
            val range = scroll[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(scroll[SemanticsActions.ScrollBy].action!!.invoke(0f, range.maxValue()))
            await { range.value() == range.maxValue() }
            assertFalse(control("16").boundsInRoot.isEmpty)
            control("16").click()
            await { nodes().any { it.hasText("图片并发 16") } }
            frames(30)
            control("图片并发 16").click()
            frames(30)
            assertTrue(selected().hasText("16"))
        } finally {
            model.viewModelScope.cancel()
        }
    }

    @Test fun briefHistoryLongPressSelectsAndDetailsStayInMenu() = screen { activity ->
        runBlocking { history.recordVisit(HistoryRecord("id", "Book", "", 42, "src")) }
        val model = HistoryViewModel(history, settings) { null }
        var opens = 0
        try {
            activity.setContent { ReVeneraTheme {
                HistoryRoute(onOpenComic = { _, _, _, _, _ -> opens++ }, onResumeComic = { _, _, _, _, _ -> }, viewModel = model)
            } }
            await { nodes().any { it.hasText("Book") } }
            fun button(label: String) = nodes().single {
                label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            button("切换为简洁网格").click()
            await { nodes().none { SemanticsActions.CustomActions in it.config } && nodes().any { it.hasText("Book") } }
            assertTrue(control("Book").config[SemanticsActions.OnLongClick].action!!.invoke())
            assertEquals(1, model.state.value.selected.size)
            assertEquals(0, opens)
            model.deselect()
            frames(12)
            button("Book 更多操作").click()
            frames(20)
            control("查看详情").click()
            assertEquals(1, opens)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    @Test fun historyCommandsKeepButtonRolesAndStartSelection() = screen { activity ->
        runBlocking { history.recordVisit(HistoryRecord("id", "Book", "", 42, "src")) }
        val model = HistoryViewModel(history, settings) { null }
        try {
            activity.setContent { ReVeneraTheme {
                HistoryRoute(onOpenComic = { _, _, _, _, _ -> }, onResumeComic = { _, _, _, _, _ -> }, viewModel = model)
            } }
            await { nodes().any { it.hasText("Book") } }
            nodes().single {
                "Book 更多操作" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }.click()
            frames(20)
            for (command in listOf("多选", "刷新信息", "删除")) {
                val config = control(command).config
                assertEquals(Role.Button, config[SemanticsProperties.Role])
                assertFalse(config.getOrNull(SemanticsProperties.Selected) == true)
                assertFalse(SemanticsProperties.ToggleableState in config)
            }
            control("多选").click()
            assertEquals(1, model.state.value.selected.size)
        } finally {
            model.viewModelScope.cancel()
        }
    }
}
