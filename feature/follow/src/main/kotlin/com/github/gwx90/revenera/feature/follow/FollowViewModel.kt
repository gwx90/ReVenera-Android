package com.github.gwx90.revenera.feature.follow

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.FollowBook
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowPreferences
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowTestResult
import com.github.gwx90.revenera.feature.library.ui.RemovalController
import com.github.gwx90.revenera.feature.library.ui.UndoAnchor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class FollowViewModel @Inject constructor(
    private val settings: AppSettingsStore,
    private val implicit: ImplicitDataStore,
    private val favorites: LocalFavoritesRepository,
    private val updates: FollowUpdatesRepository,
    val gateway: FollowPushGateway,
) : ViewModel() {
    private val started = SharingStarted.WhileSubscribed(5_000)
    val config = updates.configuration.stateIn(viewModelScope, started, FollowConfig())
    val sourceNames = updates.sourceNames.stateIn(viewModelScope, started, emptyMap())
    val connection = gateway.connection.stateIn(viewModelScope, started, FollowConnection())
    val folders = favorites.observeFolders().map { folders -> folders.map { it.folderName } }
        .stateIn(viewModelScope, started, emptyList())
    val progress = updates.progress
    var isRefreshing by mutableStateOf(false)
        private set
    val report = combine(config, updates.report) { current, last ->
        last?.takeIf { it.first.inputs() == current.inputs() || it.first.inputs() == current.remoteInputs() }?.second
    }.stateIn(viewModelScope, started, null)
    val message = MutableStateFlow<String?>(null)
    val pairing = MutableStateFlow(false)
    private var testJob: Job? = null
    var sendingTest by mutableStateOf(false)
        private set
    var testMessage by mutableStateOf<String?>(null)
        private set

    // The privacy gate can dispose the whole form. Keep secrets only for this back-stack entry.
    val pendingInvite = mutableStateOf("")
    val pendingDocument = mutableStateOf<Uri?>(null)
    val unconfirmedUnpair = MutableStateFlow<String?>(null)
    val removal = RemovalController(RemovalController.Target.FAVORITES)
    val unread = MutableStateFlow(true)
    val limit = MutableStateFlow(100)
    val books = combine(config.map { it.folder }.distinctUntilChanged(), unread, limit) { folder, onlyNew, count ->
        folder?.let { favorites.observeFollowing(it, onlyNew, count + 1) } ?: flowOf(emptyList())
    }.flatMapLatest { it }.combine(removal.hidden) { page, hidden ->
        page.filterNot { it.itemKey in hidden }
    }.stateIn(viewModelScope, started, emptyList())

    private fun save(block: suspend () -> Unit) {
        viewModelScope.launch {
            tryFollow { block() }.onFailure { message.value = "保存失败，请重试" }
        }
    }

    fun select(folder: String?) = save {
        updates.cancel()
        settings.update { it.copy(followUpdatesFolder = folder) }
        limit.value = 100
    }

    fun policy(change: (FollowPreferences) -> FollowPreferences) = save { updates.updatePolicy(change) }

    // Switching to local mode may race a queued opt-out. Only granting access requires remote mode.
    private fun changeGrant(installation: String, enabled: Boolean, change: suspend () -> Unit) = save {
        updates.withPair(installation) { if (!enabled || it.remote) change() }
    }

    fun enableLocalSource(key: String, enabled: Boolean) = save {
        implicit.setLocalFollowSourceEnabled(key, enabled)
    }

    fun authorize(installation: String, source: FollowSource, enabled: Boolean) =
        changeGrant(installation, enabled) { implicit.setFollowSource(installation, source, enabled) }

    suspend fun discover(installation: String) = updates.discover(installation)

    fun dynamicSource(installation: String, key: String, enabled: Boolean) =
        changeGrant(installation, enabled) { implicit.setDynamicFollowSource(installation, key, enabled) }

    fun credential(installation: String, key: String, enabled: Boolean) =
        changeGrant(installation, enabled) { implicit.setFollowCredential(installation, key, enabled) }

    fun allowCopySession(installation: String, enabled: Boolean) =
        changeGrant(installation, enabled) { implicit.setPrivateFollowCopySession(installation, enabled) }

    fun pair(invite: FollowPairing) = changePairing {
        updates.pair(invite, pendingDocument.value)
        pendingInvite.value = ""
        pendingDocument.value = null
    }

    fun unpair(installation: String) = changePairing(installation) { updates.unpair(installation) }

    fun unpairLocal(installation: String) {
        if (unconfirmedUnpair.value == installation) changePairing { updates.unpairLocal(installation) }
    }

    private fun changePairing(remoteUnpair: String? = null, block: suspend () -> Unit) {
        if (!pairing.compareAndSet(false, true)) return
        cancelTest()
        message.value = null
        viewModelScope.launch {
            try {
                tryFollow { block() }.onSuccess { unconfirmedUnpair.value = null }.onFailure {
                    message.value = when {
                        remoteUnpair != null -> {
                            unconfirmedUnpair.value = remoteUnpair
                            "远端注销未确认，本机配对和授权已保留。可重试解除配对，或仅清除本机配对。"
                        }
                        unconfirmedUnpair.value != null -> "清除本机配对失败，请重试"
                        else -> "配对操作失败，请核对邀请、配置和网络后重试"
                    }
                }
            } finally {
                pairing.value = false
            }
        }
    }

    fun sendTest(installation: String) {
        if (sendingTest || pairing.value) return
        testMessage = null
        sendingTest = true
        testJob = viewModelScope.launch {
            try {
                val result = tryFollow { updates.sendTest(installation) }.getOrNull()
                ensureActive()
                testMessage = when (result) {
                    FollowTestResult.SENT -> "已发送，请检查系统通知"
                    FollowTestResult.UNAVAILABLE -> if (gateway.serverMode == FollowMode.PRIVATE_FCM) {
                        "FCM 通道尚未就绪，请先同步订阅"
                    } else {
                        "服务器尚未连接 UnifiedPush，请检查分发器并同步订阅"
                    }
                    FollowTestResult.RATE_LIMITED -> "发送过于频繁，请在 10 秒后重试"
                    FollowTestResult.UPSTREAM_FAILED -> "推送服务发送失败，请稍后重试"
                    null -> "无法连接追更服务器，请检查网络与配对状态"
                }
            } finally {
                sendingTest = false
            }
        }
    }

    fun cancelTest() {
        testJob?.cancel()
        testMessage = null
    }

    fun check() {
        if (progress.value != null) updates.cancel() else refresh()
    }

    // A repeated pull must never act as the toolbar's explicit cancel action.
    fun refresh() {
        val current = config.value
        if (current.folder == null || isRefreshing || progress.value != null) return
        viewModelScope.launch {
            isRefreshing = true
            try {
                updates.check(CheckReason.MANUAL, current)
            } finally {
                isRefreshing = false
            }
        }
    }

    fun readAll(folder: String) = save { favorites.markAllFollowRead(folder) }

    fun read(book: FollowBook) {
        if (book.hasNewUpdate) save { favorites.markFollowRead(book) }
    }

    fun remove(book: FollowBook, timeout: Long, anchor: UndoAnchor? = null) {
        removal.stage(setOf(book.itemKey), timeout, anchor = anchor) { favorites.removeFollow(book) }
    }
}
