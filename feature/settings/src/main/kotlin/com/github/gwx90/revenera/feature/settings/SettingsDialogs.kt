@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.ExpressiveSlider
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.manualColorScheme
import com.github.gwx90.revenera.core.designsystem.steppedSliderState
import com.github.gwx90.revenera.core.model.ThemeColorKey
import com.github.gwx90.revenera.core.storage.SyncAction
import kotlin.math.roundToInt
import kotlinx.serialization.json.*

@Composable
internal fun FieldDialog(
    key: String, value: JsonElement, sources: SourceOptions, vm: SettingsViewModel,
    close: () -> Unit, save: (JsonElement) -> Unit,
) {
    val folders by vm.folders.collectAsStateWithLifecycle()
    val choices = when (key) {
        "quickFavorite", "followUpdatesFolder" -> folders.associateWith { it }
        "defaultSearchTarget" -> mapOf("_aggregated_" to "聚合搜索") + sources.names
        else -> options[key]
    }
    when {
        choices != null -> ChoiceSheet(key, value, choices, close, save)
        key in setOf("explore_pages", "categories", "favorites", "searchSources", "disableSyncFields") ->
            OrderedSelection(key, value, sources, close, save)
        key == "dailyRecommendations" -> DailyDialog(value.jsonObject, sources.names, close, save)
        else -> TextEditor(key, value, close, save)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceSheet(
    key: String, value: JsonElement, choices: Map<String, String>, close: () -> Unit, save: (JsonElement) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val ids = if (key in options) choices.keys.toList() else listOf(null) + choices.keys
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    ModalBottomSheet(onDismissRequest = close) {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(fieldLabels.getValue(key), Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("取消") }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp)) {
            itemsIndexed(ids, key = { _, id -> id ?: false }) { index, id ->
                val choice = id?.let(::JsonPrimitive) ?: JsonNull
                val selected = choice == value
                val showPalette = (key == "color" || key == "manualColor") && id in palette
                ReVeneraListItem(
                    index, ids.size, selected = selected, onClick = { save(choice) },
                    leading = { RadioButton(selected, onClick = null) },
                    trailing = if (!showPalette) null else {
                        {
                            val colors = manualColorScheme(ThemeColorKey.fromKey(id), dark)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (tone in listOf(colors.primary, colors.secondary, colors.tertiary)) {
                                    Box(Modifier.size(22.dp).background(tone, CircleShape))
                                }
                            }
                        }
                    },
                ) { Text(choices[id] ?: "不指定") }
            }
        }
    }
}

@Composable
private fun OrderedSelection(
    key: String, value: JsonElement, sources: SourceOptions, close: () -> Unit, save: (JsonElement) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val entries = when (key) {
        "explore_pages" -> sources.pages
        "disableSyncFields" -> syncChoices
        else -> sources.names
    }
    val ordered = key in listOf("explore_pages", "categories", "favorites")
    // A null draft follows the first page of each source, including sources loaded later.
    var draft by remember(key, value) {
        mutableStateOf<List<String>?>(when (value) {
            JsonNull -> emptyList()
            is JsonArray -> if (key == "explore_pages" && value.isEmpty()) null
                else value.map { it.jsonPrimitive.content }.filter { it != "#none" }.distinct()
            else -> value.jsonPrimitive.content.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        })
    }
    val selected = draft ?: entries.keys.distinctBy { it.substringBeforeLast('#') }
    AlertDialog(onDismissRequest = close, title = { Text(fieldLabels.getValue(key)) },
        text = {
            LazyColumn {
                if (key != "disableSyncFields") item {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); save(selectedIds(key, emptyList(), true)) }) {
                        Text(if (key == "searchSources") "默认使用全部漫画源" else "恢复默认顺序")
                    }
                }
                if (key == "explore_pages") item {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); save(selectedIds(key, emptyList(), false)) }) { Text("清空发现页") }
                }
                if (entries.isEmpty()) item { Text("尚无可用漫画源，可先到漫画源管理中安装。") }
                val ids = selected + (entries.keys - selected.toSet())
                itemsIndexed(ids, key = { _, id -> id }) { position, id ->
                    val index = selected.indexOf(id)
                    ReVeneraListItem(
                        position, ids.size, selected = index >= 0,
                        onClick = { draft = if (index == -1) selected + id else selected - id },
                        leading = { Checkbox(index >= 0, null) },
                        trailing = if (!ordered || index <= 0) null else {
                            {
                                TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                                    haptics.select()
                                    draft = selected.toMutableList().apply { add(index - 1, removeAt(index)) }
                                }) { Text("上移") }
                            }
                        },
                    ) { Text(entries[id] ?: id) }
                }
            }
        },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
            haptics.tap()
            save(selectedIds(key, draft.orEmpty(), useDefault = draft == null))
        }) { Text("保存") } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("取消") } })
}

