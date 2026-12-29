package com.github.gwx90.revenera.feature.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.designsystem.HomeLogoMark
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalSourceNames
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraCountText
import com.github.gwx90.revenera.core.designsystem.ReVeneraFavoriteIcon
import com.github.gwx90.revenera.core.designsystem.ReVeneraFilterToggle
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraLikeIcon
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuAction
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuOption
import com.github.gwx90.revenera.core.designsystem.ReVeneraReactionPop
import com.github.gwx90.revenera.core.designsystem.ReVeneraSearchField
import com.github.gwx90.revenera.core.designsystem.ReVeneraSourceBadge
import com.github.gwx90.revenera.core.designsystem.ReVeneraSplitButton
import com.github.gwx90.revenera.core.designsystem.ReVeneraSwitch
import com.github.gwx90.revenera.core.designsystem.ReVeneraTagButton
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.SourceShortcut
import java.time.Duration
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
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

internal fun SemanticsNode.cornerRadius(): Float {
    val shape = config[SemanticsProperties.Shape]
    val extent = Size(size.width.toFloat(), size.height.toFloat())
    val outline = shape.createOutline(extent, LayoutDirection.Ltr, Density(1f))
    return (outline as Outline.Rounded).roundRect.topLeftCornerRadius.x
}

internal class RecordingHaptics : ReVeneraHaptics, HapticFeedback {
    val events = mutableListOf<String>()
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { events += "platform" }
    override fun tap() { events += "tap" }
    override fun longPress() { events += "long" }
    override fun select() { events += "select" }
}

