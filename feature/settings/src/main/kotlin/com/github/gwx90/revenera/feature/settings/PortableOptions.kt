@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val sections = linkedMapOf(
    "history" to "阅读记录",
    "favorites" to "收藏与文件夹",
    "pictures" to "本地图片书签",
    "downloads" to "按章下载计划",
    "preferences" to "通用偏好",
)

@Composable
internal fun PortableScopeRow(vm: SettingsViewModel) {
    val excluded by vm.transferExclusions.collectAsStateWithLifecycle(initialValue = null)
    val current = excluded ?: return
    var show by rememberSaveable { mutableStateOf(false) }
    OptionRow("跨平台传输范围", sections.filterKeys { it !in current }.values.joinToString("、"), 6, 7) { show = true }
    if (show) {
        var hidden by rememberSaveable(current) { mutableStateOf(ArrayList(current)) }
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text("跨平台传输范围") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("应用于这台设备的书库 JSON 导入、导出和手动 WebDAV 同步。至少选择一项。")
                    Spacer(Modifier.height(12.dp))
                    sections.entries.forEachIndexed { index, (key, title) ->
                        ToggleRow(title, key !in hidden, index = index, count = sections.size) { enabled ->
                            hidden = ArrayList(if (enabled) hidden - key else hidden + key)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = sections.keys.any { it !in hidden },
                    onClick = { show = false; vm.saveTransferScope(hidden.toSet()) },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { show = false }) { Text("取消") } },
        )
    }
}

@Composable
internal fun PortableConfirmation(vm: SettingsViewModel) {
    val portable by vm.portable.collectAsStateWithLifecycle()
    portable?.let { plan ->
        val cancel = vm::dismissPreview
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text("合并跨平台书库？") },
            text = { Text(buildString {
                append("匹配本地漫画 ${plan.local} 本，在线进度 ${plan.online} 章，收藏 ${plan.favorites} 项，图片书签 ${plan.pictures} 张，下载计划 ${plan.downloads} 章。")
                if (plan.pendingChapters > 0) append("\n有 ${plan.pendingChapters} 章只有位置摘要，打开作品详情后将核对目录。")
                if (plan.skipped > 0) {
                    append("\n\n跳过 ${plan.skipped} 项，无法覆盖远端书库。")
                    if (plan.unmatched > 0) append("\n未匹配到唯一本地副本的记录有 ${plan.unmatched} 项。")
                    if (plan.unsupportedPictures > 0) append("\n此设备不支持导入 ${plan.unsupportedPictures} 张在线图片副本。")
                    if (plan.skippedSettings > 0) append("\n排除或不支持的设置有 ${plan.skippedSettings} 项。")
                    val other = plan.skipped - plan.unmatched - plan.unsupportedPictures - plan.skippedSettings
                    if (other > 0) append("\n另有 $other 项未选中、重复或不支持。")
                }
                append("\n\n按备份更新同一章的页码，保留其他章节。新增下载保持暂停，现有任务和设备权限保留。")
            }, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { vm.applyPortable(plan) }) { Text("合并") } },
            dismissButton = { TextButton(onClick = cancel) { Text("取消") } },
        )
    }
}
