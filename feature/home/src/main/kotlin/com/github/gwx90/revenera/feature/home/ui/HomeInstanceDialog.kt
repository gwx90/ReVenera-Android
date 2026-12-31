package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.datastore.HomeInstanceConfig
import com.github.gwx90.revenera.core.datastore.HomePackageProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

fun homeCapabilityLabel(capability: String) = when (capability) {
    "data.source-ranking" -> "漫画源排行"
    "data.recent-reading" -> "最近阅读"
    "data.daily-recommendations" -> "每日推荐"
    "data.shortcut-counts" -> "快捷入口计数"
    "view.comic-grid" -> "漫画网格"
    "view.ranked-list" -> "排行列表"
    "view.comic-carousel" -> "轮播"
    "view.continue-reading" -> "续读卡片"
    "view.action-group" -> "快捷入口"
    else -> "$capability（暂不支持）"
}

@Composable
private fun Choice(label: String, selected: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = choose)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Text(label, Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(top = 12.dp, bottom = 4.dp),
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

@Composable
internal fun HomeInstanceDialog(module: PackageHomeModule, runtime: HomePackageRuntime, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val manifest = module.installed.manifest
    val providers = manifest.providers.filter { manifest.compatibleComponents(it).isNotEmpty() }
    var draft by remember(module) { mutableStateOf(module.config) }
    val provider = providers.first { it.providerId == draft.providerId }
    val views = manifest.compatibleComponents(provider)
    val sources by runtime.sources.collectAsStateWithLifecycle()
    val source = sources[draft.sourceKey]
    val period = source?.period(draft)
    val valid = !provider.needsSource || (period != null && "query-ranking" in provider.actions)
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text(module.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Heading("数据")
                for (item in providers) {
                    val label = homeCapabilityLabel(item.capability)
                    if (providers.size == 1) Text(label) else Choice("$label · ${item.providerId}", item == provider) {
                        if (item != provider) draft = HomeInstanceConfig(item.providerId,
                            manifest.compatibleComponents(item).first().componentId)
                    }
                }
                Heading("显示方式")
                for (view in views) {
                    val name = homeCapabilityLabel(view.capability)
                    if (views.size == 1) Text(name) else {
                        val label = if (views.count { it.capability == view.capability } > 1)
                            "$name · ${view.componentId}" else name
                        Choice(label, draft.componentId == view.componentId) {
                            draft = draft.copy(componentId = view.componentId)
                        }
                    }
                }
                if (provider.needsSource) {
                    Heading("漫画源")
                    if (sources.isEmpty()) Text("请先在漫画源管理中启用支持排行的源。")
                    else if (draft.sourceKey != null && source == null) Text("原漫画源暂不可用，请重新选择。")
                    for ((key, item) in sources) {
                        Choice("${item.name} · $key", key == draft.sourceKey) {
                            if (key != draft.sourceKey) draft = draft.copy(sourceKey = key, granted = false,
                                period = "week".takeIf { it in item.spec.periods })
                        }
                    }
                    if (source != null) {
                        Heading("排行周期")
                        for ((key, name) in source.spec.periods) {
                            Choice(name.ifBlank { key }, key == period) { draft = draft.copy(period = key) }
                        }
                        if (period == null) Text("请选择该源提供的排行周期。")
                    }
                    if ("query-ranking" !in provider.actions) Text("模块未声明查询排行操作。")
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Row(Modifier.fillMaxWidth().toggleable(draft.granted, enabled = valid || draft.granted,
                    role = Role.Checkbox) { draft = draft.copy(granted = it) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(draft.granted, onCheckedChange = null, enabled = valid || draft.granted)
                    val verb = if (provider.needsSource) "查询所选源的排行" else "读取" + homeCapabilityLabel(provider.capability)
                    Text("允许这一份$verb", Modifier.padding(start = 12.dp))
                }
                Text("仅对当前版本的这一份生效。更换漫画源需重新授权。", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && (!draft.granted || valid), onClick = {
                val choice = draft.copy(period = period ?: draft.period)
                saving = true
                scope.launch {
                    try {
                        runtime.configure(module, choice)
                        close()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (problem: HomePackageProblem) {
                        error = problem.message
                    } catch (_: Exception) {
                        error = "保存失败，请检查模块和漫画源是否仍可用。"
                    } finally {
                        saving = false
                    }
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = close) { Text("取消") } },
    )
}
