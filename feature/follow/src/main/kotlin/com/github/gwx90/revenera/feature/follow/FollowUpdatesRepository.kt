package com.github.gwx90.revenera.feature.follow

import android.net.Uri
import android.os.SystemClock
import com.github.gwx90.revenera.core.common.di.IoDispatcher
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.FollowBook
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowPreferences
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSyncState
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.details.data.loadDetails
import dagger.Lazy
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class FollowConfig(
    val folder: String? = null,
    val policy: FollowPreferences = FollowPreferences(),
    val installation: String? = null,
    val permissions: Set<FollowSource> = emptySet(),
    val copySession: Boolean = false,
) {
    val remote get() = policy.mode != FollowMode.LOCAL && installation != null
    val subscribed get() = remote && folder != null && permissions.isNotEmpty()
    fun unifiedPushConnected(connection: FollowConnection) = policy.unifiedPush && installation != null &&
        connection.installation == installation && connection.unifiedPushActive

    val periodic get() = folder != null && when (policy.mode) {
        FollowMode.LOCAL -> policy.localEnabled
        FollowMode.SELF_HOSTED -> subscribed
        FollowMode.PRIVATE_FCM -> false
    }
}

internal enum class CheckReason { MANUAL, PERIODIC, PUSH, SUBSCRIPTIONS }

internal data class FollowProgress(val done: Int = 0, val total: Int = 0, val updated: Int = 0, val failed: Int = 0)

internal data class FollowReport(
    val state: FollowSyncState,
    val message: String,
    val sources: Map<FollowSource, String> = emptyMap(),
)