@Composable
private fun DailyDialog(value: JsonObject, sources: Map<String, String>, close: () -> Unit, save: (JsonElement) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    var enabled by remember { mutableStateOf(value["enabled"]?.jsonPrimitive?.booleanOrNull ?: true) }
    var selected by remember { mutableStateOf(value["sources"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }) }
    var tags by remember { mutableStateOf(value["tags"]?.jsonArray.orEmpty().joinToString("\n") { it.jsonPrimitive.content }) }
    AlertDialog(onDismissRequest = close, title = { Text("每日推荐") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ToggleRow("启用每日推荐", enabled) { enabled = it }
                TextButton(shapes = ButtonDefaults.shapes(), enabled = selected.isNotEmpty(), onClick = {
                    haptics.tap()
                    selected = emptyList()
                }) { Text("使用全部漫画源") }
                sources.entries.forEachIndexed { index, (id, label) ->
                    ToggleRow(label, id in selected, index = index, count = sources.size) {
                        selected = if (it) selected + id else selected - id
                    }
                }
                ReVeneraTextField(value = tags, onValueChange = { tags = it }, label = { Text("推荐标签，每行一条") })
            }
        },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
            haptics.tap()
            save(buildJsonObject {
                put("enabled", enabled)
                put("sources", JsonArray(selected.map(::JsonPrimitive)))
                put("tags", JsonArray(tags.linesList().map(::JsonPrimitive)))
            })
        }) { Text("保存") } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("取消") } })
}

@Composable
private fun TextEditor(key: String, field: JsonElement, close: () -> Unit, save: (JsonElement) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    var text by remember { mutableStateOf(when (field) {
        is JsonObject -> field.entries.joinToString("\n") { "${it.key}=${it.value.jsonPrimitive.content}" }
        is JsonArray -> field.joinToString("\n") { it.jsonPrimitive.content }
        is JsonPrimitive -> field.content
    }) }
    val hint = when (key) {
        "proxy" -> "system 跟随系统，direct 直连，或输入主机:端口"
        "dnsOverrides" -> "每行一条，格式为域名=IP"
        "customImageProcessing" -> "仅使用可信脚本，脚本只保存在本机"
        "blockedWords", "blockedCommentWords" -> "每行一个屏蔽词"
        "readerScrollSpeed" -> "0.5–3.0"
        "comicTileScale" -> "0.5–1.5"
        else -> limits[key]?.let { "${it.first}–${it.last}" }.orEmpty()
    }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text(fieldLabels.getValue(key)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                NumericSlider(key, text) { text = it; invalid = false }
                ReVeneraTextField(
                    value = text, onValueChange = { text = it; invalid = false },
                    singleLine = field is JsonPrimitive && key != "customImageProcessing", isError = invalid,
                    supportingText = { Text((if (invalid) "输入无效。 " else "") + hint) },
                    visualTransformation = if (key == "proxy") PasswordVisualTransformation() else VisualTransformation.None)
            }
        },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
            haptics.tap()
            val parsed = try { parseField(key, text) } catch (_: Exception) { null }
            if (parsed == null) invalid = true else save(parsed)
        }) { Text("保存") } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("取消") } })
}

@Composable
private fun NumericSlider(key: String, text: String, update: (String) -> Unit) {
    val range = when (key) {
        "comicTileScale" -> 10..30
        "readerScrollSpeed" -> 5..30
        else -> limits[key] ?: return
    }
    val factor = when (key) {
        "comicTileScale" -> 20
        "readerScrollSpeed" -> 10
        else -> 1
    }
    val number = text.toFloatOrNull()?.takeIf { it.isFinite() }
    val position = number?.let { (it * factor).roundToInt().coerceIn(range) } ?: range.first
    val slider = remember(key, position) {
        // Cache size accepts an exact MiB value without creating 65,536 tick marks.
        if (key == "cacheSize") SliderState(position.toFloat(), trackRange = 1f..range.last.toFloat())
        else steppedSliderState(position, range)
    }
    ExpressiveSlider(slider, fieldLabels.getValue(key), Modifier.fillMaxWidth()) { next ->
        update(if (factor == 1) next.toString() else (next.toFloat() / factor).toString())
    }
}

