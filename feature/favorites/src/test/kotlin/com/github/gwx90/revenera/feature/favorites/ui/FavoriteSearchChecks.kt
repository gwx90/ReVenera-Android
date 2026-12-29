package com.github.gwx90.revenera.feature.favorites.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.robolectric.Shadows.shadowOf

private fun nodes(): List<SemanticsNode> {
    Snapshot.sendApplyNotifications()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    return WindowInspector.getGlobalWindowViews().flatMap { window ->
        window.allViews.filterIsInstance<RootForTest>().flatMap {
            it.measureAndLayoutForTest()
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        }
    }
}

private fun SemanticsNode.hasText(text: String) =
    config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text }

private suspend fun awaitNode(match: (SemanticsNode) -> Boolean): SemanticsNode = withTimeout(5000) {
    var node = nodes().firstOrNull(match)
    while (node == null) {
        delay(5)
        node = nodes().firstOrNull(match)
    }
    node
}

private fun SemanticsNode.click() = assertTrue(config[SemanticsActions.OnClick].action!!.invoke())

internal suspend fun checkNetworkActions() {
    val action = awaitNode { it.hasText("转为本地收藏夹") && SemanticsProperties.Disabled !in it.config }
    assertEquals(12f, action.boundsInRoot.left, 1f)
    val create = awaitNode { it.hasText("新建文件夹") }
    assertEquals(8f, create.boundsInRoot.left - action.boundsInRoot.right, 1f)
}

internal suspend fun checkFavoriteGridEnd(dock: MutableState<Dp>, lastIndex: Int, drawer: Boolean = false) {
    if (drawer) {
        awaitNode { "收藏夹" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.click()
        repeat(10) { nodes() }
    }
    fun isList(node: SemanticsNode) = SemanticsProperties.VerticalScrollAxisRange in node.config &&
        !node.boundsInRoot.isEmpty && (node.boundsInRoot.width <= 256f) == drawer
    awaitNode(::isList)
    for (inset in listOf(0, 88)) {
        dock.value = inset.dp
        repeat(3) { nodes() }
        assertTrue(nodes().single(::isList).config[SemanticsActions.ScrollToIndex].action!!.invoke(lastIndex))
        repeat(5) { nodes() }
        // Jumping to the last item can leave part of the trailing padding offscreen.
        val config = nodes().single(::isList).config
        val range = config[SemanticsProperties.VerticalScrollAxisRange]
        if (range.value() < range.maxValue()) {
            assertTrue(config[SemanticsActions.ScrollBy].action!!.invoke(0f, range.maxValue()))
            repeat(12) { nodes() }
        }
        assertEquals(range.maxValue(), range.value(), 1f)
        val list = nodes().single(::isList)
        val last = list.children.maxBy { it.boundsInRoot.bottom }
        assertEquals(last.size.height.toFloat(), last.boundsInRoot.height, 1f)
        if (drawer) assertEquals(12f, last.boundsInRoot.left, 1f)
        assertEquals((if (drawer) 8f else 12f) + inset, list.boundsInRoot.bottom - last.boundsInRoot.bottom, 1f)
    }
}

private fun View.tap(node: SemanticsNode) {
    val center = node.boundsInWindow.center
    val down = SystemClock.uptimeMillis()
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, center.x, center.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        assertTrue(dispatchTouchEvent(event))
        event.recycle()
    }
}

internal suspend fun View.checkUndoAndSnackbar(vm: FavoritesViewModel, dock: MutableState<Dp>) {
    val tile = awaitNode { it.hasText("Folder1") && SemanticsActions.OnLongClick in it.config }
    val original = tile.boundsInRoot
    assertTrue(tile.config[SemanticsActions.OnLongClick].action!!.invoke())
    val cancel = awaitNode { it.hasText("取消 (1)") }
    assertEquals(12f, cancel.boundsInRoot.left, 1f)
    awaitNode { it.hasText("删除") }.click()
    awaitNode { it.hasText("撤销") }
    vm.download(vm.state.value.items.takeLast(1))
    awaitNode { it.hasText("本地漫画无需下载") }
    fun positions(): Pair<Float, Float> {
        repeat(5) { nodes() }
        val items = nodes()
        val message = items.single { it.hasText("本地漫画无需下载") }.boundsInRoot
        val undo = items.single { it.hasText("撤销") }.boundsInRoot
        assertTrue(message.bottom <= undo.top)
        return message.top to undo.top
    }
    val before = positions()
    dock.value = 88.dp
    val after = positions()
    tap(nodes().single { it.hasText("撤销") })
    assertTrue(vm.removal.hidden.value.isEmpty())
    repeat(10) { nodes() }
    val first = awaitNode { it.hasText(vm.state.value.items.first().name) && SemanticsActions.OnLongClick in it.config }
    assertEquals(tile.size.height.toFloat(), first.boundsInRoot.height, 1f)
    assertEquals(original.top, first.boundsInRoot.top, 1f)
    assertEquals(88f, before.first - after.first, 1f)
    assertEquals(88f, before.second - after.second, 1f)
}