// Use the reader's Android test host for real input connections and popup windows.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class ExpressiveControlsTest {
    private val haptics = RecordingHaptics()

    @After fun drainDisposedPopup() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    @Test
    fun switchOwnsOneActionOrDefersToItsWholeRow() {
        var checked by mutableStateOf(false)
        val edits = mutableListOf<Boolean>()
        val update: (Boolean) -> Unit = { edits += it; checked = it }
        withControls({
            Column {
                ReVeneraSwitch(checked, update)
                Row(Modifier.toggleable(checked, role = Role.Switch, onValueChange = update)) {
                    ReVeneraSwitch(checked, null)
                }
                ReVeneraSwitch(checked, update, enabled = false)
            }
        }) {
            fun switches() = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch }
                .sortedBy { it.boundsInRoot.top }
            assertEquals(3, switches().size)
            tap(switches().first().boundsInRoot.center)
            assertTrue(switches().all { it.config[SemanticsProperties.ToggleableState] == ToggleableState.On })
            tap(switches()[1].boundsInRoot.center)
            tap(switches().last().boundsInRoot.center)
            assertEquals(listOf(true, false), edits)
            assertEquals(listOf("select"), haptics.events)
        }
    }

    @Test
    fun commandsTapAndRadioChoicesOnlyVibrateOnChanges() {
        val actions = mutableListOf<String>()
        var enabled by mutableStateOf(true)
        var selected by mutableStateOf("甲")
        var chosen by mutableStateOf(false)
        withControls({
            Column {
                ReVeneraTopBar("测试", onBack = { actions += "返回" })
                ReVeneraListItem(0, 1, onClick = { actions += "设置" }) { Text("设置") }
                ReVeneraSplitButton("添加", { actions += "添加" }, false, { actions += "更多操作" }, enabled = enabled)
                ReVeneraMenuAction("复制", { actions += "复制" }, enabled)
                ReVeneraButtonGroup(listOf("甲", "乙"), selected, { selected = it; actions += it }, { it }, enabled = enabled)
                ReVeneraMenuOption("选项", chosen, { chosen = true; actions += "选项" }, enabled)
            }
        }) {
            fun press(label: String) = tap(nodes().single { node ->
                label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
            }.boundsInRoot.center)
            val commands = listOf("返回", "设置", "添加", "更多操作", "复制")
            commands.forEach(::press)
            assertEquals(commands, actions)
            assertEquals(List(5) { "tap" }, haptics.events)
            haptics.events.clear()
            actions.clear()
            listOf("甲", "乙", "乙", "选项", "选项").forEach(::press)
            enabled = false
            chosen = false
            frames()
            listOf("添加", "更多操作", "复制", "甲", "选项").forEach(::press)
            assertEquals(listOf("乙", "选项", "选项"), actions)
            assertEquals(listOf("select", "select"), haptics.events)
        }
    }

    private fun Controls.capture(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reactionsOnlyBurstOnActivationAndSettleWithoutHaptics() {
        var active by mutableStateOf(true)
        var reduce by mutableStateOf(false)
        withControls({
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides reduce) {
                Row(Modifier.background(Color.White)) {
                    ReVeneraFavoriteIcon(active, Modifier.padding(16.dp), 32.dp)
                    ReVeneraLikeIcon(active, Modifier.padding(16.dp), 32.dp)
                    ReVeneraReactionPop(active, Modifier.padding(24.dp)) {
                        Box(Modifier.size(16.dp).background(Color.Magenta))
                    }
                }
            }
        }) {
            fun render() = capture(192, 64)
            fun sparks(frame: Bitmap, start: Int) = (start + 49..start + 58).any {
                frame.getPixel(it, 32) != Color.White.toArgb()
            }
            val initial = render()
            frames(40)
            assertTrue(initial.sameAs(render()))
            active = false
            frames(4)
            val release = render()
            assertFalse(sparks(release, 0) || sparks(release, 64))
            frames(40)
            val off = render()
            assertFalse(initial.sameAs(off))
            active = true
            frames(4)
            val pop = render()
            assertTrue(sparks(pop, 0) && sparks(pop, 64))
            assertNotEquals(Color.White.toArgb(), pop.getPixel(151, 32))
            frames(40)
            assertTrue(initial.sameAs(render()))
            active = false
            frames(3)
            active = true
            frames(2)
            reduce = true
            frames()
            assertTrue(initial.sameAs(render()))
            active = false
            frames(2)
            assertTrue(off.sameAs(render()))
            assertTrue(haptics.events.isEmpty())
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reactionCounterKeepsOneLabelAndLineDuringRollover() {
        var value by mutableStateOf(9)
        var reduce by mutableStateOf(false)
        withControls({
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides reduce) {
                ReVeneraCountText(value, prefix = "点赞 ")
            }
        }) {
            fun height(): Int {
                val label = nodes().single { SemanticsProperties.Text in it.config }
                assertEquals("点赞 $value", label.config[SemanticsProperties.Text].single().text)
                return label.size.height
            }
            val line = height()
            val nine = capture(120, line)
            value = 10
            frames(4)
            assertEquals(line, height())
            val between = capture(120, line)
            frames(40)
            assertFalse(nine.sameAs(between))
            assertFalse(between.sameAs(capture(120, line)))
            value = 8
            frames(3)
            assertEquals(line, height())
            reduce = true
            value = 9
            frames()
            assertEquals(line, height())
            assertTrue(nine.sameAs(capture(120, line)))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pageFavoriteOverlayIsTransientInterruptibleAndPassesTapsThrough() {
        val events = MutableSharedFlow<PageFavoriteEvent>(extraBufferCapacity = 1)
        var reduce by mutableStateOf(false)
        var taps = 0
        withControls({
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides reduce) {
                Box(Modifier.size(100.dp).background(Color.White), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(100.dp).clickable(null, null) { taps++ })
                    PageFavoriteOverlay(events)
                }
            }
        }) {
            val rest = capture(100, 100)
            assertTrue(events.tryEmit(PageFavoriteEvent(1, true)))
            frames(12)
            val added = capture(100, 100)
            assertFalse(rest.sameAs(added))
            tap(Offset(50f, 50f))
            assertEquals(1, taps)
            assertTrue(events.tryEmit(PageFavoriteEvent(2, false)))
            frames(12)
            val removed = capture(100, 100)
            assertFalse(rest.sameAs(removed))
            assertNotEquals(added.getPixel(50, 50), removed.getPixel(50, 50))
            frames(60)
            assertTrue(rest.sameAs(capture(100, 100)))
            reduce = true
            frames()
            assertEquals(0, events.subscriptionCount.value)
            assertTrue(events.tryEmit(PageFavoriteEvent(3, true)))
            reduce = false
            frames(12)
            assertTrue(rest.sameAs(capture(100, 100)))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sourceFanHasNoBackplateAndSpreadsOnlyWithMotionEnabled() = checkFan(1f)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w412dp-h892dp-port-420dpi")
    fun sourceFanAlignsWithLogoAt420Dpi() = checkFan(2.625f)

    private fun checkFan(density: Float) {
        val colors = lightColorScheme()
        var reduce by mutableStateOf(false)
        withControls({
            CompositionLocalProvider(LocalDensity provides Density(density), LocalReduceMotion provides reduce) {
                MaterialTheme(colorScheme = colors) {
                    Column {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HomeLogoMark()
                            Text("ReVenera")
                        }
                        SourceShortcut(listOf("示例"), 0, {})
                    }
                }
            }
        }) {
            val button = nodes().single { SemanticsActions.OnClick in it.config }.boundsInRoot
            val all = root.semanticsOwner.getAllSemanticsNodes(false)
            val logo = all.single { "ReVenera" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            fun titleStart(label: String) = all.single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label
            }.boundsInRoot.left
            assertEquals(62f * density, button.height, .5f)
            assertEquals(56f * density, titleStart("漫画源") - button.left, 0f)
            assertEquals(titleStart("ReVenera"), titleStart("漫画源"), 0f)
            val axis = logo.boundsInRoot.center.x - button.left
            assertEquals(24f * density, axis, 0f)
            val width = (56 * density).toInt()
            val height = button.height.toInt()
            fun fan(): IntArray {
                Snapshot.sendApplyNotifications()
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image).apply { translate(-button.left, -button.top) })
                return IntArray(width * height).also { image.getPixels(it, 0, width, 0, 0, width, height) }
            }
            val rest = fan()
            assertFalse("Sunny backplate", colors.tertiaryContainer.toArgb() in rest)
            for (ink in listOf(colors.secondaryContainer, colors.primary, colors.tertiary, colors.surfaceContainerLow)) {
                assertTrue("Missing cover or outline: $ink", ink.toArgb() in rest)
            }
            assertEquals("Lightning", colors.onTertiary.toArgb(), rest[(30 * density).toInt() * width + (29 * density).toInt()])

            // Sample at DOWN, before the ripple tints the book covers.
            fun span(pixels: IntArray): Int {
                val left = pixels.indices.filter { pixels[it] == colors.secondaryContainer.toArgb() }.minOf { it % width }
                val right = pixels.indices.filter { pixels[it] == colors.tertiary.toArgb() }.maxOf { it % width } + 1
                assertEquals(axis, (left + right) / 2f, 1f)
                assertTrue(left > 4 * density && right < 44 * density)
                return right - left
            }
            val resting = span(rest)
            tap(button.center, hold = 0) { assertTrue(span(fan()) > resting) }
            frames(40)
            assertArrayEquals(rest, fan())
            reduce = true
            frames()
            tap(button.center, hold = 0) { assertArrayEquals(rest, fan()) }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sourceBadgeStaysPillShapedWithAnEllipsizedSourceName() {
        var names by mutableStateOf(emptyMap<String, String>())
        withControls({
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalSourceNames provides names) {
                ReVeneraSourceBadge("demo", Modifier.width(64.dp))
            }
        }) {
            fun label() = nodes().single { SemanticsProperties.Text in it.config }.config[SemanticsProperties.Text].single().text
            assertEquals("demo", label())
            names = mapOf("demo" to "示例来源名称超出单行")
            frames()
            assertEquals(names["demo"], label())
            val badge = nodes().single { SemanticsProperties.Shape in it.config }
            assertTrue(badge.size.height >= 20)
            assertEquals(badge.size.height / 2f, badge.cornerRadius(), .5f)
            val text = nodes().single { SemanticsActions.GetTextLayoutResult in it.config }
            val layout = mutableListOf<TextLayoutResult>()
            assertTrue(text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout))
            assertTrue(layout.single().isLineEllipsized(0))
            assertEquals(52, layout.single().size.width)
            names = emptyMap()
            frames()
            assertEquals("demo", label())
        }
    }

    @Test fun searchSubmitsOnceAndClears() = checkSearch("清空输入", submit = true)
    @Test fun liveFilterUsesItsClearLabelAndDismissesIme() = checkSearch("清空搜索", submit = false)

    private fun checkSearch(clear: String, submit: Boolean) {
        var query by mutableStateOf("")
        val submitted = mutableListOf<String>()
        val edits = mutableListOf<String>()
        val edit: (String) -> Unit = { edits += it; query = it }
        withControls({
            Column {
                ReVeneraTopBar("目录", onBack = {})
                if (submit) ReVeneraSearchField(query, edit, "搜索漫画", onSearch = { submitted += query })
                else ReVeneraSearchField(query, edit, "搜索源", clearDescription = clear)
            }
        }) {
            assertFalse(field().config[SemanticsProperties.Focused])
            tap(field().boundsInRoot.center)
            assertTrue(field().config[SemanticsProperties.Focused])
            val info = EditorInfo()
            val connection = checkNotNull(view.onCreateInputConnection(info))
            assertEquals(EditorInfo.IME_ACTION_SEARCH, info.imeOptions and EditorInfo.IME_MASK_ACTION)
            frames(10) // A collapsed SearchBar clears touch focus asynchronously after 100ms.
            assertTrue(field().config[SemanticsProperties.Focused])
            assertTrue(connection.commitText("云海", 1))
            frames()
            assertEquals("云海", query)
            assertTrue(submitted.isEmpty())
            assertTrue(haptics.events.isEmpty())
            assertTrue(connection.commitText("集", 1))
            // Do not wait for recomposition between the final keystroke and Search.
            assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_SEARCH))
            frames()
            assertEquals("云海集", query)
            assertEquals(if (submit) listOf("云海集") else emptyList(), submitted)
            assertEquals(if (submit) listOf("tap") else emptyList(), haptics.events)
            haptics.events.clear()
            if (!submit) {
                root.measureAndLayoutForTest()
                assertFalse(field().config[SemanticsProperties.Focused])
            }
            tap(nodes().single { clear in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.boundsInRoot.center)
            assertEquals("", query)
            assertEquals("", field().config[SemanticsProperties.EditableText].text)
            assertFalse(nodes().any { clear in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
            query = "外部回填"
            frames(12)
            assertEquals(query, field().config[SemanticsProperties.EditableText].text)
            assertEquals(listOf("云海", "云海集", ""), edits)
            assertEquals(listOf("tap"), haptics.events)
        }
    }

    @Test
    fun tonalFieldKeepsInputConnectionPasswordErrorsAndMultilineCode() {
        var draft by mutableStateOf("")
        var code by mutableStateOf(false)
        var submitted = 0
        withControls({
            if (code) {
                ReVeneraTextField(
                    draft, { draft = it }, minLines = 5, maxLines = 16,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            } else {
                ReVeneraTextField(
                    draft, { draft = it }, label = { Text("密码") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), isError = draft.isNotEmpty(),
                    supportingText = { if (draft.isNotEmpty()) Text("请重试") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitted++ }),
                )
            }
        }) {
            val height = field().boundsInRoot.height
            tap(field().boundsInRoot.center)
            assertTrue(field().config[SemanticsProperties.Focused])
            val info = EditorInfo()
            val connection = checkNotNull(view.onCreateInputConnection(info))
            assertEquals(EditorInfo.IME_ACTION_DONE, info.imeOptions and EditorInfo.IME_MASK_ACTION)
            assertTrue(connection.commitText("abc", 1))
            frames()
            assertEquals("abc", draft)
            assertTrue(SemanticsProperties.Password in field().config)
            assertTrue(SemanticsProperties.Error in field().config)
            assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_DONE))
            assertEquals(1, submitted)
            draft = "x\ny"
            code = true
            frames()
            val layouts = mutableListOf<TextLayoutResult>()
            field().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            assertEquals(FontFamily.Monospace, layouts.single().layoutInput.style.fontFamily)
            assertEquals(2, layouts.single().lineCount)
            assertTrue(field().boundsInRoot.height > height)
            assertFalse(SemanticsProperties.Password in field().config)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun extraSmallControlsAccommodateLargeLabelsAndLeaveSeparateTouchTargets() {
        withControls({
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Column {
                    ReVeneraTagButton("分类", {})
                    ReVeneraTagButton("标签", {}, onLongClick = {})
                    ReVeneraFilterToggle(true, {}, "筛选")
                }
            }
        }) {
            val labels = root.semanticsOwner.getAllSemanticsNodes(false).filter { SemanticsProperties.Text in it.config }
            assertEquals(3, labels.size)
            for (label in labels) {
                val layouts = mutableListOf<TextLayoutResult>()
                label.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                val result = layouts.single()
                // A wrapping container can be narrower than the paragraph's constraints.
                // Verify the rendered glyphs and the actual last visible character.
                assertFalse(result.didOverflowHeight)
                assertFalse(result.isLineEllipsized(0))
                assertEquals(result.layoutInput.text.length, result.getLineEnd(0, visibleEnd = true))
                assertTrue(result.getLineRight(0) <= label.boundsInRoot.width + 1f)
            }
            assertTrue(labels.sortedBy { it.boundsInRoot.top }.zipWithNext().all { (a, b) ->
                b.boundsInRoot.center.y - a.boundsInRoot.center.y >= 48f
            })
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun dropdownLabelsFitScrollingRowsAndReserveTheArrowInNarrowColumns() = checkTagLayout(null)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun longPressLabelsFitScrollingRowsAndReserveTheArrowInNarrowColumns() = checkTagLayout {}

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private fun checkTagLayout(longClick: (() -> Unit)?) {
        @Composable
        fun tag(label: String) {
            ReVeneraTagButton(label, {}, onLongClick = longClick) {
                Icon(Icons.Filled.KeyboardArrowDown, "展开$label", Modifier.size(ButtonDefaults.ExtraSmallIconSize))
            }
        }
        withControls({
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Column {
                    LazyRow { item { tag("收藏时间") } }
                    Row(Modifier.horizontalScroll(rememberScrollState())) { tag("作品类型") }
                    Box(Modifier.width(72.dp)) { tag("窄列选项") }
                }
            }
        }) {
            val children = root.semanticsOwner.getAllSemanticsNodes(false)
            for (label in listOf("收藏时间", "作品类型", "窄列选项")) {
                val text = children.single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label
                }
                val arrow = children.single {
                    "展开$label" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                }.boundsInRoot
                val layouts = mutableListOf<TextLayoutResult>()
                text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                val result = layouts.single()
                assertTrue(label, arrow.width > 0 && text.boundsInRoot.right <= arrow.left)
                if (label == "窄列选项") {
                    assertTrue(arrow.right <= 72f)
                    assertTrue(result.isLineEllipsized(0))
                } else {
                    assertEquals("$label width=${result.size.width}", label.length, result.getLineEnd(0, visibleEnd = true))
                    assertFalse(label, result.didOverflowWidth)
                    assertFalse(label, result.didOverflowHeight)
                    assertFalse(label, result.isLineEllipsized(0))
                    assertTrue(label, result.getLineRight(0) <= text.boundsInRoot.width + 1f)
                }
            }
        }
    }

    @Test
    fun tagGesturesAndFilterSelectionHaveOneActionAndOneHapticEach() {
        val events = haptics.events
        var checked by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        withControls({
            CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                Column {
                    ReVeneraTagButton("动作", { events += "open" }, onLongClick = { events += "copy" }, enabled = enabled)
                    ReVeneraTagButton("章节", { events += "read" }, emphasized = true, italic = true)
                    ReVeneraFilterToggle(checked, { events += "change"; checked = it }, "筛选", enabled = enabled)
                }
            }
        }) {
            fun item(label: String) = nodes().single { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
            }
            assertTrue(SemanticsActions.OnLongClick in item("动作").config)
            assertFalse(SemanticsActions.OnLongClick in item("章节").config)
            val normal = item("动作").parent!!.cornerRadius()
            tap(item("动作").boundsInRoot.center)
            tap(item("动作").boundsInRoot.center, hold = 50) {
                assertTrue(item("动作").parent!!.cornerRadius() < normal)
            }
            tap(item("章节").boundsInRoot.center)
            assertEquals(listOf("tap", "open", "long", "copy", "tap", "read"), events)
            events.clear()
            val unchecked = item("筛选").cornerRadius()
            tap(item("筛选").boundsInRoot.center)
            frames(32)
            assertEquals(ToggleableState.On, item("筛选").config[SemanticsProperties.ToggleableState])
            assertTrue(item("筛选").cornerRadius() < unchecked)
            enabled = false
            frames()
            tap(item("动作").boundsInRoot.center)
            tap(item("筛选").boundsInRoot.center)
            assertEquals(listOf("select", "change"), events)
        }
    }

    private fun withControls(content: @Composable () -> Unit, test: Controls.() -> Unit) {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            // Use the same looper clock for long-press timeouts and synthetic touch events.
            val scope = host.get().lifecycleScope
            val recomposer = Recomposer(scope.coroutineContext)
            scope.launch(AndroidUiDispatcher.Main) { recomposer.runRecomposeAndApplyChanges() }
            host.get().setContent(recomposer) {
                ReVeneraTheme {
                    CompositionLocalProvider(LocalReVeneraHaptics provides haptics) { content() }
                }
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
            with(Controls(host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single())) {
                frames()
                test()
            }
        }
    }

    private class Controls(val root: RootForTest) {
        val view = root as View
        fun frames(count: Int = 5) {
            repeat(count) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            }
            root.measureAndLayoutForTest()
        }
        fun nodes() = root.semanticsOwner.getAllSemanticsNodes(true)
        fun field() = nodes().single { SemanticsActions.SetText in it.config }
        fun tap(at: Offset, hold: Int = 5, during: () -> Unit = {}) {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(view.dispatchTouchEvent(event))
                event.recycle()
                frames(if (action == MotionEvent.ACTION_DOWN) hold else 5)
                if (action == MotionEvent.ACTION_DOWN) during()
            }
        }
    }

    @Test fun followIntervalsScrollToLastAndBack() = checkMenu(24)
    @Test fun downloadConcurrencyScrollsToLastAndBack() = checkMenu(16)
    @Test fun shortMenuWrapsItsItems() = checkMenu(2)

    private fun checkMenu(count: Int) {
        ShadowChoreographer.setPaused(true)
        var expanded by mutableStateOf(false)
        val choices = mutableListOf<Int>()
        lateinit var popup: View
        val main = shadowOf(Looper.getMainLooper())
        fun settle() {
            repeat(40) {
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(16))
            }
        }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                ReVeneraTheme {
                    Box {
                        Text("选择")
                        ReVeneraMenu(expanded, { expanded = false }) {
                            popup = LocalView.current
                            for (n in 1..count) ReVeneraMenuAction(text = "$n", enabled = n != 2 || count == 2, onClick = {
                                choices += n
                                expanded = false
                            })
                        }
                    }
                }
            }
            settle()
            expanded = true
            settle()
            fun nodes() = (popup as RootForTest).semanticsOwner.getAllSemanticsNodes(true)
            fun command(n: Int) = nodes().single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == n.toString()
            }
            fun item(n: Int) = command(n).boundsInRoot
            fun gesture(from: Offset, to: Offset = from, checkPress: Boolean = false) {
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, point: Offset) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    popup.dispatchTouchEvent(event)
                    event.recycle()
                    main.idleFor(Duration.ofMillis(16))
                }
                val initial = if (checkPress) command(count).cornerRadius() else null
                send(MotionEvent.ACTION_DOWN, from)
                if (initial != null) {
                    settle()
                    assertNotEquals(initial, command(count).cornerRadius(), .01f)
                }
                if (to != from) repeat(8) { send(MotionEvent.ACTION_MOVE, from + (to - from) * ((it + 1) / 8f)) }
                send(MotionEvent.ACTION_UP, to)
                settle()
            }
            val itemHeight = item(1).height
            fun scrollTo(n: Int) {
                val top = Offset(popup.width * .5f, popup.height * .2f)
                val bottom = top.copy(y = popup.height * .8f)
                repeat(5) {
                    if (item(n).height == itemHeight) return
                    if (n == 1) gesture(top, bottom) else gesture(bottom, top)
                }
                assertEquals("第 $n 项未完整显示，弹窗高度 ${popup.height}", itemHeight, item(n).height, 0f)
            }
            assertTrue(itemHeight > 0f)
            // M3 surfaces expose Selected=false even for commands. Verify the actual accessibility role.
            val actions = nodes().filter { SemanticsActions.OnClick in it.config }
            assertEquals(count, actions.size)
            for (action in actions) {
                assertEquals(Role.Button, action.config[SemanticsProperties.Role])
                assertTrue(action.config.getOrNull(SemanticsProperties.Selected) != true)
                assertFalse(SemanticsProperties.ToggleableState in action.config)
            }
            if (count > 2) {
                gesture(item(2).center)
                assertTrue(choices.isEmpty())
                assertTrue(expanded)
            }
            if (count == 2) {
                assertTrue(popup.height <= 2 * item(1).height + 32)
                assertFalse(nodes().any {
                    (it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f
                })
            } else {
                assertTrue(item(count).isEmpty)
                scrollTo(count)
            }
            gesture(item(count).center, checkPress = count == 2)
            assertEquals(listOf(count), choices)
            assertFalse(expanded)
            expanded = true
            settle()
            assertFalse(item(count).isEmpty)
            scrollTo(1)
            gesture(item(1).center)
            assertEquals(listOf(count, 1), choices)
        }
    }
}