/** Neither the request nor its continuation is written to savedInstanceState. */
@Composable
private fun lanGuard(vm: SettingsViewModel): (List<String>, () -> Unit) -> Unit {
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) pending?.invoke() else vm.message.value = NEED_LAN
        pending = null
    }
    return { config, perform ->
        if (vm.needsPermission(config)) {
            pending = perform
            permission.launch(LAN_PERMISSION)
        } else perform()
    }
}

@Composable
internal fun DavOptions(vm: SettingsViewModel, config: List<String>, configure: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    val auto by vm.automatic.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val guard = lanGuard(vm)
    OptionRow("WebDAV", if (config.size == 3) "已配置 · 更改连接" else "配置服务器", count = if (config.size == 3) 2 else 1, action = configure)
    if (config.size == 3) {
        val pending by vm.hasPendingUpload.collectAsStateWithLifecycle(initialValue = true)
        var confirmDownload by remember(config) { mutableStateOf(false) }
        val download = { guard(config) { vm.sync(config, SyncAction.DOWNLOAD) } }
        ToggleRow("自动同步", auto, "启动时检查新版，修改后自动上传。仅同步可信服务器，不上传 Cookie 与源会话", 1, 2) {
            if (it) guard(config) { vm.setAuto(true) } else vm.setAuto(false)
        }
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); guard(config) { vm.sync(config, SyncAction.TEST) } }) { Text("测试连接") }
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); guard(config) { vm.sync(config, SyncAction.UPLOAD) } }) { Text("上传") }
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); if (pending) confirmDownload = true else download() }) { Text("下载新版") }
        }
        var sendLibrary by remember(config) { mutableStateOf(false) }
        OptionRow("下载跨平台书库", "预览并合并 ReVenera.json", 0, 2) {
            guard(config) { vm.downloadPortable(config) }
        }
        OptionRow("上传跨平台书库", "仅手动同步，需要 HTTPS", 1, 2) { sendLibrary = true }
        if (sendLibrary) AlertDialog(
            onDismissRequest = { sendLibrary = false },
            title = { Text("上传跨平台书库？") },
            text = { Text("上传阅读记录、收藏、按章下载计划和通用偏好，不上传账号和原书。默认只新建文件。每次覆盖前请先下载并完整合并，远端或同步范围变化时会停止上传。") },
            confirmButton = { TextButton(onClick = {
                sendLibrary = false
                guard(config) { vm.uploadPortable(config) }
            }) { Text("上传") } },
            dismissButton = { TextButton(onClick = { sendLibrary = false }) { Text("取消") } },
        )
        if (confirmDownload) AlertDialog(
            onDismissRequest = { confirmDownload = false },
            title = { Text("使用云端新版覆盖本机？") },
            text = { Text("本机有未上传的修改，下载覆盖后将丢失。建议先导出本机备份。") },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); confirmDownload = false; download() }) { Text("下载并覆盖") } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); confirmDownload = false }) { Text("取消") } },
        )
        if (status.isNotEmpty()) Text(status, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun DavDialog(vm: SettingsViewModel, config: List<String>, close: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    var url by remember { mutableStateOf(config.getOrNull(0).orEmpty()) }
    var user by remember { mutableStateOf(config.getOrNull(1).orEmpty()) }
    var password by remember { mutableStateOf(config.getOrNull(2).orEmpty()) }
    val guard = lanGuard(vm)
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.operation.collectAsStateWithLifecycle()
    AlertDialog(onDismissRequest = close, title = { Text("WebDAV 服务器") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ReVeneraTextField(value = url, onValueChange = { url = it }, label = { Text("备份目录 URL") }, singleLine = true)
                ReVeneraTextField(value = user, onValueChange = { user = it }, label = { Text("用户名") }, singleLine = true)
                ReVeneraTextField(
                    value = password, onValueChange = { password = it }, label = { Text("密码") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                )
                Text("建议使用 HTTPS。允许的局域网 HTTP 地址会以明文传输账号和密码。更改连接会关闭自动同步。",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(shapes = ButtonDefaults.shapes(), enabled = busy == null, onClick = {
                    haptics.tap()
                    val draft = listOf(url.trim(), user, password)
                    guard(draft) { vm.sync(draft, SyncAction.TEST) }
                }) { Text("测试连接") }
                (busy ?: message)?.let { Text(it) }
                if (config.isNotEmpty()) TextButton(shapes = ButtonDefaults.shapes(), enabled = busy == null,
                    onClick = { haptics.tap(); vm.saveDav(emptyList()); close() }) { Text("移除连接") }
            }
        },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = busy == null, onClick = {
            haptics.tap()
            vm.saveDav(listOf(url.trim(), user, password)); close()
        }) { Text("保存") } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("取消") } })
}
