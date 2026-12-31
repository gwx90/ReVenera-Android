@file:OptIn(ExperimentalMaterial3Api::class)

package com.github.gwx90.revenera.feature.home.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.github.gwx90.revenera.core.designsystem.HomeEditActions
import com.github.gwx90.revenera.core.designsystem.LocalHomeEditBridge
import kotlinx.coroutines.flow.first

@Composable
internal fun HomeEditControls(
    editor: HomeLayoutEditor,
    layout: HomeLayoutState,
    modules: Map<String, HomeModule>,
    begin: () -> Unit,
) {
    val bridge = LocalHomeEditBridge.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycle == Lifecycle.State.RESUMED
    val request = bridge?.requestId
    LaunchedEffect(request, resumed) {
        if (request != null && resumed) {
            // Retry a previous failure once. A failure during this request releases the tab.
            editor.retryRead()
            val result = editor.state.first { it.saved != null || it.readFailed }
            if (result.saved != null) begin()
            bridge.consume(request)
        }
    }

    val draft = layout.draft ?: return
    val canEdit = layout.phase == EditPhase.EDITING
    val addable = draft.addableIds
    val duplicates = draft.duplicableIds
    val canAdd = canEdit && (addable.isNotEmpty() || duplicates.isNotEmpty())
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(canAdd) { if (!canAdd) adding = false }
    val actions = remember(editor, canAdd, layout.navigationBlocked) {
        HomeEditActions(
            canAdd = canAdd, saving = layout.navigationBlocked,
            onReset = { editor.edit { it.restoreDefaults() } },
            onAdd = { if (canAdd) adding = true },
            onDone = { editor.save() },
            onCancel = { editor.discard() },
        )
    }
    DisposableEffect(bridge, actions) {
        bridge?.publish(actions)
        onDispose { bridge?.publish(null) }
    }
    BackHandler(enabled = resumed && !adding) { editor.discard() }
    if (adding && canAdd) {
        ModalBottomSheet(onDismissRequest = { adding = false }) {
            Text("添加模块", Modifier.padding(20.dp), style = MaterialTheme.typography.titleLarge)
            LazyColumn {
                items(addable, key = { it }) { id ->
                    val descriptor = modules.getValue(id).descriptor
                    Text(
                        descriptor.title(),
                        Modifier.fillMaxWidth().clickable {
                            editor.edit { it.setHidden(id, false) }
                            adding = false
                        }.padding(20.dp),
                    )
                }
                items(duplicates, key = { "copy:$it" }) { id ->
                    Text("再添加一份 $id", Modifier.fillMaxWidth().clickable {
                        editor.edit { it.addCopy(id) }
                        adding = false
                    }.padding(20.dp))
                }
            }
        }
    }

    when (layout.phase) {
        EditPhase.CONFLICT -> AlertDialog(
            onDismissRequest = editor::discard,
            properties = DialogProperties(dismissOnClickOutside = false),
            title = { Text("首页布局已更改") },
            text = { Text("刷新基线可保留草稿，再点完成覆盖最新布局。重载会放弃草稿。") },
            confirmButton = {
                TextButton(onClick = { editor.resolveConflict(keepDraft = true) }) { Text("刷新基线") }
            },
            dismissButton = {
                TextButton(onClick = { editor.resolveConflict(keepDraft = false) }) { Text("重载") }
            },
        )
        EditPhase.READ_ONLY -> AlertDialog(
            onDismissRequest = editor::discard,
            title = { Text("无法保存首页布局") },
            text = { Text(layout.message ?: "此布局由更高版本保存，请更新应用。") },
            confirmButton = { TextButton(onClick = editor::discard) { Text("退出编辑") } },
        )
        else -> Unit
    }
}
