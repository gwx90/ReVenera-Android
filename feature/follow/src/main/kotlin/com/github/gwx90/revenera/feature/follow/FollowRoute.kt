@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.follow

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.ComicGridSpec
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuAction
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuOption
import com.github.gwx90.revenera.core.designsystem.ReVeneraSwitch
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.model.FollowBook
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.feature.library.ui.ComicTile
import com.github.gwx90.revenera.feature.library.ui.RemovalFab
import com.github.gwx90.revenera.feature.library.ui.SwipeRemoval
import com.github.gwx90.revenera.feature.library.ui.rememberRemovalTimeout
import com.github.gwx90.revenera.feature.library.ui.rememberUndoAnchor

@Composable
fun FollowRoute(
    onBack: () -> Unit,
    onOpenComic: OpenComic,
) {
    FollowContent(hiltViewModel(), onBack, onOpenComic)
}

@Composable
internal fun FollowContent(vm: FollowViewModel, onBack: () -> Unit, onOpenComic: OpenComic) {
    val haptics = LocalReVeneraHaptics.current
    val config by vm.config.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val report by vm.report.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val books by vm.books.collectAsStateWithLifecycle()
    val unread by vm.unread.collectAsStateWithLifecycle()
    val limit by vm.limit.collectAsStateWithLifecycle()
    val grid = rememberLazyGridState()
    val anchor = rememberUndoAnchor(grid, books.firstOrNull()?.itemKey, config.folder, unread)
    val timeout = rememberRemovalTimeout()
    var showOptions by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message, showOptions) {
        if (!showOptions) message?.let {
            snackbar.showSnackbar(it)
            vm.message.compareAndSet(it, null)
        }
    }
    val refresh = rememberPullToRefreshState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(
                title = "追更",
                scrollBehavior = scrollBehavior,
                onBack = onBack,
                actions = {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); vm.check() }, enabled = config.folder != null) {
                        Text(if (progress == null) "立即检查" else "取消检查")
                    }
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); showOptions = true }) {
                        Icon(Icons.Default.Settings, "追更设置")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = { RemovalFab(vm.removal) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = vm.isRefreshing,
            onRefresh = vm::refresh,
            enabled = config.folder != null && (progress == null || vm.isRefreshing),
            modifier = Modifier.fillMaxSize().padding(padding),
            state = refresh,
            indicator = {
                PullToRefreshDefaults.LoadingIndicator(refresh, vm.isRefreshing, Modifier.align(Alignment.TopCenter))
            },
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    modifier = Modifier.fillMaxSize(),
                    state = grid,
                    columns = GridCells.Fixed(ComicGridSpec.brief(maxWidth).columns),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column {
                            val running = progress
                            val hasStatus = running != null || config.folder != null
                            ReVeneraListItem(0, if (hasStatus) 2 else 1) { FolderPicker(vm, config.folder) }
                            if (running != null) {
                                ReVeneraListItem(
                                    1, 2, leading = if (vm.isRefreshing) null else ({ ReVeneraLoadingIndicator() }),
                                ) {
                                    Text("检查中  ${running.done}/${running.total}  ·  更新 ${running.updated} 本")
                                }
                            } else if (config.folder != null) {
                                ReVeneraListItem(1, 2) {
                                    Text(report?.message ?: "首次检查记录更新日期，之后有更新时标新")
                                }
                            }
                            Row {
                                ReVeneraButtonGroup(
                                    options = listOf(true, false),
                                    selected = unread,
                                    onSelect = { vm.unread.value = it },
                                    label = { if (it) "有更新" else "全部漫画" },
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    shapes = ButtonDefaults.shapes(),
                                    onClick = { haptics.tap(); config.folder?.let(vm::readAll) },
                                    enabled = config.folder != null,
                                ) {
                                    Text("全部已读")
                                }
                            }
                        }
                    }
                    if (books.isEmpty() && config.folder != null) item(span = { GridItemSpan(maxLineSpan) }) {
                        ReVeneraEmptyState(title = if (unread) "暂无更新" else "收藏夹为空")
                    }
                    items(books.take(limit), key = { it.itemKey }) { book ->
                        val cover = remember(book, unread) { FollowCover(book, unread) }
                        SwipeRemoval(
                            onRemove = { vm.remove(book, timeout, anchor) },
                            modifier = Modifier.animateItem(
                                fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                            ),
                        ) {
                            ComicTile(
                                book.coverPath, book.sourceKey, book.comicId, book.name,
                                sharedKey = cover.sharedKey,
                                onClick = { cover.open(vm::read, onOpenComic) },
                                subtitle = (if (book.hasNewUpdate) "新 · " else "") + (book.lastUpdateTime ?: "暂无日期"),
                            )
                        }
                    }
                    if (books.size > limit) item(span = { GridItemSpan(maxLineSpan) }) {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); vm.limit.value += 100 }) { Text("加载更多") }
                    }
                }
            }
        }
    }
    if (showOptions) FollowOptions(vm, config) { showOptions = false }
}

