@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.favorites.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
internal class FolderSyncViewModel @Inject constructor(
    private val db: ReVeneraDatabase,
    private val manager: ComicSourceManager,
) : ViewModel() {
    suspend fun linkedSource(name: String): String? {
        val key = db.favoriteDao().findFolder(name)?.syncSourceKey ?: return null
        return manager.find(key)?.name ?: key
    }

    suspend fun sync(name: String, limit: Int?, remote: RemoteFavorites?, folder: String?): Int =
        withContext(Dispatchers.IO) {
            val existing = db.favoriteDao().findFolder(name)
            val api = remote ?: run {
                val source = manager.initialize().find { it.key == existing?.syncSourceKey }
                    ?: error("Missing linked source")
                RemoteFavorites(source)
            }
            val sourceKey = api.source.key
            val id = if (remote == null && api.multi) requireNotNull(existing?.syncSourceFolder) else folder
            // Older imports use an empty id for single-folder sources.
            val link = id ?: if (existing == null) sourceKey else existing.syncSourceFolder.orEmpty()
            if (existing != null && (existing.syncSourceKey != sourceKey || existing.syncSourceFolder.orEmpty() != link)) {
                throw FolderSyncConflict()
            }
            if (id == null && link.isNotEmpty() && link != sourceKey) throw FolderSyncConflict()
            var create = remote != null && existing == null
            syncFavoritePages(limit, api.cursor, api.oldestFirst, { page, token ->
                check(manager.find(sourceKey) === api.source)
                api.page(id, page, token)
            }) { comics ->
                db.appendFavorites(name, sourceKey, link, create, comics).also { create = false }
            }
        }
}

@Composable
fun FolderSyncDialog(folderName: String, onDismiss: () -> Unit) {
    key(folderName) { FolderSyncEditor(folderName, null, null, onDismiss) }
}

@Composable
internal fun FolderSyncEditor(
    folderName: String,
    remote: RemoteFavorites?,
    folder: String?,
    onDismiss: () -> Unit,
    vm: FolderSyncViewModel = hiltViewModel(),
) {
    val haptics = LocalReVeneraHaptics.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(folderName) }
    var pages by remember { mutableStateOf("1") }
    var all by remember { mutableStateOf(remote != null) }
    var busy by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf<Int?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val source by produceState(remote?.source?.name, folderName, remote) {
        if (remote == null) {
            try {
                value = vm.linkedSource(folderName)
                if (value == null) failure = "此收藏夹尚未关联漫画源。请从网络收藏页转为新的本地收藏夹。"
            } catch (error: Exception) {
                failure = error.favoriteMessage()
            }
        }
    }
    val editable = !busy && added == null && source != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (remote == null) "同步「$folderName」" else "转为本地收藏夹") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                source?.let { Text("漫画源 · $it") }
                if (remote != null) {
                    ReVeneraTextField(
                        value = name, onValueChange = { name = it }, enabled = editable, singleLine = true,
                        label = { Text("本地收藏夹名称") },
                    )
                }
                Text("仅追加新漫画，保留已有收藏。按页保存，中断后可重新同步。")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(all, { haptics.select(); all = it }, enabled = editable)
                    Text("全部页面")
                }
                if (!all) {
                    ReVeneraTextField(
                        value = pages, onValueChange = { pages = it }, singleLine = true, enabled = editable,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text("同步页数（1–200）") },
                    )
                }
                if (busy) ReVeneraLoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                failure?.let { Text(it) }
                added?.let { Text("同步完成，新增 $it 本") }
            }
        },
        confirmButton = {
            if (added != null) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onDismiss() }) { Text("完成") }
            } else {
                val limit = pages.toIntOrNull()?.takeIf { it in 1..200 }
                TextButton(shapes = ButtonDefaults.shapes(), enabled = editable && name.isNotBlank() && (all || limit != null), onClick = {
                    haptics.tap()
                    busy = true
                    failure = null
                    scope.launch {
                        try {
                            added = vm.sync(if (remote == null) name else name.trim(), if (all) null else limit, remote, folder)
                        } catch (error: Exception) {
                            failure = error.favoriteMessage()
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("同步") }
            }
        },
        dismissButton = {
            if (added == null) TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onDismiss() }) { Text("取消") }
        },
    )
}
