package com.github.gwx90.revenera.feature.reader

import android.graphics.Insets
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.core.view.allViews
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import com.github.gwx90.revenera.core.model.ReaderMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ReaderControlsTest : ReaderUiFixture() {
    private fun ComponentActivity.showHud(frame: (() -> Boolean) -> Unit): RootForTest {
        val root = window.decorView.allViews.filterIsInstance<RootForTest>().single()
        val view = root as View
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time, action, view.width / 2f, view.height / 2f, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
        frame { root.control("章节目录") != null }
        return root
    }

    @Test
    fun modeMenuExposesOneSelectionAndUpdatesTheToolbar() {
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val root = activity.showHud(frame)
            assertEquals(listOf("tap"), haptics.events)
            assertTrue(root.control("向右分页")!!.config[SemanticsActions.OnClick].action!!.invoke())
            fun popup() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                .filterIsInstance<RootForTest>().firstOrNull { it.control("向下连续") != null }
            frame { popup() != null }
            val menu = checkNotNull(popup())
            val modes = menu.semanticsOwner.getAllSemanticsNodes(true).filter { SemanticsProperties.Selected in it.config }
            assertEquals(ReaderMode.entries.size, modes.size)
            assertEquals(menu.control("向右分页")!!.id, modes.single { it.config[SemanticsProperties.Selected] }.id)
            assertTrue(menu.control("向左分页")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { popup() == null && root.control("向左分页") != null }
            assertEquals(listOf("tap", "tap", "select"), haptics.events)
        }
    }

    @Test
    fun retryingAnImageDoesNotAlsoToggleTheHud() {
        onRequest = { throw java.io.IOException("断网") }
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val view = root as View
            frame { root.control("重试第 1 页") != null }
            val at = root.control("重试第 1 页")!!.boundsInRoot.center
            onRequest = {}
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
                frame { true }
            }
            repeat(32) { frame { true } } // Let any pending double-tap timeout expire.
            assertNull(root.control("重试第 1 页"))
            assertEquals(listOf("tap"), haptics.events)
            assertNull(root.control("章节目录"))
            frame {
                root.semanticsOwner.getAllSemanticsNodes(false).any {
                    "第 1 页" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                }
            }
            activity.showHud(frame)
            assertEquals(listOf("tap", "tap"), haptics.events)
        }
    }

    @Test
    fun zoomAndQuickCollectSignalOnceAndCancelledSwipeDoesNotCollect() {
        runBlocking {
            settings.update { it.copy(enableLongPressToZoom = true, quickCollectImage = QuickCollectImageMode.SWIPE) }
        }
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            fun gesture(hold: Int, end: Int) {
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, y: Float) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, view.width / 2f, y, 0)
                    view.dispatchTouchEvent(event)
                    event.recycle()
                    frame { true }
                }
                send(MotionEvent.ACTION_DOWN, 200f)
                repeat(hold) { frame { true } }
                send(MotionEvent.ACTION_MOVE, 440f)
                send(end, 440f)
            }
            gesture(1, MotionEvent.ACTION_CANCEL)
            assertTrue(haptics.events.isEmpty())
            gesture(30, MotionEvent.ACTION_UP)
            assertEquals(listOf("long"), haptics.events)
            gesture(1, MotionEvent.ACTION_UP)
            assertEquals(listOf("long", "select"), haptics.events)
            frame { runBlocking { db.imageFavoriteDao().observeComics().first().isNotEmpty() } }
        }
    }

    @Test
    fun toolbarSeparatesCanvasAndTimedPageTurnLabelsOnOneLine() {
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val root = activity.showHud(frame)
            fun singleLine(label: String) {
                val node = checkNotNull(root.label(label)) { label }
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                val layout = layouts.single()
                assertEquals(label, 1, layout.lineCount)
                assertFalse(label, layout.layoutInput.softWrap)
                assertEquals(label, 1, layout.layoutInput.maxLines)
                assertFalse(label, layout.isLineEllipsized(0))
                assertEquals(label, label.length, layout.getLineEnd(0, visibleEnd = true))
                assertEquals(label, layout.size.width.toFloat(), node.boundsInRoot.width, 1f)
                assertEquals(label, layout.size.height.toFloat(), node.boundsInRoot.height, 1f)
            }
            listOf("单页操作", "向右分页", "标准画布", "自动翻页", "自动旋转").forEach(::singleLine)
            assertTrue(root.control("标准画布")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { root.control("原生画布") != null }
            singleLine("原生画布")
            haptics.events.clear()
            vm.auto(1)
            frame { root.control("暂停翻页") != null }
            singleLine("暂停翻页")
            frame { (vm.state.value as? ReaderState.Reading)?.page == 2 }
            assertTrue(haptics.events.isEmpty())
            assertTrue(root.control("暂停翻页")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { root.control("自动翻页") != null }
            assertEquals(listOf("tap"), haptics.events)
            // A second row must not push the page slider under the floating undo button.
            assertTrue(vm.actions.removal.stage(setOf("reader-page"), 15_000) { error("undo expected") })
            frame { root.control("撤销") != null }
            val undo = root.control("撤销")!!
            val slider = root.semanticsOwner.getAllSemanticsNodes(true).single {
                "阅读页码" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            val buttonBounds = undo.boundsInRoot
            assertTrue(undo.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue("$buttonBounds vs ${slider.boundsInRoot}", buttonBounds.bottom <= slider.boundsInRoot.top)
        }
    }

    @Test
    fun panelCloseButtonsChangeShapeAndRecoverAfterCancelledPress() {
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val root = activity.showHud(frame)
            val view = root as View
            fun frames(count: Int) = repeat(count) { frame { true } }
            for (title in listOf("阅读设置", "章节目录", "章节评论")) {
                haptics.events.clear()
                assertTrue(root.control(title)!!.config[SemanticsActions.OnClick].action!!.invoke())
                frames(40)
                // A cancelled press should morph the text button, then leave the same panel open.
                val close = checkNotNull(root.control("关闭"))
                val initial = close.cornerRadius()
                val down = SystemClock.uptimeMillis()
                val at = close.boundsInRoot.center
                fun touch(action: Int) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                    view.dispatchTouchEvent(event)
                    event.recycle()
                    frames(24)
                }
                touch(MotionEvent.ACTION_DOWN)
                assertTrue("$title close button did not morph", root.control("关闭")!!.cornerRadius() < initial)
                touch(MotionEvent.ACTION_CANCEL)
                assertEquals(initial, root.control("关闭")!!.cornerRadius(), .5f)
                assertEquals(listOf("tap"), haptics.events)
                assertTrue(root.control("关闭")!!.config[SemanticsActions.OnClick].action!!.invoke())
                frame { root.control("关闭") == null }
                assertEquals(listOf("tap", "tap"), haptics.events)
            }
        }
    }

    @Test
    fun panelsSlideInsideSafeInsetsAndRetainContentUntilExit() {
        withLiveReader { activity, frame ->
            val root = activity.showHud(frame)
            val view = root as View
            val top = 56
            val bottom = 36
            val margin = 12f * view.resources.displayMetrics.density
            view.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, top, 0, 0))
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, bottom))
                .setVisible(WindowInsets.Type.systemBars(), true).build())
            fun frames(count: Int) = repeat(count) { frame { true } }
            frames(3)
            for (title in listOf("阅读设置", "章节目录", "章节评论")) {
                fun panel() = root.semanticsOwner.getAllSemanticsNodes(false).singleOrNull {
                    it.config.getOrNull(SemanticsProperties.PaneTitle) == title
                }
                assertTrue(root.control(title)!!.config[SemanticsActions.OnClick].action!!.invoke())
                frames(7)
                val entering = checkNotNull(panel()).positionInRoot.x
                frames(16)
                val bounds = checkNotNull(panel()).boundsInRoot
                assertTrue("$title entering $entering -> $bounds", entering > bounds.left)
                assertEquals(top + margin, bounds.top, 1f)
                assertEquals(view.height - bottom - margin, bounds.bottom, 1f)
                assertTrue(root.control("关闭")!!.config[SemanticsActions.OnClick].action!!.invoke())
                frames(6)
                assertTrue("$title leaving", checkNotNull(panel()).positionInRoot.x > bounds.left)
                assertNotNull(root.control("关闭"))
                frames(14)
                assertNull(panel())
            }
        }
    }

    @Test
    fun reducedMotionShowsAndHidesPanelWithoutSliding() {
        withLiveReader(reduce = true) { activity, frame ->
            val root = activity.showHud(frame)
            assertTrue(root.control("阅读设置")!!.config[SemanticsActions.OnClick].action!!.invoke())
            repeat(3) { frame { true } }
            val button = checkNotNull(root.control("关闭"))
            assertFalse(button.boundsInRoot.isEmpty)
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            repeat(3) { frame { true } }
            assertNull(root.control("关闭"))
        }
    }

    @Test
    fun predictiveBackCancelsWithoutClosingThenDismissesDrawerBeforeHud() {
        withLiveReader { activity, awaitUi ->
            val root = activity.showHud(awaitUi)
            fun menu() = root.control("章节目录")
            assertTrue(checkNotNull(menu()).config[SemanticsActions.OnClick].action?.invoke() == true)
            awaitUi { volume.listener == null }
            repeat(22) { awaitUi { true } }
            fun panelX() = checkNotNull(root.label("章节目录")).positionInRoot.x
            val start = panelX()
            val back = activity.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(100f, 80f, .7f, BackEventCompat.EDGE_LEFT))
            awaitUi { volume.listener == null }
            awaitUi { panelX() > start }
            back.dispatchOnBackCancelled()
            awaitUi { menu() != null && panelX() == start }
            assertNull(volume.listener)
            back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(90f, 80f, .6f, BackEventCompat.EDGE_LEFT))
            awaitUi { panelX() > start }
            val release = panelX()
            back.onBackPressed()
            awaitUi { volume.listener != null }
            assertTrue("No jump back on commit", panelX() >= release)
            assertTrue(menu() != null)
            back.onBackPressed()
            awaitUi { menu() == null }
            assertFalse(activity.isFinishing)
        }
    }

    @Test
    fun imageScriptEditorKeepsMonospaceLinesAndDiscardsCancelledDraft() {
        val original = runBlocking { settings.current().customImageProcessing }
        withUi(content = { ReaderSettings(settings, "id", "reader_test", {}) }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            frame { root.control("编辑图片处理脚本") != null }
            assertTrue(root.control("编辑图片处理脚本")!!.config[SemanticsActions.OnClick].action!!.invoke())
            fun dialog() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                .filterIsInstance<RootForTest>().firstOrNull { it.control("恢复默认") != null }
            frame { dialog() != null }
            val editor = checkNotNull(dialog())
            fun field() = editor.semanticsOwner.getAllSemanticsNodes(true).single { SemanticsActions.SetText in it.config }
            val draft = AnnotatedString("function processImage(image) {\n  return image\n}")
            assertTrue(field().config[SemanticsActions.SetText].action!!.invoke(draft))
            frame { field().config[SemanticsProperties.EditableText].text == draft.text }
            editor.measureAndLayoutForTest()
            val layouts = mutableListOf<TextLayoutResult>()
            field().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            assertEquals(FontFamily.Monospace, layouts.single().layoutInput.style.fontFamily)
            assertTrue(layouts.single().lineCount >= 3)
            assertTrue(editor.control("取消")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { dialog() == null }
            assertEquals(original, runBlocking { settings.current().customImageProcessing })
        }
    }

    @Test
    fun groupedReaderChoicesWriteOnlyTheSelectedScope() {
        withLiveReader { activity, frame ->
            val root = activity.showHud(frame)
            assertTrue(root.control("阅读设置")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { root.control("滑动") != null }
            assertNotNull(root.label("正在修改 · 全局"))
            assertNotNull(root.label("手势与缩放"))
            assertTrue(root.control("滑动")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { (vm.state.value as? ReaderState.Reading)?.config?.quickCollect == QuickCollectImageMode.SWIPE }
            runBlocking {
                val stored = settings.settings.first()
                assertEquals(QuickCollectImageMode.SWIPE, stored.quickCollectImage)
                assertTrue(stored.comicSpecificSettings.isEmpty())
                assertTrue(stored.deviceSpecificSettings.isEmpty())
            }
        }
    }
}
