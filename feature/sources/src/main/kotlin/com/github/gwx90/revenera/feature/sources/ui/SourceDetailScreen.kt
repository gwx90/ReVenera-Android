@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.sources.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraSwitch
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.feature.sources.domain.CallbackSetting
import com.github.gwx90.revenera.feature.sources.domain.InputSetting
import com.github.gwx90.revenera.feature.sources.domain.SelectOption
import com.github.gwx90.revenera.feature.sources.domain.SelectSetting
import com.github.gwx90.revenera.feature.sources.domain.SourceAccountConfig
import com.github.gwx90.revenera.feature.sources.domain.SourceSettingSpec
import com.github.gwx90.revenera.feature.sources.domain.SwitchSetting
import com.github.gwx90.revenera.feature.sources.domain.textOf

@Composable
internal fun SourceDetailActions(busy: Boolean, edit: () -> Unit, delete: () -> Unit) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SourceActionButton("编辑脚本", Icons.Filled.Create, busy, onClick = edit)
        SourceActionButton("删除", Icons.Filled.Delete, busy, destructive = true, onClick = delete)
    }
}

@Composable
private fun SourceActionButton(
    label: String,
    icon: ImageVector,
    busy: Boolean,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    FilledTonalButton(
        shapes = ButtonDefaults.shapes(),
        colors = if (destructive) {
            ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        } else ButtonDefaults.filledTonalButtonColors(),
        onClick = { haptics.tap(); onClick() },
        enabled = !busy,
    ) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

/** One source: dynamic settings, account login and the script editor. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceDetailRoute(
    sourceKey: String,
    onBack: () -> Unit,
    viewModel: SourceDetailViewModel = hiltViewModel(),
) {
    val haptics = LocalReVeneraHaptics.current
    LaunchedEffect(sourceKey) { viewModel.open(sourceKey) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    LaunchedEffect(state.deleted, state.message) { if (state.deleted && state.message == null) onBack() }

    var selectSpec by remember { mutableStateOf<SelectSetting?>(null) }
    var inputSpec by remember { mutableStateOf<InputSetting?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var webViewUrl by remember { mutableStateOf<String?>(null) }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(
                title = state.name.ifEmpty { "源设置" },
                onBack = onBack,
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (state.editing) {
            ScriptEditor(
                script = state.script,
                error = state.scriptError,
                busy = state.busy,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                onScriptChange = viewModel::updateScript,
                onSave = viewModel::saveScript,
                onCancel = viewModel::cancelEditing,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.busy) {
                    item { ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth()) }
                }
                if (state.missing) {
                    item {
                        Text(
                            text = "源不存在或已被删除。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                item {
                    SourceCard {
                        ReVeneraListItem(
                            index = 0, count = 1,
                            supporting = {
                                Text("标识：${state.key} · ${state.version}", style = MaterialTheme.typography.bodySmall)
                            },
                        ) { Text(state.name, style = MaterialTheme.typography.titleMediumEmphasized) }
                        Text(
                            text = state.sourceUrl,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        SourceDetailActions(state.busy, viewModel::startEditing) { confirmDelete = true }
                    }
                }
                if (state.specs.isNotEmpty()) {
                    item {
                        SourceSectionTitle("源设置")
                        state.specs.forEachIndexed { index, spec ->
                            key(spec.key) {
                                SettingRow(
                                    index = index,
                                    count = state.specs.size,
                                    spec = spec,
                                    value = state.values[spec.key],
                                    runningCallback = state.runningCallback,
                                    busy = state.busy,
                                    onSelect = { selectSpec = it },
                                    onOption = { viewModel.setSetting(spec, it) },
                                    onInput = { inputSpec = it },
                                    onSwitch = { target, checked -> viewModel.setSetting(target, checked) },
                                    onCallback = viewModel::runCallback,
                                )
                            }
                        }
                    }
                }
                state.account?.let { account ->
                    item(key = "account:${state.key}") {
                        AccountSection(
                            account = account,
                            loggedIn = state.loggedIn,
                            busy = state.busy,
                            sourceKey = state.key,
                            onLogin = viewModel::login,
                            onLoginWithCookies = viewModel::loginWithCookies,
                            onReLogin = viewModel::reLogin,
                            onLogout = viewModel::logout,
                            onWebViewLogin = { webViewUrl = it },
                        )
                    }
                }
            }
        }
    }

    selectSpec?.let { spec ->
        AlertDialog(
            onDismissRequest = { selectSpec = null },
            title = { Text(spec.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val current = (state.values[spec.key] ?: spec.defaultValue)?.toString()
                    spec.options.forEachIndexed { index, option ->
                        ReVeneraListItem(
                            index = index,
                            count = spec.options.size,
                            selected = option.value == current,
                            onClick = {
                                viewModel.setSetting(spec, option.value)
                                selectSpec = null
                            },
                            leading = { RadioButton(selected = option.value == current, onClick = null) },
                        ) { Text(option.text) }
                    }
                }
            },
            confirmButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); selectSpec = null }) { Text("关闭") }
            },
        )
    }

    inputSpec?.let { spec ->
        var draft by remember(spec.key) { mutableStateOf((state.values[spec.key] as? String) ?: spec.defaultValue) }
        val error = spec.validationError(draft)
        AlertDialog(
            onDismissRequest = { inputSpec = null },
            title = { Text(spec.title) },
            text = {
                ReVeneraTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { message -> { Text(message) } },
                )
            },
            confirmButton = {
                TextButton(
                    shapes = ButtonDefaults.shapes(),
                    onClick = {
                        haptics.tap()
                        viewModel.setSetting(spec, draft)
                        inputSpec = null
                    },
                    enabled = error == null,
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); inputSpec = null }) { Text("取消") }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除源") },
            text = { Text("确定删除 " + state.name + " 吗？") },
            confirmButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                    haptics.tap()
                    confirmDelete = false
                    viewModel.delete()
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); confirmDelete = false }) { Text("取消") }
            },
        )
    }

    webViewUrl?.let { url ->
        WebViewLoginDialog(
            url = url,
            onDismiss = { webViewUrl = null },
            isLogged = { pageUrl, title -> viewModel.checkWebViewLogin(pageUrl, title) },
            onCaptured = { pageUrl, cookieHeader, localStorage ->
                webViewUrl = null
                viewModel.completeWebViewLogin(pageUrl, cookieHeader, localStorage)
            },
        )
    }
}

// Keep the full picker for long labels and values that no longer match the script.
internal fun SelectSetting.inlineSelection(value: Any?): SelectOption? {
    if (options.size !in 2..3 || options.any { it.text.length > 8 }) return null
    val current = value?.toString() ?: defaultValue
    return options.singleOrNull { it.value == current }
}

@Composable
private fun SettingRow(
    index: Int,
    count: Int,
    spec: SourceSettingSpec,
    value: Any?,
    runningCallback: String?,
    busy: Boolean,
    onSelect: (SelectSetting) -> Unit,
    onOption: (String) -> Unit,
    onInput: (InputSetting) -> Unit,
    onSwitch: (SwitchSetting, Boolean) -> Unit,
    onCallback: (CallbackSetting) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    when (spec) {
        is SelectSetting -> {
            val selected = spec.inlineSelection(value)
            if (selected != null) {
                ReVeneraListItem(
                    index = index, count = count,
                    supporting = {
                        ReVeneraButtonGroup(
                            options = spec.options,
                            selected = selected,
                            onSelect = { onOption(it.value) },
                            label = { it.text },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                ) { Text(spec.title, style = MaterialTheme.typography.titleSmallEmphasized) }
            } else {
                ReVeneraListItem(
                    index = index, count = count,
                    supporting = { Text(spec.textOf(value), style = MaterialTheme.typography.bodySmall) },
                    trailing = { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null) },
                    onClick = { onSelect(spec) },
                ) { Text(spec.title, style = MaterialTheme.typography.titleSmallEmphasized) }
            }
        }
        is SwitchSetting -> ReVeneraListItem(
            index = index, count = count,
            trailing = {
                ReVeneraSwitch(
                    checked = (value as? Boolean) ?: spec.defaultValue,
                    onCheckedChange = { onSwitch(spec, it) },
                    enabled = !busy,
                )
            },
        ) { Text(spec.title, style = MaterialTheme.typography.titleSmallEmphasized) }
        is InputSetting -> ReVeneraListItem(
            index = index, count = count,
            supporting = {
                Text((value as? String).orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 1)
            },
            trailing = {
                IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); onInput(spec) }, enabled = !busy) {
                    Icon(Icons.Filled.Create, contentDescription = "修改")
                }
            },
        ) { Text(spec.title, style = MaterialTheme.typography.titleSmallEmphasized) }
        is CallbackSetting -> ReVeneraListItem(
            index = index, count = count,
            trailing = {
                FilledTonalButton(
                    shapes = ButtonDefaults.shapes(),
                    onClick = { haptics.tap(); onCallback(spec) },
                    enabled = !busy && runningCallback == null,
                ) {
                    Text(if (runningCallback == spec.key) "执行中" else spec.buttonText)
                }
            },
        ) { Text(spec.title, style = MaterialTheme.typography.titleSmallEmphasized) }
    }
}

private val BrowserIcon by lazy {
    ImageVector.Builder("Browser", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(4f, 3f)
            horizontalLineTo(20f)
            quadTo(22f, 3f, 22f, 5f)
            verticalLineTo(19f)
            quadTo(22f, 21f, 20f, 21f)
            horizontalLineTo(4f)
            quadTo(2f, 21f, 2f, 19f)
            verticalLineTo(5f)
            quadTo(2f, 3f, 4f, 3f)
            close()
            moveTo(4f, 9f)
            verticalLineTo(19f)
            horizontalLineTo(20f)
            verticalLineTo(9f)
            close()
            moveTo(8f, 5f)
            verticalLineTo(7f)
            horizontalLineTo(20f)
            verticalLineTo(5f)
            close()
        }
    }.build()
}

@Composable
internal fun AccountSection(
    account: SourceAccountConfig,
    loggedIn: Boolean,
    busy: Boolean,
    sourceKey: String,
    onLogin: (String, String) -> Unit,
    onLoginWithCookies: (List<String>) -> Unit,
    onReLogin: () -> Unit,
    onLogout: () -> Unit,
    onWebViewLogin: (String) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val uriHandler = LocalUriHandler.current
    SourceCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SourceSectionTitle(if (loggedIn) "已登录" else "登录")
            if (loggedIn) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SourceActionButton("重新登录", Icons.Filled.Refresh, busy, onClick = onReLogin)
                    SourceActionButton("退出登录", Icons.AutoMirrored.Filled.ExitToApp, busy, destructive = true, onClick = onLogout)
                }
            } else {
                var accountName by remember(sourceKey) { mutableStateOf("") }
                var password by remember(sourceKey) { mutableStateOf("") }
                val cookies = remember(sourceKey, account.cookieFields) {
                    mutableStateMapOf<String, String>().apply {
                        account.cookieFields.forEach { put(it, "") }
                    }
                }
                if (account.hasPasswordLogin) {
                    ReVeneraTextField(
                        value = accountName,
                        onValueChange = { accountName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("账号") },
                        singleLine = true,
                    )
                    ReVeneraTextField(
                        value = password,
                        onValueChange = { password = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }
                account.cookieFields.forEach { field ->
                    ReVeneraTextField(
                        value = cookies[field].orEmpty(),
                        onValueChange = { cookies[field] = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(field) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (account.hasPasswordLogin) {
                        SourceActionButton("登录", Icons.Filled.AccountCircle, busy) { onLogin(accountName, password) }
                    }
                    if (account.hasCookieLogin) {
                        SourceActionButton("用 Cookie 登录", Icons.Filled.Lock, busy) {
                            onLoginWithCookies(account.cookieFields.map { cookies[it].orEmpty() })
                        }
                    }
                }
                val loginWebsite = account.loginWebsite
                if (account.hasWebViewLogin && loginWebsite != null) {
                    SourceActionButton("浏览器登录", BrowserIcon, busy) { onWebViewLogin(loginWebsite) }
                }
                val registerWebsite = account.registerWebsite
                if (registerWebsite != null) {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); runCatching { uriHandler.openUri(registerWebsite) } }) {
                        Text("注册账号")
                    }
                }
            }
        }
    }
}

@Composable
private fun ScriptEditor(
    script: String,
    error: String?,
    busy: Boolean,
    modifier: Modifier,
    onScriptChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    Column(
        modifier = modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (busy) ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth())
        error?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        ReVeneraTextField(
            label = { Text("编辑脚本") },
            value = script,
            onValueChange = onScriptChange,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            textStyle = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
            ),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onSave() }, enabled = !busy) { Text("保存并重新加载") }
            OutlinedButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onCancel() }) { Text("取消") }
        }
    }
}