// Marking an update read can remove its row. Navigate with the same snapshot used by the tile.
internal class FollowCover(private val book: FollowBook, unread: Boolean) {
    private val section = if (unread) "follow.unread" else "follow.all"
    val sharedKey = sharedCoverKey("$section:${book.folderName}", book.sourceKey, book.comicId)

    fun open(markRead: (FollowBook) -> Unit, onOpenComic: OpenComic) {
        markRead(book)
        onOpenComic(book.sourceKey, book.comicId, book.name, book.coverPath, sharedKey)
    }
}

@Composable
private fun FolderPicker(vm: FollowViewModel, folder: String?) {
    val haptics = LocalReVeneraHaptics.current
    val folders by vm.folders.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); expanded = true }, enabled = folders.isNotEmpty()) {
            Text(folder ?: if (folders.isEmpty()) "请先创建本地收藏夹" else "选择追更收藏夹")
        }
        ReVeneraMenu(expanded, { expanded = false }) {
            for (name in folders) ReVeneraMenuOption(
                text = name, selected = folder == name,
                onClick = {
                    expanded = false
                    if (folder != name) vm.select(name)
                },
            )
            if (folder != null) ReVeneraMenuAction("停止追更此夹", {
                expanded = false
                vm.select(null)
            })
        }
    }
}

private const val NOTIFICATIONS_DENIED = "通知权限未授予，仍可在追更页查看更新"

@Composable
internal fun FollowOptions(vm: FollowViewModel, config: FollowConfig, close: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    val prefs = config.policy
    val message by vm.message.collectAsStateWithLifecycle()
    val serverMode = vm.gateway.serverMode
    // Disconnect returns the policy to local, but keeps the invitation form open for switching servers.
    var panel by rememberSaveable { mutableStateOf(prefs.mode) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) vm.message.compareAndSet(NOTIFICATIONS_DENIED, null) else vm.message.value = NOTIFICATIONS_DENIED
    }
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("追更设置", style = MaterialTheme.typography.titleLargeEmphasized)
            message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            ReVeneraButtonGroup(
                options = listOf(FollowMode.LOCAL, serverMode),
                selected = panel,
                onSelect = { mode ->
                    panel = mode
                    vm.policy { it.copy(mode = mode) }
                },
                label = { mode ->
                    when (mode) {
                        FollowMode.LOCAL -> "本机检查"
                        FollowMode.SELF_HOSTED -> "自建服务器"
                        FollowMode.PRIVATE_FCM -> "私人 FCM"
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (panel == FollowMode.LOCAL) {
                Option("定期检查", prefs.localEnabled) { enabled ->
                    vm.policy { it.copy(localEnabled = enabled) }
                    if (enabled) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                if (prefs.mode == FollowMode.LOCAL) Text("当前使用本机检查，配对后切换到新服务器。")
                ServerOptions(vm, config) { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
            if (panel == FollowMode.LOCAL && prefs.localEnabled || panel == FollowMode.SELF_HOSTED) {
                var choosing by remember { mutableStateOf(false) }
                Box {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); choosing = true }) {
                        Text("每 ${prefs.intervalHours} 小时检查一次")
                    }
                    ReVeneraMenu(choosing, { choosing = false }) {
                        for (hour in 1..24) ReVeneraMenuOption(
                            text = "$hour 小时", selected = prefs.intervalHours == hour,
                            onClick = {
                                choosing = false
                                vm.policy { it.copy(intervalHours = hour) }
                            },
                        )
                    }
                }
                Option("定期检查仅用非计费 Wi-Fi", prefs.wifiOnly) { wifi -> vm.policy { it.copy(wifiOnly = wifi) } }
                Text("电量不足时暂停定期检查", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }, modifier = Modifier.align(Alignment.End)) { Text("完成") }
        }
    }
}

@Composable
private fun Option(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    ReVeneraListItem(
        0, 1,
        modifier = Modifier.toggleable(checked, role = Role.Switch) { haptics.select(); change(it) },
        trailing = { ReVeneraSwitch(checked, onCheckedChange = null) },
    ) { Text(label) }
}