internal suspend fun View.checkUndoAfterScroll(vm: FavoritesViewModel) {
    val row = awaitNode { SemanticsActions.CustomActions in it.config && !it.boundsInRoot.isEmpty }
    assertTrue(row.config[SemanticsActions.CustomActions].single { it.label == "删除" }.action())
    awaitNode { it.hasText("撤销") }
    repeat(8) { nodes() }
    val grid = nodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config && it.boundsInRoot.width > 256f }
    assertTrue(grid.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 420f))
    repeat(12) { nodes() }
    val visible = nodes().first {
        SemanticsActions.OnLongClick in it.config && it.hasText("Folder1") && it.boundsInRoot.height >= 90f
    }
    val label = visible.config[SemanticsProperties.Text].first { it.text.startsWith("Book") }.text
    assertNotEquals(vm.state.value.items.first().name, label)
    val top = visible.boundsInRoot.top
    tap(nodes().single { it.hasText("撤销") })
    repeat(12) { nodes() }
    assertTrue(vm.removal.hidden.value.isEmpty())
    assertEquals(top, awaitNode { it.hasText(label) && SemanticsActions.OnLongClick in it.config }.boundsInRoot.top, 1f)
}

internal suspend fun View.checkFavoriteSearch(item: String, cancel: String) {
    fun field() = nodes().singleOrNull { SemanticsActions.SetText in it.config }
    awaitNode { it.hasText("Beta") }
    val input = checkNotNull(field())
    assertFalse(input.config[SemanticsProperties.Focused])
    tap(input)
    val focused = checkNotNull(field()).config
    assertTrue(focused[SemanticsProperties.Focused])
    val editor = allViews.filterIsInstance<RootForTest>().single() as View
    val info = EditorInfo()
    val inputConnection = checkNotNull(editor.onCreateInputConnection(info))
    assertEquals(EditorInfo.IME_ACTION_SEARCH, info.imeOptions and EditorInfo.IME_MASK_ACTION)
    assertTrue(inputConnection.commitText("Alpha", 1))
    withTimeout(5000) { while (nodes().any { it.hasText("Beta") }) delay(5) }
    awaitNode { it.hasText("Alpha") && SemanticsActions.SetText !in it.config }
    assertTrue(inputConnection.performEditorAction(EditorInfo.IME_ACTION_SEARCH))
    assertFalse(field()!!.config[SemanticsProperties.Focused])
    awaitNode { "清空输入" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.click()
    awaitNode { it.hasText("Beta") }
    assertEquals("", field()!!.config[SemanticsProperties.EditableText].text)
    val tile = awaitNode { it.hasText(item) && SemanticsActions.OnLongClick in it.config }
    assertTrue(tile.config[SemanticsActions.OnLongClick].action!!.invoke())
    val exit = awaitNode { it.hasText(cancel) }
    assertTrue(nodes().none { SemanticsActions.SetText in it.config })
    exit.click()
    assertNotNull(field())
}

internal suspend fun checkFavoriteToggle(label: String, checked: Boolean, click: Boolean = false) {
    val state = if (checked) ToggleableState.On else ToggleableState.Off
    val control = awaitNode {
        it.hasText(label) && it.config.getOrNull(SemanticsProperties.ToggleableState) == state &&
            SemanticsProperties.Disabled !in it.config
    }
    if (click) control.click()
}

internal suspend fun View.checkImageCardAndDrill(vm: ImageFavoriteViewModel, surface: Int) {
    val title = awaitNode { it.hasText("Alpha") }
    val card = generateSequence(title) { it.parent }.first { SemanticsProperties.Shape in it.config }
    assertEquals(RoundedCornerShape(24.dp), card.config[SemanticsProperties.Shape])
    val bounds = card.boundsInWindow
    val pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        draw(Canvas(pixels))
        assertEquals(surface, pixels.getPixel(bounds.center.x.toInt(), bounds.top.toInt() + 6))
    } finally {
        pixels.recycle()
    }
    val group = checkNotNull(vm.state.value).second.first { it.comic.title == "Alpha" }
    vm.drill.value = ImageBar(ImageMetric.Comic, group.key, "单本统计", 1)
    val chip = awaitNode { it.hasText("单本统计") }
    assertTrue(chip.config[SemanticsProperties.Selected])
    assertEquals(CircleShape, chip.config[SemanticsProperties.Shape])
    assertEquals("清除统计筛选", chip.config[SemanticsActions.OnClick].label)
    chip.click()
    assertNull(vm.drill.value)
    awaitNode { it.hasText("Beta") }
}