@Singleton
class FollowUpdatesRepository @Inject constructor(
    private val favorites: LocalFavoritesRepository,
    private val settings: AppSettingsStore,
    private val implicit: ImplicitDataStore,
    private val manager: Lazy<ComicSourceManager>,
    private val gateway: FollowPushGateway,
    private val notifier: FollowNotifier,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val folder = settings.settings.map { it.followUpdatesFolder }.distinctUntilChanged().flatMapLatest { name ->
        if (name == null) flowOf(null) else favorites.observeFolderExists(name).map { exists -> name.takeIf { exists } }
    }

    internal val configuration = combine(folder, implicit.data, gateway.connection) { selected, data, connection ->
        val id = connection.installation?.takeIf { it.isNotBlank() }
        val permissions = data.enabledFollowSources(id).mapNotNullTo(mutableSetOf(), FollowSource::fromKey)
        FollowConfig(selected, data.follow, id, permissions, data.allowCopySession(id))
    }.distinctUntilChanged()

    // Recreating a folder with the same name must not opt its new contents into server sync.
    internal suspend fun forgetDeletedFolder() {
        val name = settings.current().followUpdatesFolder ?: return
        if (!favorites.observeFolderExists(name).first()) {
            settings.update { if (it.followUpdatesFolder == name) it.copy(followUpdatesFolder = null) else it }
        }
    }

    private val lock = Mutex()
    private val progressState = MutableStateFlow<FollowProgress?>(null)
    private val reportState = MutableStateFlow<Pair<FollowConfig, FollowReport>?>(null)
    internal val progress = progressState.asStateFlow()
    internal val report = reportState.asStateFlow()
    @Volatile private var active: Job? = null
    private var lastTest: Pair<String, Long>? = null

    internal fun cancel() = active?.cancel()

    internal suspend fun sendTest(installation: String): FollowTestResult = withContext(io) {
        lock.withLock {
            val config = configuration.first()
            if (!config.remote || config.installation != installation || config.policy.mode != gateway.serverMode) {
                return@withLock FollowTestResult.UNAVAILABLE
            }
            if (config.policy.mode == FollowMode.SELF_HOSTED && !config.unifiedPushConnected(gateway.connection.first())) {
                return@withLock FollowTestResult.UNAVAILABLE
            }

            // Share the cooldown across screen re-entry, but never across pairings.
            val now = SystemClock.elapsedRealtime()
            lastTest?.let { (id, sentAt) ->
                if (id == installation && now - sentAt < 10_000L) return@withLock FollowTestResult.RATE_LIMITED
            }
            active = coroutineContext.job
            try {
                coroutineContext.ensureActive()
                lastTest = installation to now
                val result = gateway.sendTest(installation)
                ensureCurrent(config)
                result
            } finally {
                active = null
            }
        }
    }

    internal suspend fun pair(invite: FollowPairing, googleServices: Uri?) = withContext(io) {
        if (gateway.serverMode == FollowMode.PRIVATE_FCM) requireNotNull(googleServices)
        lock.withLock {
            val id = invite.confirm(googleServices)
            withContext(NonCancellable) { implicit.resetFollowPairing(id, gateway.serverMode) }
        }
    }

    internal suspend fun unpair(id: String) = disconnect(id) { gateway.unsubscribe(id, forget = true) }

    internal suspend fun unpairLocal(id: String) = disconnect(id) { gateway.forgetLocal(id) }

    private suspend fun disconnect(id: String, release: suspend () -> Unit) = withContext(io) {
        cancel()
        lock.withLock {
            release()
            withContext(NonCancellable) { implicit.resetFollowPairing(id, FollowMode.LOCAL) }
        }
    }

    internal suspend fun pendingRevocation(config: FollowConfig): String? =
        config.installation?.let { implicit.pendingFollowRevocation(it) }

    private suspend fun removeSubscriptions(id: String, revision: String?) {
        gateway.unsubscribe(id, forget = false)
        if (revision != null) implicit.confirmFollowRevocation(id, revision)
    }

    // Each check owns a child job. A new folder, policy or grant cancels both queued and in-flight work.
    internal suspend fun check(reason: CheckReason, expected: FollowConfig? = null): FollowReport? = withContext(io) {
        val config = expected ?: configuration.first()
        if (reason == CheckReason.PERIODIC && !config.periodic ||
            reason == CheckReason.PUSH && !config.subscribed ||
            reason == CheckReason.SUBSCRIPTIONS && config.installation == null
        ) return@withContext null
        val generation = coroutineContext.job
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            configuration.first { it != config }
            generation.cancel()
        }
        try {
            lock.withLock {
                val revocation = pendingRevocation(config)
                if (configuration.first() != config) return@withLock null
                active = generation
                progressState.value = FollowProgress()
                try {
                    val result = tryFollow {
                        val reconcile = reason == CheckReason.SUBSCRIPTIONS || (config.remote && revocation != null)
                        when {
                            reconcile && !config.subscribed -> {
                                removeSubscriptions(requireNotNull(config.installation), revocation)
                                FollowReport(FollowSyncState.REMOVED, "已取消服务器订阅")
                            }
                            config.folder == null -> FollowReport(FollowSyncState.LOCAL, "请选择追更收藏夹")
                            config.policy.mode == FollowMode.LOCAL -> checkLocal(config.folder)
                            !config.remote -> FollowReport(FollowSyncState.UNAVAILABLE, "请先配对服务器")
                            config.permissions.isEmpty() -> FollowReport(FollowSyncState.REMOVED, "尚未授权漫画源")
                            else -> sync(config, revocation)
                        }
                    }.getOrElse { FollowReport(FollowSyncState.RETRYING, "检查失败，请检查网络与配对状态后重试") }
                    generation.ensureActive()
                    reportState.value = config to result
                    val updated = progressState.value?.updated ?: 0
                    if (updated > 0 && reason == CheckReason.PERIODIC) {
                        tryFollow { notifier.notifyUpdates(updated) }
                    }
                    result
                } finally {
                    progressState.value = null
                    active = null
                }
            }
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun checkLocal(folder: String): FollowReport {
        val sources = manager.get()
        sources.initialize()
        progressState.value = FollowProgress(total = favorites.observeFolderCount(folder).first())
        var after: FollowBook? = null
        while (true) {
            val page = favorites.followPage(folder, after)
            if (page.isEmpty()) break
            for (batch in page.chunked(3)) coroutineScope {
                batch.map { book ->
                    async {
                        val result = tryFollow {
                            if (book.sourceKey == SourceKeys.LOCAL) return@tryFollow false
                            val source = checkNotNull(sources.find(book.sourceKey))
                            val date = source.loadDetails(book.comicId).updateDay()
                            currentCoroutineContext().ensureActive()
                            favorites.recordCheck(book, date)
                        }
                        progressState.update { old ->
                            old?.copy(
                                done = old.done + 1,
                                updated = old.updated + if (result.getOrNull() == true) 1 else 0,
                                failed = old.failed + if (result.isFailure) 1 else 0,
                            )
                        }
                    }
                }.awaitAll()
            }
            after = page.last()
        }
        val done = requireNotNull(progressState.value)
        return FollowReport(FollowSyncState.LOCAL, "已检查 ${done.done} 本，更新 ${done.updated} 本，失败 ${done.failed} 本")
    }

    internal suspend fun roster(config: FollowConfig): FollowRoster? {
        val roster = FollowRoster(config.permissions)
        var after: FollowBook? = null
        while (true) {
            val page = favorites.followPage(requireNotNull(config.folder), after)
            if (page.isEmpty()) return roster
            if (!roster.append(page)) return null
            after = page.last()
        }
    }

    private suspend fun ensureCurrent(config: FollowConfig) {
        currentCoroutineContext().ensureActive()
        if (configuration.first() != config) throw CancellationException("Follow settings changed")
    }

    private suspend fun sync(config: FollowConfig, revocation: String?): FollowReport {
        val id = requireNotNull(config.installation)
        val roster = roster(config)
        if (roster == null) {
            if (revocation != null) {
                ensureCurrent(config)
                removeSubscriptions(id, revocation)
                return FollowReport(FollowSyncState.REMOVED, "超过 500 本，已清除旧订阅。请减少授权或收藏后重试")
            }
            return FollowReport(FollowSyncState.UNAVAILABLE, "服务器最多订阅 500 本，请减少授权或收藏")
        }
        val sources = manager.get()
        val installed = sources.initialize().associateBy { it.key }
        val status = mutableMapOf<FollowSource, String>()
        val subscriptions = mutableMapOf<FollowSource, FollowSubscription>()
        for (type in config.permissions) {
            val source = installed[type.key]
            val ids = roster.books[type]?.keys.orEmpty()
            if (source == null) {
                status[type] = "源未就绪"
                continue
            }
            if (ids.isEmpty()) {
                status[type] = "没有可订阅漫画"
                continue
            }
            val shareSession = type == FollowSource.PICACG || type == FollowSource.COPY && config.copySession
            val token = if (shareSession) tryFollow {
                if (!source.isLogged()) null else source.call("loadData", listOf("token")) {
                    validToken(type, it as? String)
                }
            }.getOrNull() else ""
            if (token == null) {
                status[type] = "请重新登录"
                continue
            }
            subscriptions[type] = FollowSubscription(ids.toList(), token)
            status[type] = "${ids.size} 本"
        }
        // An incomplete refresh ordinarily preserves the previous roster. Revoked credentials cannot be kept.
        val incomplete = config.permissions.any { it.key !in installed } || subscriptions.size != roster.books.size
        if (incomplete && revocation == null) {
            return FollowReport(FollowSyncState.UNAVAILABLE, "部分源未就绪，已保留原订阅", status)
        }
        ensureCurrent(config)
        if (subscriptions.isEmpty()) {
            removeSubscriptions(id, revocation)
            return FollowReport(FollowSyncState.REMOVED, "没有可订阅漫画，已清除旧订阅", status)
        }
        val total = subscriptions.values.sumOf { it.ids.size }
        progressState.value = FollowProgress(total = total)
        val result = gateway.sync(id, subscriptions, config.policy.mode == FollowMode.SELF_HOSTED && config.policy.unifiedPush)
        ensureCurrent(config)
        if (revocation != null && result.failedSources.isEmpty()) implicit.confirmFollowRevocation(id, revocation)
        val expired = result.expiredSources.intersect(subscriptions.keys)
        var updated = 0
        var failed = 0
        for (type in subscriptions.keys) {
            val entries = roster.books.getValue(type)
            if (type in expired) {
                status[type] = "登录已过期，请重新登录"
                continue
            }
            if (type in result.failedSources) {
                failed += entries.size
                status[type] = "同步失败"
                continue
            }
            val changes = result.changes[type].orEmpty()
            for ((normalized, aliases) in entries) {
                val seconds = changes[normalized]?.takeIf { it in 946684800L..253402300799L } ?: continue
                val date = Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault()).toLocalDate()
                var changed = false
                for (book in aliases) {
                    currentCoroutineContext().ensureActive()
                    if (favorites.recordCheck(book, date, seconds)) changed = true
                }
                if (changed) updated++
            }
        }
        progressState.value = FollowProgress(total, total, updated, failed)
        if (failed > 0 || expired.isNotEmpty()) {
            // Only ordinary sync failures benefit from a WorkManager retry.
            val state = if (failed > 0) FollowSyncState.RETRYING else FollowSyncState.UNAVAILABLE
            val message = buildString {
                append("更新 $updated 本")
                if (failed > 0) append("，$failed 本同步失败，请重试")
                if (expired.isNotEmpty()) append("。${expired.joinToString("、") { it.zh }}登录已过期，请重新登录")
            }
            return FollowReport(state, message, status)
        }
        val note = if (incomplete) "，未就绪的源已暂停订阅" else ""
        return FollowReport(FollowSyncState.SYNCED, "已同步 $total 本，更新 $updated 本$note", status)
    }
}
