@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.sources.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalSourceNames
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraSearchField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.core.jsengine.SourceCatalogEntry
import com.github.gwx90.revenera.feature.sources.data.filterBy

/** Browsable catalog: offline entries first, then the network refresh. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceCatalogRoute(
    address: String,
    onBack: () -> Unit,
    viewModel: SourceCatalogViewModel = hiltViewModel(),
) {
    val haptics = LocalReVeneraHaptics.current
    LaunchedEffect(address) { viewModel.open(address) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val names = LocalSourceNames.current
    val visible = remember(state.entries, query, names) { state.entries.filterBy(query, names) }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(
                title = state.title.ifEmpty { "源目录" },
                onBack = onBack,
                scrollBehavior = scrollBehavior,
                actions = {
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.refresh() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            ReVeneraSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索源名称或标识",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                clearDescription = "清空搜索",
            )
            if (state.loading) {
                ReVeneraWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            state.error?.let { error ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.refresh() }) { Text("重试") }
                }
            }
            Text(
                text = state.address,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                itemsIndexed(visible, key = { _, entry -> entry.key }) { index, entry ->
                    CatalogEntryRow(
                        index = index,
                        count = visible.size,
                        entry = entry,
                        name = names[entry.key]?.takeIf(String::isNotBlank) ?: entry.name,
                        installedVersion = state.installed[entry.key],
                        updateVersion = state.updates[entry.key],
                        busy = state.busyKey == entry.key,
                        onInstall = { viewModel.install(entry) },
                        onUpdate = { viewModel.update(entry) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CatalogEntryRow(
    index: Int,
    count: Int,
    entry: SourceCatalogEntry,
    name: String,
    installedVersion: String?,
    updateVersion: String?,
    busy: Boolean,
    onInstall: () -> Unit,
    onUpdate: () -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    ReVeneraListItem(
        index = index,
        count = count,
        supporting = {
            Text(
                text = "标识：${entry.key} · ${entry.version}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailing = {
            when {
                busy -> ReVeneraLoadingIndicator(contained = true)
                updateVersion != null -> FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onUpdate() }) { Text("更新") }
                installedVersion != null -> Text(
                    text = "已安装",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(12.dp),
                )
                else -> FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onInstall() }) { Text("安装") }
            }
        },
    ) { Text(name, style = MaterialTheme.typography.titleSmallEmphasized) }
}