internal suspend fun checkFavoriteMenu(label: String, other: String) {
    suspend fun tag(text: String) = awaitNode { it.hasText(text) && it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
    tag(label).click()
    val selected = awaitNode { it.hasText(label) && SemanticsProperties.Selected in it.config }
    assertTrue(selected.config[SemanticsProperties.Selected])
    val next = awaitNode { it.hasText(other) && SemanticsProperties.Selected in it.config }
    assertFalse(next.config[SemanticsProperties.Selected])
    next.click()
    tag(other)
}

internal suspend fun checkFavoriteCommands() {
    val fieldLeft = awaitNode { SemanticsActions.SetText in it.config }.boundsInRoot.left
    awaitNode { "收藏操作" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.click()
    for (label in listOf(
        "导入收藏夹 JSON", "重命名或删除收藏夹", "导出收藏夹 JSON", "同步网络收藏夹",
        "长按拖拽排序", "反转顺序", "刷新当前列表", "点击行为：查看详情",
    )) {
        val command = awaitNode { it.hasText(label) }
        assertTrue(SemanticsActions.OnClick in command.config)
        assertEquals(Role.Button, command.config[SemanticsProperties.Role])
        assertFalse(label, command.config.getOrNull(SemanticsProperties.Selected) == true)
    }
    awaitNode { it.hasText("长按拖拽排序") }.click()
    val done = awaitNode { it.hasText("长按拖拽排序 · 完成") }
    assertEquals(fieldLeft, done.boundsInRoot.left, 1f)
    done.click()
}

internal suspend fun checkFolderSync() {
    fun fields() = nodes().filter { SemanticsActions.SetText in it.config }
    fun edit(index: Int, text: String) {
        assertTrue(fields()[index].config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)))
    }
    suspend fun submit(enabled: Boolean): SemanticsNode {
        val button = awaitNode { it.hasText("同步") }
        assertEquals(enabled, SemanticsProperties.Disabled !in button.config)
        return button
    }

    awaitNode { it.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox }.click()
    val inputs = fields()
    assertEquals(2, inputs.size)
    assertTrue(inputs[1].config[SemanticsActions.RequestFocus].action!!.invoke())
    awaitNode { it.config.getOrNull(SemanticsProperties.Focused) == true && SemanticsActions.SetText in it.config }
    val editor = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
        .single { it is RootForTest && it.onCheckIsTextEditor() }
    val info = EditorInfo()
    assertNotNull(editor.onCreateInputConnection(info))
    assertEquals(InputType.TYPE_CLASS_NUMBER, info.inputType and InputType.TYPE_MASK_CLASS)
    edit(1, "0")
    submit(false)
    edit(1, "201")
    submit(false)
    edit(1, "200")
    submit(true)
    edit(1, "1")
    submit(true).click()
    awaitNode { it.hasText("本地收藏夹已变更或同名收藏夹关联不同，请检查名称") }
    assertEquals("1", fields()[1].config[SemanticsProperties.EditableText].text)
    edit(0, " ")
    submit(false)
    edit(0, "New")
    submit(true).click()
    awaitNode { it.hasText("同步完成，新增 1 本") }
    assertTrue(fields().all { SemanticsProperties.Disabled in it.config })
}

internal suspend fun checkDisplayMode(vm: FavoritesViewModel, large: Boolean = false) {
    suspend fun toggle(description: String) = awaitNode {
        description in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }.click()
    val first = awaitNode { SemanticsActions.OnLongClick in it.config && it.hasText("Folder1") }
    if (large) assertTrue(first.size.height >= 96) else assertTrue(first.size.height in 84..120)
    assertTrue(nodes().any { SemanticsActions.CustomActions in it.config })
    toggle("切换为简洁网格")
    awaitNode { "切换为详细列表" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
    repeat(10) { nodes() }
    val tiles = nodes().filter {
        SemanticsActions.OnLongClick in it.config && it.hasText("Folder1") && !it.boundsInRoot.isEmpty
    }
    assertEquals(tiles.map { it.boundsInRoot }.toString(), 3, tiles.map { it.boundsInRoot.left }.distinct().size)
    val menu = awaitNode { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.endsWith(" 更多操作") }
    }
    assertTrue(menu.size.toString(), menu.size.width >= 48 && menu.size.height >= 48)
    assertTrue(nodes().none { SemanticsActions.CustomActions in it.config })
    assertEquals("brief", vm.state.value.displayMode.key)
    assertTrue(tiles.first().config[SemanticsActions.OnLongClick].action!!.invoke())
    val cancel = awaitNode { it.hasText("取消 (1)") }
    for (label in listOf("移动", "复制", "下载", "删除")) {
        val button = awaitNode { it.hasText(label) && SemanticsActions.OnClick in it.config }
        assertTrue("$label ${button.boundsInRoot}", button.boundsInRoot.width >= 48f)
    }
    cancel.click()
    toggle("切换为详细列表")
    awaitNode { SemanticsActions.CustomActions in it.config }
    assertEquals("detailed", vm.state.value.displayMode.key)
}