@Composable
private fun ServerOptions(vm: FollowViewModel, config: FollowConfig, requestPermission: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    val paired = config.installation
    val busy by vm.pairing.collectAsStateWithLifecycle()
    val fcm = vm.gateway.serverMode == FollowMode.PRIVATE_FCM
    if (paired == null) {
        var invite by vm.pendingInvite
        var document by vm.pendingDocument
        val scan = rememberLauncherForActivityResult(vm.gateway.scanner) { raw ->
            if (raw != null && raw.length <= 1024) invite = raw
        }
        val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) document = uri
        }
        val preview = remember(invite) {
            if (invite.isBlank() || invite.toByteArray().size > 1024) null
            else runCatching { vm.gateway.parseInvite(invite) }.getOrNull()
        }
        if (fcm) TextButton(
            shapes = ButtonDefaults.shapes(),
            enabled = !busy,
            onClick = { haptics.tap(); open.launch(arrayOf("application/json", "text/plain")) },
        ) {
            Text(if (document == null) "选择 google-services.json" else "已选择配置，点击重选")
        }
        ReVeneraTextField(
            value = invite,
            enabled = !busy,
            onValueChange = { if (it.length <= 1024) invite = it },
            label = { Text("粘贴一次性邀请") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            isError = invite.isNotBlank() && preview == null,
        )
        preview?.let { Text("即将配对 ${it.endpoint}") }
        Row {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); scan.launch(Unit) }, enabled = !busy) { Text("扫码") }
            TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                haptics.tap()
                preview?.let(vm::pair)
                requestPermission()
            }, enabled = !busy && preview != null && (!fcm || document != null)) {
                Text(if (busy) "正在配对" else "确认配对")
            }
        }
        return
    }

    val report by vm.report.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val connected = config.unifiedPushConnected(connection)
    if (!fcm) {
        Option("UnifiedPush", config.policy.unifiedPush) { on -> vm.policy { it.copy(unifiedPush = on) } }
        Text(if (connected) "推送已连接，定期同步兜底" else "UnifiedPush 未连接，当前使用定期同步。请先启用并连接分发器再测试。")
    }
    val ready = config.policy.mode == vm.gateway.serverMode && (fcm || connected)
    key(paired, ready) {
        TestNotificationButton(vm, paired, enabled = ready && !busy)
    }
    Text("仅向已配对服务器发送授权源的漫画编号，去重后最多 500 本。哔卡还会发送登录令牌。")
    for (source in FollowSource.entries) {
        val granted = source in config.permissions
        val status = if (granted) report?.sources?.get(source) ?: "已授权" else "未授权"
        Option("${source.zh} · $status", granted) { vm.authorize(paired, source, it) }
        if (source == FollowSource.COPY && granted) {
            Option("另行允许发送拷贝漫画登录令牌", config.copySession) { vm.allowCopySession(paired, it) }
        }
    }
    val unconfirmed by vm.unconfirmedUnpair.collectAsStateWithLifecycle()
    if (unconfirmed == paired) {
        var confirm by remember(paired) { mutableStateOf(false) }
        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); confirm = true }, enabled = !busy) { Text("仅清除本机配对") }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("仅清除本机配对？") },
            text = { Text("远端注销未确认。旧服务器可能仍保留订阅和登录令牌。清除后无法再用此配对注销，请在旧服务器或漫画源撤销授权。") },
            confirmButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                    haptics.tap()
                    confirm = false
                    vm.unpairLocal(paired)
                }) { Text("确认清除") }
            },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); confirm = false }) { Text("取消") } },
        )
    }
    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); vm.unpair(paired) }, enabled = !busy) {
        Text(if (unconfirmed == paired) "重试解除配对" else "解除配对")
    }
}

@Composable
private fun TestNotificationButton(vm: FollowViewModel, paired: String, enabled: Boolean) {
    val haptics = LocalReVeneraHaptics.current
    val context = LocalContext.current
    var hint by remember { mutableStateOf<String?>(null) }
    DisposableEffect(vm) { onDispose { vm.cancelTest() } }

    fun sendIfAllowed(granted: Boolean) {
        vm.message.compareAndSet(NOTIFICATIONS_DENIED, null)
        val manager = context.getSystemService(NotificationManager::class.java)
        hint = when {
            !granted || manager?.areNotificationsEnabled() != true -> "请在系统设置中允许应用发送通知"
            manager.getNotificationChannel("follow.updates")?.importance == NotificationManager.IMPORTANCE_NONE ->
                "请在系统设置中开启「漫画追更」通知渠道"
            else -> null
        }
        if (enabled && hint == null) vm.sendTest(paired)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), ::sendIfAllowed)
    FilledTonalButton(
        shapes = ButtonDefaults.shapes(),
        enabled = enabled && !vm.sendingTest,
        onClick = {
            haptics.tap()
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                sendIfAllowed(true)
            } else {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
    ) { Text(if (vm.sendingTest) "正在发送…" else "发送测试通知") }
    (hint ?: vm.testMessage)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
}
