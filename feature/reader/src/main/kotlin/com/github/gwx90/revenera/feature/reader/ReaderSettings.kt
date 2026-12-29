@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppSettingsKeys as K
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.DEFAULT_CUSTOM_IMAGE_PROCESSING
import com.github.gwx90.revenera.core.datastore.ReaderConfigResolver
import com.github.gwx90.revenera.core.designsystem.ExpressiveSlider
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuOption
import com.github.gwx90.revenera.core.designsystem.ReVeneraSwitch
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.steppedSliderState
import com.github.gwx90.revenera.core.model.LongPressZoomPosition
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import com.github.gwx90.revenera.core.model.ReaderMode
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal fun AppSettings.localProcessing(enabled: Boolean, script: String = customImageProcessing) = copy(
    enableCustomImageProcessing = enabled,
    customImageProcessing = script,
    disableSyncFields = (customSyncExcludedKeys + K.ENABLE_CUSTOM_IMAGE_PROCESSING).joinToString(","),
)

// A null value restores inheritance. Only edit the selected layer in the latest DataStore snapshot.
internal fun AppSettings.editReaderOverride(comicKey: String?, name: String, value: JsonPrimitive?): AppSettings {
    require(name != K.CUSTOM_IMAGE_PROCESSING && name != K.ENABLE_CUSTOM_IMAGE_PROCESSING)
    val layers = if (comicKey == null) deviceSpecificSettings else comicSpecificSettings
    val id = comicKey ?: deviceId
    val layer = layers[id]?.toMutableMap() ?: return this
    if (value == null) layer.remove(name) else layer[name] = value
    if (name == K.SHOW_CHAPTER_COMMENTS && value?.booleanOrNull == false) {
        layer[K.SHOW_CHAPTER_COMMENTS_AT_END] = JsonPrimitive(false)
    }
    val updated = layers + (id to layer)
    return if (comicKey == null) copy(deviceSpecificSettings = updated) else copy(comicSpecificSettings = updated)
}

