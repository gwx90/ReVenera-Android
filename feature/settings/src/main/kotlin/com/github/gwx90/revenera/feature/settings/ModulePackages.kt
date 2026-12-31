package com.github.gwx90.revenera.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.datastore.HomePackageReview
import com.github.gwx90.revenera.core.datastore.HomeProvider
import com.github.gwx90.revenera.core.datastore.InstalledHomePackage

@Composable
internal fun ModulePackages(vm: SettingsViewModel) {
    val review by vm.pendingPackage.collectAsStateWithLifecycle()
    val operation by vm.operation.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<InstalledHomePackage?>(null) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.inspectPackage(uri, target)
        target = null
    }
    fun pick(id: String?) {
        selected = null
        target = id
        try {
            picker.launch(arrayOf("*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            target = null
            vm.message.value = "无法打开系统文件选择器"
        }
    }

    Text("本地模块包", Modifier.padding(start = 16.dp, top = 24.dp, bottom = 12.dp),
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
    OptionRow("从文件安装模块", "选择已签名的 .rvp 文件", action = if (operation == null) ({ pick(null) }) else null)
    Spacer(Modifier.height(8.dp))
    key(retry) {
        val result by vm.packages.collectAsStateWithLifecycle(initialValue = null)
        val installed = result?.getOrNull()
        when {
            result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            installed == null -> OptionRow("模块包读取失败", "点按重试") { retry++ }
            installed.isEmpty() -> OptionRow("尚未安装模块包")
            else -> installed.forEachIndexed { index, pkg ->
                val status = if (pkg.enabled) "已启用" else "已停用"
                val grants = "已授权 ${pkg.grants.size}/${pkg.manifest.providers.size}"
                OptionRow(pkg.manifest.pluginId, "v${pkg.manifest.pluginVersion} · $status · $grants", index, installed.size) {
                    if (operation == null) selected = pkg
                }
            }
        }
    }
    Text("安装后可在上方开启显示，或在「自定义首页」中添加多份。当前版本显示模块信息，暂不加载内容。",
        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    val pending = review
    val pkg = selected.takeIf { pending == null }
    if (pending != null || pkg != null) key(pending, pkg) {
        PackageDialog(vm, pending, pkg, busy = operation != null, update = { pick(it) }) {
            selected = null
            if (pending != null) vm.pendingPackage.compareAndSet(pending, null)
        }
    }
}

@Composable
private fun PackageDialog(
    vm: SettingsViewModel, review: HomePackageReview?, installed: InstalledHomePackage?,
    busy: Boolean, update: (String) -> Unit, close: () -> Unit,
) {
    val manifest = review?.manifest ?: checkNotNull(installed).manifest
    val previous = review?.previous
    val fingerprint = review?.fingerprint ?: checkNotNull(installed).fingerprint
    val needsTrust = review?.needsTrust == true
    var trusted by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(installed?.enabled ?: previous?.enabled ?: true) }
    var grants by remember { mutableStateOf(installed?.grants.orEmpty()) }
    var chooseSource by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    if (removing && installed != null) {
        var forget by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text("卸载 ${manifest.pluginId}？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("将清除模块包、授权和已选漫画源。本机保留发布者指纹和版本记录，防止同名冒用或降级。")
                    ToggleRow("同时清除首页位置", forget, "默认保留所有实例的位置和隐藏状态，重装后可恢复。") {
                        forget = it
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { vm.uninstallPackage(installed, forget); close() }) {
                    Text("确认卸载", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text("取消") } },
        )
        return
    }
    val choosing = chooseSource
    if (choosing != null) {
        SourcePermissionDialog(vm, { chooseSource = null }) { source ->
            grants = if (source == null) grants - choosing else grants + (choosing to source)
            chooseSource = null
        }
        return
    }
    val action = when {
        review == null -> "保存"
        previous == null -> "安装"
        else -> "更新"
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (review == null) "模块信息" else action + "模块") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(manifest.pluginId, style = MaterialTheme.typography.titleMedium)
                val oldVersion = previous?.let { "v${it.manifest.pluginVersion} → " }.orEmpty()
                Text(oldVersion + "v${manifest.pluginVersion} · API ${manifest.hostApiVersion}")
                if (installed != null) {
                    ToggleRow("启用模块包", enabled, "停用会撤销授权，所有实例暂时从首页消失，位置保留。") { enabled = it }
                } else if (previous != null) {
                    Text(if (enabled) "更新后需重新授权，之前的权限不会自动沿用。" else "更新后仍将保持停用。")
                }
                Text("发布者指纹 · SHA-256", style = MaterialTheme.typography.labelLarge)
                SelectionContainer {
                    Text(fingerprint.chunked(8).joinToString(" "), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (needsTrust) {
                    Text("首次安装请从可信渠道核对完整指纹。签名不能证明发布者的真实身份。")
                    ToggleRow("我已核对发布者指纹", trusted) { trusted = it }
                } else Text("签名与本机记录一致")
                Text("必需能力 · " + manifest.requiredCapabilities.joinToString("、", transform = ::capabilityLabel))
                if (manifest.optionalCapabilities.isNotEmpty()) {
                    Text("可选能力 · " + manifest.optionalCapabilities.joinToString("、", transform = ::capabilityLabel))
                }
                if (enabled) {
                    Text("数据授权", style = MaterialTheme.typography.titleSmall)
                    Text("可以先不授权。以下授权仅限默认实例，新增副本不会继承。")
                    for (provider in manifest.providers) {
                        val id = provider.providerId
                        val label = permissionLabel(provider)
                        if (provider.needsSource) {
                            OptionRow(label, id + "\n" + (grants[id] ?: "未授权 · 选择漫画源")) { chooseSource = id }
                        } else {
                            ToggleRow(label, id in grants, id) {
                                grants = if (it) grants + (id to null) else grants - id
                            }
                        }
                        if (provider.actions.isNotEmpty()) {
                            Text("允许的操作 · " + provider.actions.joinToString("、", transform = ::actionLabel),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (installed != null) {
                    HorizontalDivider()
                    OptionRow("从文件更新", "仅接受同一发布者的更高版本") { update(manifest.pluginId) }
                    TextButton(onClick = { removing = true }) { Text("卸载模块", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (!needsTrust || trusted), onClick = {
                if (review != null) vm.installPackage(review, trusted, grants)
                else vm.savePackage(checkNotNull(installed), enabled, if (enabled) grants else emptyMap())
                close()
            }) { Text(action) }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun SourcePermissionDialog(vm: SettingsViewModel, cancel: () -> Unit, choose: (String?) -> Unit) {
    val sources by vm.packageSources.collectAsStateWithLifecycle(initialValue = null)
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("仅授权一个漫画源") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OptionRow("不授权") { choose(null) }
                val names = sources
                when {
                    names == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    names.isEmpty() -> Text("暂无可用漫画源，请先安装并启用漫画源。", Modifier.padding(12.dp))
                    else -> names.entries.forEachIndexed { index, (key, name) ->
                        OptionRow(name, key, index, names.size) { choose(key) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = cancel) { Text("取消") } },
    )
}

private fun permissionLabel(provider: HomeProvider) = when (provider.permission) {
    "history.read" -> "读取最近阅读记录"
    "shortcuts.read" -> "读取快捷入口计数"
    "recommendations.read" -> "读取每日推荐"
    "ranking.query" -> "查询漫画源排行"
    else -> provider.permission
}

private fun capabilityLabel(name: String) = when (name) {
    "data.recent-reading" -> "最近阅读"
    "data.shortcut-counts" -> "快捷计数"
    "data.daily-recommendations" -> "每日推荐"
    "data.source-ranking" -> "漫画源排行"
    "view.continue-reading" -> "续读卡片"
    "view.action-group" -> "快捷入口"
    "view.comic-carousel" -> "轮播"
    "view.ranked-list" -> "排行列表"
    "view.comic-grid" -> "漫画网格"
    else -> "$name（暂不支持）"
}

private fun actionLabel(name: String) = when (name) {
    "resume" -> "续读"
    "open-details" -> "打开详情"
    "open-shortcut" -> "打开快捷入口"
    "query-ranking" -> "查询排行"
    else -> name
}
