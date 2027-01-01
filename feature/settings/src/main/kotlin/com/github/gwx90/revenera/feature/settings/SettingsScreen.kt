@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.settings

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.designsystem.*
import com.github.gwx90.revenera.core.model.ThemeColorKey
import java.util.Locale
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenDebug: () -> Unit,
    onOpenSection: ((String) -> Unit)? = null,
    onCustomizeHome: () -> Unit = {},
) {
    SettingsContent(
        hiltViewModel(), onBack, onOpenSources, onOpenDebug,
        onOpenSection = onOpenSection, onCustomizeHome = onCustomizeHome,
    )
}

@Composable
fun SettingsSectionScreen(
    sectionId: String,
    settingsOwner: ViewModelStoreOwner,
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenDebug: () -> Unit,
    onCustomizeHome: () -> Unit = {},
) {
    SettingsContent(
        hiltViewModel(settingsOwner), onBack, onOpenSources, onOpenDebug, sectionId,
        onCustomizeHome = onCustomizeHome,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsContent(
    vm: SettingsViewModel,
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenDebug: () -> Unit,
    sectionId: String? = null,
    onOpenSection: ((String) -> Unit)? = null,
    onCustomizeHome: () -> Unit = {},
) {
    val haptics = LocalReVeneraHaptics.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val operation by vm.operation.collectAsStateWithLifecycle()
    val selectedId by vm.selectedSectionId.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val active = lifecycleState == Lifecycle.State.RESUMED
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.entered()
            vm.message.collectLatest { message ->
                if (message != null) {
                    snackbar.showSnackbar(message, withDismissAction = true)
                    vm.message.compareAndSet(message, null)
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= ReVeneraBreakpoints.DualPaneMinWidth
        val routed = Section.fromId(sectionId)
        val selected = Section.fromId(selectedId)
        val inline = sectionId == null && onOpenSection == null
        val detail = when {
            wide -> routed ?: selected ?: Section.DISCOVER
            inline -> selected
            else -> routed
        }
        // Move the same selection between the detail route and the second pane only
        // when this entry owns navigation. A back preview must never push or pop.
        var wasWide by rememberSaveable { mutableStateOf(wide) }
        LaunchedEffect(active, wide, sectionId) {
            if (!active) return@LaunchedEffect
            if (sectionId != null) {
                if (routed != null) vm.selectedSectionId.value = routed.id
                if (wide || routed == null) onBack()
            } else if (wasWide && !wide && selected != null) {
                onOpenSection?.invoke(selected.id)
            }
            wasWide = wide
        }
        val localBack = inline && !wide && detail != null
        val back: () -> Unit = { if (localBack) vm.selectedSectionId.value = null else onBack() }
        if (inline) BackHandler(enabled = localBack, onBack = back)
        val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
        val shared = !wide && !inline
        val container = if (shared && routed != null) {
            Modifier.sharedContainer(routed.sharedKey, RoundedCornerShape(ReVeneraRadii.SettingsGroupOuter))
        } else Modifier
        Scaffold(
            modifier = container.nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                ReVeneraTopBar(
                    title = if (wide) "设置" else detail?.title ?: "设置",
                    scrollBehavior = scroll, onBack = back,
                ) {
                    // Flexible bars compose two titles but only one action slot.
                    if (!wide && detail != null) {
                        // The app bar already leaves 4.dp after its actions.
                        Box(Modifier.padding(end = 8.dp)) { SectionBadge(detail, shared) }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { insets ->
            Column(Modifier.fillMaxSize().padding(insets)) {
                operation?.let {
                    ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth())
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(it, Modifier.weight(1f))
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); vm.cancel() }) { Text("取消") }
                    }
                }
                Row(Modifier.weight(1f)) {
                    if (wide || detail == null) {
                        SectionList(detail, shared, if (wide) Modifier.width(280.dp) else Modifier.fillMaxWidth()) {
                            vm.selectedSectionId.value = it.id
                            if (!wide) onOpenSection?.invoke(it.id)
                        }
                    }
                    if (wide) VerticalDivider()
                    if (detail != null) key(detail.id) {
                        if (settings == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            ReVeneraLoadingIndicator()
                        } else DetailPanel(detail, checkNotNull(settings), vm, onOpenSources, onOpenDebug, onCustomizeHome)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionList(selected: Section?, shared: Boolean, modifier: Modifier, select: (Section) -> Unit) {
    LazyColumn(modifier, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        sectionGroups.forEach { group ->
            item(key = group.first().id) {
                Column {
                    group.forEachIndexed { index, entry ->
                        val shape = ListItemDefaults.segmentedShapes(index, group.size).shape
                        ReVeneraListItem(
                            index, group.size, selected = selected == entry, onClick = { select(entry) },
                            modifier = if (shared) Modifier.sharedContainer(entry.sharedKey, shape) else Modifier,
                            leading = { SectionBadge(entry, shared) },
                            supporting = { Text(entry.hint) },
                        ) { Text(entry.title, style = MaterialTheme.typography.titleMediumEmphasized) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionBadge(section: Section, shared: Boolean) {
    val (seed, icon) = when (section) {
        Section.DISCOVER -> ThemeColorKey.BLUE to Icons.Default.Search
        Section.READER -> ThemeColorKey.GREEN to Icons.AutoMirrored.Filled.List
        Section.APPEARANCE -> ThemeColorKey.PURPLE to Icons.Default.Create
        Section.MODULES -> ThemeColorKey.GREEN to Icons.Default.Home
        Section.FAVORITES -> ThemeColorKey.PINK to Icons.Default.Favorite
        Section.APP -> ThemeColorKey.ORANGE to Icons.Default.Settings
        Section.NETWORK -> ThemeColorKey.CYAN to Icons.Default.Share
        Section.ABOUT -> ThemeColorKey.YELLOW to Icons.Default.Info
        Section.DEBUG -> ThemeColorKey.RED to Icons.Default.Build
    }
    val colors = manualColorScheme(seed, dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f)
    val key = "${section.sharedKey}.badge"
    val badge = if (shared) Modifier.sharedContainer(key, CircleShape) else Modifier
    Surface(
        modifier = badge.size(40.dp).testTag(key), shape = CircleShape,
        color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
    ) { Icon(icon, null, Modifier.padding(9.dp)) }
}

@Composable
internal fun OptionRow(
    title: String, hint: String = "", index: Int = 0, count: Int = 1, action: (() -> Unit)? = null,
) {
    ReVeneraListItem(
        index, count, onClick = action,
        supporting = if (hint.isBlank()) null else {
            { Text(hint, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        },
    ) { Text(title) }
}

@Composable
internal fun ToggleRow(
    title: String, checked: Boolean, hint: String = "", index: Int = 0, count: Int = 1,
    enabled: Boolean = true, change: (Boolean) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    ReVeneraListItem(
        index, count,
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch) { haptics.select(); change(it) },
        supporting = if (hint.isBlank()) null else { { Text(hint) } },
        trailing = { ReVeneraSwitch(checked = checked, onCheckedChange = null, enabled = enabled) },
    ) { Text(title) }
}

@Composable
private fun DetailPanel(
    section: Section, state: AppSettings, vm: SettingsViewModel,
    openSources: () -> Unit, openDebug: () -> Unit, onCustomizeHome: () -> Unit,
) {
    val sourceOptions by vm.choices.collectAsStateWithLifecycle()
    val values = remember(state) { state.values() }
    var edit by remember { mutableStateOf<String?>(null) }
    var comic by rememberSaveable { mutableStateOf<String?>(null) }
    var source by rememberSaveable { mutableStateOf<String?>(null) }
    val layer = if (source == null) null else ReaderLayer(comic, source?.takeIf { comic != null })
    val active = layer?.enabled(state) ?: true
    fun value(key: String): JsonElement {
        val global = values.getValue(key)
        return if (layer == null || key !in AppSettingsKeys.READER_OVERRIDABLE) global
        else vm.reader.resolve(state, layer.comicId, layer.source, key, global)
    }
    LaunchedEffect(section, state.language) {
        if (section == Section.DISCOVER) vm.refreshSources()
        if (section == Section.APP) vm.readCache()
    }
    val search = if (section == Section.APPEARANCE && !LocalReduceMotion.current) {
        updateTransition(state.floatingBar, label = "FloatingBarSearch")
    } else null
    val fields = section.fields.keys.filter {
        it != "deviceSpecificSettings" && it != "comicSpecificSettings" &&
            (layer == null || active && it in AppSettingsKeys.READER_OVERRIDABLE)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 24.dp)) {
        item {
            Column {
                when (section) {
                    Section.READER -> LayerControls(state, vm, layer) { picked ->
                        comic = picked?.comicId
                        source = picked?.source ?: if (picked == null) null else ""
                    }
                    Section.DISCOVER -> OptionRow("管理漫画源", action = openSources)
                    Section.MODULES -> ModuleOptions(vm, onCustomizeHome)
                    Section.APP -> BackupOptions(vm)
                    Section.ABOUT -> {
                        OptionRow("ReVenera", "${vm.platform.versionName} (${vm.platform.versionCode}) · ${if (vm.platform.edition == "foss") "FOSS 开源版" else "FCM 版"}", 0, 2)
                        OptionRow("许可证", "GNU General Public License v3", 1, 2)
                    }
                    Section.DEBUG -> DebugOptions(vm, openSources, openDebug)
                    Section.APPEARANCE -> {
                        OptionRow("自定义首页", "调整首页模块顺序与显示", action = onCustomizeHome)
                        IconPicker(vm)
                    }
                    else -> Unit
                }
            }
        }
        // Split at semantic boundaries so hidden reader overrides cannot leave a broken group.
        fields.groupBy(::fieldGroup).forEach { (name, group) ->
            item { Spacer(Modifier.height(12.dp)) }
            val count = if (name == "controls" && !state.floatingBar) group.size - 1 else group.size
            itemsIndexed(group, key = { _, key -> key }) { index, key ->
                val label = fieldLabels.getValue(key)
                val field = value(key)
                val flag = (field as? JsonPrimitive)?.booleanOrNull
                when {
                    key == "webdav" -> DavOptions(vm, state.webdav) { edit = key }
                    key == "deviceId" -> OptionRow(label, "仅限本机 · …${state.deviceId.takeLast(6)}", index, count)
                    key == "dataVersion" -> OptionRow(label, state.dataVersion.toString(), index, count)
                    key == AppSettingsKeys.AUTHORIZATION_REQUIRED -> {
                        val activity = LocalActivity.current
                        val scope = rememberCoroutineScope()
                        ToggleRow(label, state.authorizationRequired, "启动应用或从后台返回时，使用生物识别或锁屏凭据验证身份", index, count) {
                            scope.launch { vm.setAuthorization(activity, it) }
                        }
                    }
                    key == "checkUpdateOnStart" && vm.skipUpdates -> OptionRow(label, "此版本跳过启动更新检查", index, count)
                    key == "floatingBarSearch" -> {
                        val row: @Composable () -> Unit = {
                            // Keep the middle shape and its 2dp gap inside the animated row until exit completes.
                            ToggleRow(label, state.floatingBarSearch, index = index, count = group.size, enabled = state.floatingBar) {
                                vm.set(key, JsonPrimitive(it), layer)
                            }
                        }
                        if (search == null) {
                            if (state.floatingBar) row()
                        } else search.AnimatedVisibility(
                            visible = { it },
                            enter = expandVertically(spatialSpec(MotionPace.DEFAULT), Alignment.Top) +
                                fadeIn(effectsSpec(MotionPace.FAST)),
                            exit = shrinkVertically(spatialSpec(MotionPace.FAST), Alignment.Top) +
                                fadeOut(effectsSpec(MotionPace.FAST)),
                        ) { row() }
                    }
                    key == "hapticFeedback" -> {
                        // While search changes height, its measured size alone drives this row's position.
                        val placement = if (search != null && !search.isRunning && search.currentState == state.floatingBar) {
                            Modifier.animateItem(fadeInSpec = null, placementSpec = spatialSpec(), fadeOutSpec = null)
                        } else Modifier
                        Box(placement) {
                            ToggleRow(label, state.hapticFeedback, index = count - 1, count = count) {
                                vm.set(key, JsonPrimitive(it), layer)
                            }
                        }
                    }
                    flag != null && !field.isString -> ToggleRow(label, flag,
                        if (key == "ignoreBadCertificate") "仅用于排查漫画站连接问题。开启会降低安全性，不影响 WebDAV" else "",
                        index, count,
                    ) { vm.set(key, JsonPrimitive(it), layer) }
                    else -> OptionRow(label, summary(key, field, sourceOptions), index, count) { edit = key }
                }
            }
        }
    }
    edit?.let { key ->
        val close = { edit = null }
        if (key == "webdav") DavDialog(vm, state.webdav, close)
        else FieldDialog(key, value(key), sourceOptions, vm, close) {
            vm.set(key, it, layer)
            close()
        }
    }
}

private fun fieldGroup(key: String) = when (key) {
    "explore_pages", "categories", "favorites", "searchSources", "defaultSearchTarget",
    "autoAddLanguageFilter", "dailyRecommendations" -> "sources"
    "blockedWords", "blockedCommentWords" -> "filters"
    "enableTapToTurnPages", "reverseTapToTurnPages", "enablePageAnimation", "autoPageTurningInterval",
    "enableDoubleTapToZoom", "enableLongPressToZoom", "longPressZoomPosition", "enableTurnPageByVolumeKey" -> "gestures"
    "enableClockAndBatteryInfoInReader", "showPageNumberInReader", "showSystemStatusBar",
    "showChapterComments", "showChapterCommentsAtEnd" -> "hud"
    "enableCustomImageProcessing", "customImageProcessing" -> "scripts"
    "floatingBar", "floatingBarSearch", "hapticFeedback" -> "controls"
    "quickFavorite", "onClickFavorite", "followUpdatesFolder" -> "shortcuts"
    "webdav" -> "webdav"
    "disableSyncFields", "dataVersion" -> "sync"
    "authorizationRequired", "deviceId" -> "device"
    "comicSourceListUrl", "customComicSourceListUrl" -> "catalog"
    else -> "general"
}

internal fun languageLabel(tag: String): String = options["language"]?.get(tag)
    ?: Locale.forLanguageTag(tag.replace('_', '-')).getDisplayName(Locale.SIMPLIFIED_CHINESE)
        .ifBlank { "跟随系统" }

private fun summary(key: String, value: JsonElement, sources: SourceOptions): String = when {
    key == "language" -> languageLabel(value.jsonPrimitive.content)
    key == "proxy" -> when (value.jsonPrimitive.content) {
        "system" -> "跟随系统"
        "direct", "" -> "直连"
        else -> "自定义代理"
    }
    key == "customImageProcessing" -> "仅保存在本机"
    key == "dailyRecommendations" -> if (value.jsonObject["enabled"] == JsonPrimitive(true)) "已开启" else "已关闭"
    key == "disableSyncFields" -> value.jsonPrimitive.content.split(',').mapNotNull { syncChoices[it.trim()] }
        .joinToString("、").ifBlank { "仅排除敏感字段" }
    key == "defaultSearchTarget" && value == JsonPrimitive("_aggregated_") -> "聚合搜索"
    key == "cacheSize" -> "${value.jsonPrimitive.content} MiB · 下次启动生效"
    value == JsonNull -> if (key == "searchSources") "全部漫画源" else "未指定"
    value is JsonObject -> "${value.size} 条规则"
    value is JsonArray -> when {
        key == "explore_pages" && value.firstOrNull() == JsonPrimitive("#none") -> "已清空"
        value.isEmpty() -> if (key in listOf("explore_pages", "categories", "favorites")) "使用默认顺序" else "未指定"
        else -> value.joinToString("、") {
            val text = it.jsonPrimitive.content
            sources.pages[text] ?: sources.names[text] ?: text
        }
    }
    else -> value.jsonPrimitive.content.let { options[key]?.get(it) ?: sources.names[it] ?: it }
}

@Composable
private fun ModuleOptions(vm: SettingsViewModel, onCustomizeHome: () -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    Text("在首页显示", Modifier.padding(start = 16.dp, top = 8.dp, bottom = 12.dp),
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmallEmphasized)
    key(retry) {
        val result by vm.moduleOptions.collectAsStateWithLifecycle(initialValue = null)
        val options = result?.getOrNull()
        when {
            result == null -> ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth())
            options == null -> OptionRow("首页布局读取失败", "点按重试") { retry++ }
            options.isEmpty() -> OptionRow("暂无可用模块")
            else -> options.forEachIndexed { index, option ->
                key(option.id) {
                    val title = option.packageLabel?.let { "显示 $it" } ?: stringResource(requireNotNull(option.nameRes))
                    ToggleRow(title, option.enabled, index = index, count = options.size) {
                        vm.setModuleEnabled(option.id, it)
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    OptionRow("自定义首页", "拖动排序或恢复默认布局", action = onCustomizeHome)
    ModulePackages(vm)
}

@Composable
internal fun IconPicker(vm: SettingsViewModel) {
    val icons by vm.icons.collectAsStateWithLifecycle(emptyList())
    if (icons.isEmpty()) return
    val scope = rememberCoroutineScope()
    Spacer(Modifier.height(12.dp))
    ReVeneraListItem(0, 1) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("应用图标", style = MaterialTheme.typography.titleSmallEmphasized)
            ReVeneraButtonGroup(
                options = icons, selected = icons.firstOrNull { it.selected } ?: icons.first(),
                onSelect = { icon ->
                    scope.launch { vm.selectIcon(icon.id) }
                },
                label = { it.name }, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun LayerControls(state: AppSettings, vm: SettingsViewModel, layer: ReaderLayer?, select: (ReaderLayer?) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    val history by vm.recent.collectAsStateWithLifecycle()
    val current = history.firstOrNull { it.comicId == layer?.comicId && it.sourceKey == layer.source }
    var choosing by remember { mutableStateOf(false) }
    OptionRow("设置范围", (when {
        layer == null -> "全局默认"
        layer.comicId == null -> "此设备"
        else -> current?.title ?: layer.comicId
    }) + " · 单本优先，其次此设备，最后全局", count = if (layer == null) 1 else 3) { choosing = true }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false }, title = { Text("选择设置范围") },
            text = {
                LazyColumn {
                    item { OptionRow("全局默认", count = 2) { select(null); choosing = false } }
                    item { OptionRow("此设备", index = 1, count = 2) { select(ReaderLayer()); choosing = false } }
                    item { Text("单本漫画 · 最近阅读", Modifier.padding(16.dp)) }
                    itemsIndexed(history, key = { _, book -> vm.reader.comicKey(book.comicId, book.sourceKey)!! }) { index, it ->
                        OptionRow(it.title, sourceDisplayName(it.sourceKey, LocalSourceNames.current), index, history.size) { select(ReaderLayer(it.comicId, it.sourceKey)); choosing = false }
                    }
                }
            },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); choosing = false }) { Text("关闭") } },
        )
    }
    if (layer != null) {
        ToggleRow("启用此范围的设置", layer.enabled(state), index = 1, count = 3) { vm.changeLayer(layer, it) }
        OptionRow("重置此范围", "删除当前范围的覆盖值，恢复继承", 2, 3) { vm.changeLayer(layer, null) }
    }
}

@Composable
private fun BackupOptions(vm: SettingsViewModel) {
    val haptics = LocalReVeneraHaptics.current
    val cache by vm.cacheMiB.collectAsStateWithLifecycle()
    var file by rememberSaveable { mutableStateOf<Uri?>(null) }
    var export by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file = it }
    val portable by vm.portable.collectAsStateWithLifecycle()
    val exchange = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::previewPortable)
    }
    var share by remember { mutableStateOf(false) }
    OptionRow("存储位置", vm.storagePath, 0, 6)
    OptionRow("清理图片缓存", cache?.let { "$it MiB · 保留本地漫画" } ?: "正在统计", 1, 6) { vm.readCache(true) }
    OptionRow("导入备份", "支持 .venera 和 .picadata", 2, 6) { picker.launch(arrayOf("*/*")) }
    OptionRow("导出备份", "保存原生 .venera 到下载目录", 3, 6) { export = true }
    OptionRow("导入跨平台书库", "选择 JSON，先预览再合并", 4, 6) { exchange.launch(arrayOf("*/*")) }
    OptionRow("导出跨平台书库", "与 Apple、Windows 和 Linux 交换书库", 5, 6) { share = true }
    if (share) AlertDialog(
        onDismissRequest = { share = false },
        title = { Text("导出跨平台书库") },
        text = { Text("包含阅读记录、收藏、已选章节的下载计划及通用偏好。只匹配本机已导入的独立 ZIP 或 CBZ 副本。原书、图片、脚本和登录信息不会导出。请妥善保管文件。") },
        confirmButton = { TextButton(onClick = { share = false; vm.savePortable() }) { Text("导出") } },
        dismissButton = { TextButton(onClick = { share = false }) { Text("取消") } },
    )
    portable?.let { plan ->
        val cancel = { vm.portable.value = null }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text("合并跨平台书库？") },
            text = { Text(buildString {
                append("匹配本地漫画 ${plan.local} 本，在线记录 ${plan.online} 本，收藏 ${plan.favorites} 项，下载计划 ${plan.downloads} 章。")
                if (plan.skipped > 0) append("跳过 ${plan.skipped} 项未匹配、重复或本机无法同步的记录与偏好。")
                append("\n\n合并收藏并更新同书进度及通用偏好。在线记录会在打开详情时核对章节。新增下载保持暂停，现有任务和设备权限保留。")
            }, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { vm.applyPortable(plan) }) { Text("合并") } },
            dismissButton = { TextButton(onClick = cancel) { Text("取消") } },
        )
    }
    if (export || file != null) {
        val close = { file = null; export = false }
        AlertDialog(onDismissRequest = close,
            title = { Text(if (export) "导出备份" else "恢复备份") },
            text = { Text(if (export) "手动备份包含 Cookie 和漫画源登录信息，请妥善保管。"
                else "将覆盖备份所含的历史、收藏与设置，并载入其中的脚本。请只导入可信备份。本地漫画和下载队列保留。") },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                haptics.tap()
                if (export) vm.backup() else file?.let(vm::restore)
                close()
            }) { Text(if (export) "导出" else "导入") } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("取消") } })
    }
}

@Composable
private fun DebugOptions(vm: SettingsViewModel, openSources: () -> Unit, openDebug: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    val logs by vm.logs.collectAsStateWithLifecycle()
    OptionRow("重载漫画源", index = 0, count = 4) { vm.refreshSources(reload = true) }
    OptionRow("管理漫画源", index = 1, count = 4, action = openSources)
    OptionRow("JavaScript 求值器", index = 2, count = 4, action = openDebug)
    OptionRow("查看与导出日志", "最多 256 KiB，仅显示脱敏内容", 3, 4) { vm.readLogs() }
    logs?.let { text ->
        val close = { vm.logs.value = null }
        AlertDialog(onDismissRequest = close, title = { Text("脱敏日志") },
            text = { Text(text.ifEmpty { "暂无日志" }, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); vm.exportLogs() }) { Text("导出") } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("关闭") } })
    }
}
