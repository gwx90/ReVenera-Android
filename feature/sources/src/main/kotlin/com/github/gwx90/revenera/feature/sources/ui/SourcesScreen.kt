@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.sources.ui

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuAction
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.feature.sources.R
import com.github.gwx90.revenera.feature.sources.data.BuiltInCatalog
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Comic source store: catalog selection, local import and the installed source list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesRoute(
    onBack: () -> Unit,
    onOpenCatalog: (String) -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenDebug: () -> Unit,
    viewModel: SourcesViewModel = hiltViewModel(),
) {
    val haptics = LocalReVeneraHaptics.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.reload() }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    var address by rememberSaveable { mutableStateOf("") }
    var scriptUrl by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull() ?: "source.js"
            if (text.isNullOrBlank()) {
                viewModel.importScript(name, "")
            } else {
                viewModel.importScript(name, text)
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(
                title = "漫画源",
                onBack = onBack,
                scrollBehavior = scrollBehavior,
                actions = {
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.reload() }, enabled = !state.busy) {
                        Icon(Icons.Filled.Refresh, contentDescription = "重新加载")
                    }
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); onOpenDebug() }) {
                        Icon(Icons.Filled.Build, contentDescription = "脚本调试")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val refresh = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = state.loading,
            onRefresh = {
                if (!state.busy) {
                    haptics.tap()
                    viewModel.reload()
                }
            },
            modifier = Modifier.fillMaxSize().padding(padding),
            state = refresh,
            indicator = {
                PullToRefreshDefaults.LoadingIndicator(refresh, state.loading, Modifier.align(Alignment.TopCenter))
            },
        ) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                if (state.busy && !state.loading) {
                    item {
                        val progress = state.progress
                        if (progress == null) {
                            ReVeneraWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            Column {
                                ReVeneraWavyProgressIndicator(
                                    progress = progress.first.toFloat() / progress.second.coerceAtLeast(1),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    text = "更新 " + progress.first + "/" + progress.second,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
                item {
                    SourceSectionTitle("源列表")
                    val catalogs = BuiltInCatalog.entries
                    val hasCustom = state.customAddress.isNotBlank()
                    val count = catalogs.size + if (hasCustom) 1 else 0
                    catalogs.forEachIndexed { index, catalog ->
                        CatalogRow(
                            index = index, count = count,
                            title = catalog.label,
                            subtitle = listOfNotNull(
                                catalog.owner,
                                state.catalogCounts[catalog]?.takeIf { it > 0 }?.let { "$it 个源" },
                            ).joinToString(" · "),
                            selected = state.catalogAddress == catalog.address,
                            onClick = { onOpenCatalog(catalog.address) },
                        )
                    }
                    if (hasCustom) {
                        CatalogRow(
                            index = catalogs.size, count = count,
                            title = "自定义目录",
                            subtitle = hostOf(state.customAddress),
                            selected = state.catalogAddress == state.customAddress,
                            onClick = { onOpenCatalog(state.customAddress) },
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ReVeneraTextField(
                            value = address,
                            onValueChange = { address = it },
                            modifier = Modifier.weight(1f),
                            label = { Text("自定义目录地址（index.json）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                            ),
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            shapes = ButtonDefaults.shapes(),
                            onClick = {
                                haptics.tap()
                                val target = address.trim()
                                if (target.isNotEmpty()) {
                                    viewModel.selectCatalog(target)
                                    onOpenCatalog(target)
                                }
                            },
                        ) { Text("使用") }
                    }
                }
                item {
                    SourceCard(Modifier.padding(top = 12.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            SourceSectionTitle("添加源")
                            ReVeneraTextField(
                                value = scriptUrl,
                                onValueChange = { scriptUrl = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("脚本地址 https://…/source.js") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Done,
                                ),
                            )
                            FlowRow(
                                modifier = Modifier.padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    shapes = ButtonDefaults.shapes(),
                                    onClick = {
                                        haptics.tap()
                                        viewModel.addByUrl(scriptUrl)
                                        scriptUrl = ""
                                    },
                                    enabled = scriptUrl.isNotBlank() && !state.busy,
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("添加")
                                }
                                FilledTonalButton(
                                    shapes = ButtonDefaults.shapes(),
                                    onClick = { haptics.tap(); picker.launch(arrayOf("text/javascript", "text/plain", "*/*")) },
                                    enabled = !state.busy,
                                ) {
                                    Icon(painterResource(R.drawable.ic_source_file), contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("从文件导入")
                                }
                            }
                            Text(
                                text = "只安装你信任的源脚本。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "已安装 " + state.sources.size,
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                        if (state.sources.isNotEmpty()) {
                            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.checkUpdates() }, enabled = !state.busy) {
                                Text("检查更新")
                            }
                        }
                    }
                }
                if (!state.loading && state.sources.isEmpty()) {
                    item {
                        Text(
                            text = "还没有安装任何漫画源，先从上面的目录里挑一个。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
                itemsIndexed(state.sources, key = { _, source -> source.key }) { index, source ->
                    var expanded by remember { mutableStateOf(false) }
                    ReVeneraListItem(
                        index = index,
                        count = state.sources.size,
                        onClick = { onOpenSource(source.key) },
                        supporting = {
                            Text(
                                text = source.updateVersion?.let { "${source.version} → $it" } ?: source.version,
                                color = if (source.updateVersion == null) MaterialTheme.colorScheme.onSurfaceVariant
                                    else MaterialTheme.colorScheme.primary,
                            )
                        },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (source.updateVersion != null) {
                                    IconButton(
                                        shapes = IconButtonDefaults.shapes(),
                                        onClick = { haptics.tap(); viewModel.updateSource(source.key) },
                                        enabled = !state.busy,
                                    ) { Icon(Icons.Filled.Refresh, contentDescription = "更新") }
                                }
                                Box {
                                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); expanded = true }) {
                                        Icon(Icons.Filled.MoreVert, contentDescription = "更多操作")
                                    }
                                    ReVeneraMenu(expanded, { expanded = false }) {
                                        ReVeneraMenuAction(
                                            text = "设置",
                                            shape = MenuDefaults.leadingItemShape,
                                            onClick = {
                                                expanded = false
                                                onOpenSource(source.key)
                                            },
                                        )
                                        ReVeneraMenuAction(
                                            text = "删除",
                                            shape = MenuDefaults.trailingItemShape,
                                            leadingIcon = {
                                                Icon(Icons.Filled.Delete, contentDescription = null,
                                                    tint = if (state.busy) LocalContentColor.current else MaterialTheme.colorScheme.error)
                                            },
                                            enabled = !state.busy,
                                            onClick = {
                                                expanded = false
                                                viewModel.deleteSource(source.key)
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    ) { Text(source.name, style = MaterialTheme.typography.titleSmallEmphasized) }
                }
            }
        }
    }

    if (state.pendingUpdates.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = viewModel::dismissUpdates,
            title = { Text("发现 " + state.pendingUpdates.size + " 个更新") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    state.pendingUpdates.forEach { entry ->
                        val installed = state.sources.firstOrNull { it.key == entry.key }
                        Text(
                            text = (installed?.name ?: entry.name) + "  " + (installed?.version ?: "") + " → " + entry.version,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                    haptics.tap()
                    viewModel.updateAll()
                }) { Text("全部更新") }
            },
            dismissButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.dismissUpdates() }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun CatalogRow(
    index: Int,
    count: Int,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    ReVeneraListItem(
        index = index,
        count = count,
        selected = selected,
        onClick = onClick,
        supporting = { Text(subtitle, maxLines = 1) },
        trailing = {
            Icon(
                imageVector = if (selected) Icons.Filled.CheckCircle else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = if (selected) "当前目录" else null,
            )
        },
    ) { Text(title, style = MaterialTheme.typography.titleSmallEmphasized) }
}

private fun hostOf(address: String): String =
    runCatching { URI(address).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: address