@Composable
internal fun ReaderSettings(store: AppSettingsStore, comicId: String, sourceKey: String, close: () -> Unit) {
    val snapshot by store.settings.collectAsStateWithLifecycle(initialValue = null)
    val resolver = remember { ReaderConfigResolver() }
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    fun save(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
                failed = false
            } catch (_: IOException) {
                failed = true
            }
        }
    }

    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("阅读设置", Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
            TextButton(shapes = ButtonDefaults.shapes(), onClick = readerTap(close)) { Text("关闭") }
        }
        if (failed) Text("设置保存失败，请重试", color = MaterialTheme.colorScheme.error)
        val s = snapshot ?: return@Column
        val comicKey = resolver.comicKey(comicId, sourceKey)
        val comic = resolver.hasComicOverrides(s, comicId, sourceKey)
        val device = resolver.hasDeviceOverrides(s)
        val layer = when {
            comic -> comicKey?.let { s.comicSpecificSettings[it] }
            device -> s.deviceSpecificSettings[s.deviceId]
            else -> null
        }
        val target = when {
            comic -> "本漫画"
            device -> "此设备"
            else -> "全局"
        }
        Text("正在修改 · $target", Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmallEmphasized)
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (comicKey != null) {
                Toggle("本漫画专用设置", comic, index = 0, count = 2) {
                    save { store.setEnabledComicSpecificSettings(comicId, sourceKey, it) }
                }
            }
            val scopeCount = if (comicKey == null) 1 else 2
            Toggle("此设备专用设置", device, index = scopeCount - 1, count = scopeCount) {
                save { store.setEnabledDeviceSpecificSettings(it) }
            }
            if (layer != null) {
                Text("未单独设置的项目按本漫画、此设备、全局的顺序继承。关闭开关可保留设置。", style = MaterialTheme.typography.bodySmall)
                TextButton(shapes = ButtonDefaults.shapes(), onClick = readerTap {
                    save {
                        if (comic) store.resetComicReaderSettings(comicId, sourceKey)
                        else store.resetDeviceReaderSettings()
                    }
                }) { Text("清除${target}专用设置") }
            }
            key(comicKey, target) {
                ReaderOptions(
                    resolver.readerConfig(s, comicId, sourceKey),
                    layer?.keys.orEmpty(),
                    inherit = { name ->
                        save { store.update { it.editReaderOverride(if (comic) comicKey else null, name, null) } }
                    },
                    write = { name, value, global ->
                        save {
                            if (layer == null) store.update(global)
                            else store.update { it.editReaderOverride(if (comic) comicKey else null, name, value) }
                        }
                    },
                )
            }
            GroupTitle("图片处理")
            Toggle("自定义图片处理（仅本机）", s.enableCustomImageProcessing, index = 0, count = 2) { enabled ->
                save { store.update { it.localProcessing(enabled) } }
            }
            var editing by remember { mutableStateOf(false) }
            ReVeneraListItem(1, 2, onClick = { editing = true }) { Text("编辑图片处理脚本") }
            if (editing) {
                var draft by remember { mutableStateOf(s.customImageProcessing) }
                AlertDialog(
                    onDismissRequest = { editing = false },
                    title = { Text("图片处理 · JavaScript") },
                    text = {
                        ReVeneraTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            minLines = 5,
                            maxLines = 16,
                            isError = failed,
                            supportingText = { if (failed) Text("保存失败，请重试") },
                        )
                    },
                    confirmButton = {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = readerTap {
                            val script = draft
                            save {
                                store.update { it.localProcessing(it.enableCustomImageProcessing, script) }
                                editing = false
                            }
                        }) { Text("保存") }
                    },
                    dismissButton = {
                        Row {
                            TextButton(
                                shapes = ButtonDefaults.shapes(),
                                onClick = readerTap { draft = DEFAULT_CUSTOM_IMAGE_PROCESSING },
                            ) { Text("恢复默认") }
                            TextButton(
                                shapes = ButtonDefaults.shapes(),
                                onClick = readerTap { editing = false },
                            ) { Text("取消") }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, index: Int, count: Int, change: (Boolean) -> Unit) {
    ReVeneraListItem(index, count, trailing = { ReVeneraSwitch(checked = value, onCheckedChange = change) }) {
        Text(label)
    }
}

@Composable
private fun GroupTitle(title: String) {
    Text(title, Modifier.padding(start = 12.dp, top = 18.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
}

// Conditional rows change both the number of segments and the position of the outer corners.
private typealias Options = MutableList<Pair<String, @Composable () -> Unit>>

@Composable
private fun OptionGroup(title: String, build: Options.() -> Unit) {
    GroupTitle(title)
    val rows = buildList(build)
    rows.forEachIndexed { index, (name, content) ->
        key(name) { ReVeneraListItem(index, rows.size, content = content) }
    }
}

@Composable
private fun ReaderOptions(
    c: ReaderConfig,
    overrides: Set<String>,
    inherit: (String) -> Unit,
    write: (String, JsonPrimitive, (AppSettings) -> AppSettings) -> Unit,
) {
    @Composable
    fun Label(name: String, label: String, modifier: Modifier) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            if (name in overrides) TextButton(
                shapes = ButtonDefaults.shapes(),
                onClick = readerTap { inherit(name) },
            ) { Text("继承") }
        }
    }

    fun Options.option(name: String, content: @Composable () -> Unit) {
        add(name to content)
    }

    fun Options.flag(name: String, label: String, checked: Boolean, update: AppSettings.(Boolean) -> AppSettings) =
        option(name) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(name, label, Modifier.weight(1f))
                ReVeneraSwitch(checked = checked, onCheckedChange = { value ->
                    write(name, JsonPrimitive(value)) { it.update(value) }
                })
            }
        }

    fun Options.choice(
        name: String, label: String, selected: String, values: Map<String, String>,
        update: AppSettings.(String) -> AppSettings,
    ) = option(name) {
        val select = { value: String -> write(name, JsonPrimitive(value)) { it.update(value) } }
        Column {
            Label(name, label, Modifier.fillMaxWidth())
            if (values.size <= 3) {
                ReVeneraButtonGroup(values.keys.toList(), selected, select, values::getValue)
            } else {
                var expanded by remember { mutableStateOf(false) }
                TextButton(
                    shapes = ButtonDefaults.shapes(),
                    onClick = readerTap { expanded = true },
                ) { Text(values.getValue(selected)) }
                ReVeneraMenu(expanded, { expanded = false }) {
                    values.forEach { (value, title) ->
                        ReVeneraMenuOption(title, value == selected, { expanded = false; select(value) })
                    }
                }
            }
        }
    }

    fun Options.number(
        name: String, label: String, value: Int, range: IntRange,
        update: AppSettings.(Int) -> AppSettings,
    ) = option(name) {
        val slider = remember(value, range) { steppedSliderState(value, range) }
        val speed = name == K.READER_SCROLL_SPEED
        val n = slider.value.roundToInt()
        Column {
            Label(name, "$label  " + if (speed) "${n / 10f}×" else n.toString(), Modifier.fillMaxWidth())
            ExpressiveSlider(slider, label) { next ->
                write(name, if (speed) JsonPrimitive(next / 10f) else JsonPrimitive(next)) { it.update(next) }
            }
        }
    }

    OptionGroup("阅读与翻页") {
        choice(K.READER_MODE, "阅读模式", c.mode.key, mapOf(
            "galleryLeftToRight" to "分页 · 从左到右",
            "galleryRightToLeft" to "分页 · 从右到左",
            "galleryTopToBottom" to "分页 · 从上到下",
            "continuousLeftToRight" to "连续 · 从左到右",
            "continuousRightToLeft" to "连续 · 从右到左",
            "continuousTopToBottom" to "连续 · 从上到下",
        )) { copy(readerMode = ReaderMode.fromKey(it)) }
        if (c.mode.isGallery) {
            number(K.READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT, "竖屏每屏张数", c.portrait, 1..5) {
                copy(readerScreenPicNumberForPortrait = it)
            }
            number(K.READER_SCREEN_PIC_NUMBER_FOR_LANDSCAPE, "横屏每屏张数", c.landscape, 1..5) {
                copy(readerScreenPicNumberForLandscape = it)
            }
            if (c.portrait > 1 || c.landscape > 1) {
                flag(K.SHOW_SINGLE_IMAGE_ON_FIRST_PAGE, "首页单图", c.singleFirst) { copy(showSingleImageOnFirstPage = it) }
            }
        } else {
            number(K.READER_SCROLL_SPEED, "滚轮速度", (c.scrollSpeed * 10).roundToInt(), 5..30) {
                copy(readerScrollSpeed = it / 10f)
            }
        }
        flag(K.ENABLE_TAP_TO_TURN_PAGES, "点击翻页", c.tap) { copy(enableTapToTurnPages = it) }
        flag(K.REVERSE_TAP_TO_TURN_PAGES, "反向点击翻页", c.reverse) { copy(reverseTapToTurnPages = it) }
        flag(K.ENABLE_PAGE_ANIMATION, "翻页动画", c.animate) { copy(enablePageAnimation = it) }
        flag(K.ENABLE_TURN_PAGE_BY_VOLUME_KEY, "音量键翻页", c.volume) { copy(enableTurnPageByVolumeKey = it) }
        number(K.AUTO_PAGE_TURNING_INTERVAL, "自动翻页间隔（秒）", c.seconds, 1..20) { copy(autoPageTurningInterval = it) }
        number(K.PRELOAD_IMAGE_COUNT, "预加载张数", c.preload, 1..16) { copy(preloadImageCount = it) }
    }
    OptionGroup("手势与缩放") {
        flag(K.ENABLE_DOUBLE_TAP_TO_ZOOM, "双击缩放", c.doubleTap) { copy(enableDoubleTapToZoom = it) }
        flag(K.ENABLE_LONG_PRESS_TO_ZOOM, "长按缩放", c.longPress) { copy(enableLongPressToZoom = it) }
        if (c.longPress) {
            choice(K.LONG_PRESS_ZOOM_POSITION, "长按缩放位置", if (c.zoomCenter) "center" else "press",
                mapOf("press" to "按压位置", "center" to "屏幕中心")) { copy(longPressZoomPosition = LongPressZoomPosition.fromKey(it)) }
        }
        flag(K.LIMIT_IMAGE_WIDTH, "纵向连续时限制图片宽度", c.limitWidth) { copy(limitImageWidth = it) }
        choice(K.QUICK_COLLECT_IMAGE, "快速收藏图片", c.quickCollect.key,
            mapOf("No" to "关闭", "DoubleTap" to "双击", "Swipe" to "滑动")) { copy(quickCollectImage = QuickCollectImageMode.fromKey(it)) }
    }
    OptionGroup("界面与评论") {
        flag(K.ENABLE_CLOCK_AND_BATTERY_INFO_IN_READER, "时间与电量", c.clock) { copy(enableClockAndBatteryInfoInReader = it) }
        flag(K.SHOW_PAGE_NUMBER_IN_READER, "显示页码", c.pageNumber) { copy(showPageNumberInReader = it) }
        flag(K.SHOW_SYSTEM_STATUS_BAR, "系统状态栏", c.statusBar) { copy(showSystemStatusBar = it) }
        flag(K.SHOW_CHAPTER_COMMENTS, "章节评论", c.comments) {
            copy(showChapterComments = it, showChapterCommentsAtEnd = it && showChapterCommentsAtEnd)
        }
        if (c.comments && c.mode.isGallery && c.mode != ReaderMode.GALLERY_TOP_TO_BOTTOM) {
            flag(K.SHOW_CHAPTER_COMMENTS_AT_END, "章末显示评论", c.commentsAtEnd) { copy(showChapterCommentsAtEnd = it) }
        }
    }
}
