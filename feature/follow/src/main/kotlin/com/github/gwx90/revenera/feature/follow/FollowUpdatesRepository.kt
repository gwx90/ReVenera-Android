package com.github.gwx90.revenera.feature.follow

import android.net.Uri
import android.os.SystemClock
import com.github.gwx90.revenera.core.common.di.IoDispatcher
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.InstalledScriptsSnapshot
import com.github.gwx90.revenera.core.model.FollowBook
import com.github.gwx90.revenera.core.model.FollowCapabilities
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowPreferences
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSubscription
import com.github.gwx90.revenera.core.model.FollowSyncState
import com.github.gwx90.revenera.core.model.FollowTestResult
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.details.data.loadDetails
import dagger.Lazy
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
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
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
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
    val enabledKeys: Set<String> = emptySet(),
    val dynamic: Set<String> = emptySet(),
    val disabledDynamic: Set<String> = emptySet(),
    val credentials: Set<String> = emptySet(),
    val snapshot: InstalledScriptsSnapshot = InstalledScriptsSnapshot(),
    val routes: FollowRoutes = FollowRoutes(),
    val folderlessKeys: Set<String> = emptySet(),
) {
    val remote get() = policy.mode != FollowMode.LOCAL && installation != null
    val subscribed get() = remote && folder != null && (permissions.isNotEmpty() || dynamic.isNotEmpty())
    val registrationOnly get() = folderlessKeys.isNotEmpty()
    val dynamicForSync get() = if (registrationOnly) dynamic.intersect(folderlessKeys) else dynamic
    val registerSources get() = routes.capabilities?.sourceRegistrationV1 == true
    val supportedBuiltIns get() = permissions.filterTo(mutableSetOf()) {
        routes.capabilities?.builtIns?.contains(it.key) != false && (!registrationOnly || it.key in folderlessKeys)
    }
    val remoteBuiltIns get() = supportedBuiltIns.apply {
        if (FollowSource.PICACG.key !in credentials) remove(FollowSource.PICACG)
    }

    val localKeys: Set<String> get() {
        if (!remote) return enabledKeys
        val builtIns = remoteBuiltIns
        return enabledKeys.filterTo(mutableSetOf()) { key ->
            val source = FollowSource.fromKey(key)
            if (source != null) source in permissions && source !in builtIns
            else key !in disabledDynamic && !accepted(key)
        }
    }

    fun accepted(key: String) = key in dynamic && key !in routes.issues &&
        routes.scripts[key]?.let { it == snapshot.scripts[key] } == true
    fun issue(key: String) = routes.issues[key]?.takeIf { routes.scripts[key] == snapshot.scripts[key] }
    fun inputs() = copy(routes = FollowRoutes())
    fun remoteInputs() = inputs().copy(enabledKeys = emptySet())
    fun unifiedPushConnected(connection: FollowConnection) = policy.unifiedPush && installation != null &&
        connection.installation == installation && connection.unifiedPushActive

    val hasEnabledLocalFallback get() = policy.mode != FollowMode.LOCAL && localKeys.isNotEmpty()
    val refreshDynamic get() = subscribed && dynamic.isNotEmpty() && routes.capabilities?.dynamicSourcesV1 != false
    val periodic get() = folder != null && when (policy.mode) {
        FollowMode.LOCAL -> policy.localEnabled
        else -> hasEnabledLocalFallback || refreshDynamic ||
            policy.mode == FollowMode.SELF_HOSTED && subscribed && permissions.isNotEmpty()
    }
}

internal enum class CheckReason {
    MANUAL, PERIODIC, PUSH, SESSION, SUBSCRIPTIONS;

    val fromPush get() = this == PUSH || this == SESSION
}

internal data class FollowProgress(val done: Int = 0, val total: Int = 0, val updated: Int = 0, val failed: Int = 0)

internal data class FollowReport(
    val state: FollowSyncState,
    val message: String,
    val sources: Map<FollowSource, String> = emptyMap(),
    val sessionExpired: Boolean = false,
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

    private val routing = MutableStateFlow(FollowRoutes())
    private val dynamicSync = DynamicFollowSync(implicit, gateway, manager)

    @OptIn(ExperimentalCoroutinesApi::class)
    internal val remoteConfiguration = combine(folder, implicit.data, gateway.connection) { selected, data, connection ->
        val id = connection.installation?.takeIf { it.isNotBlank() }
        val permissions = data.enabledFollowSources(id).mapNotNullTo(mutableSetOf(), FollowSource::fromKey)
        val dynamic = data.dynamicFollowSources[id].orEmpty()
        val folderless = if (id != null && selected == null && data.follow.mode != FollowMode.LOCAL) {
            data.folderlessFollowSources[id].orEmpty().intersect(data.enabledFollowSources(id) + dynamic)
        } else emptySet()
        FollowConfig(
            selected, data.follow, id, permissions, data.allowCopySession(id),
            dynamic = dynamic,
            disabledDynamic = data.disabledDynamicSources[id].orEmpty(),
            credentials = data.followCredentials[id].orEmpty(),
            folderlessKeys = folderless,
        )
    }.distinctUntilChanged().flatMapLatest { config ->
        if (config.dynamic.isEmpty()) flowOf(config)
        else manager.get().installedScripts.map { snapshot ->
            config.copy(snapshot = snapshot.copy(scripts = snapshot.scripts.filterKeys { it in config.dynamic }))
        }
    }.distinctUntilChanged()

    private fun FollowConfig.routed(routes: FollowRoutes = routing.value) =
        copy(routes = routes.takeIf { it.installation == installation } ?: FollowRoutes())

    private suspend fun capabilities(id: String, refresh: Boolean = false): FollowCapabilities {
        routing.value.takeIf { it.installation == id }?.capabilities?.let { if (!refresh) return it }
        val result = gateway.capabilities(id)
        if (routing.value.installation != id || routing.value.capabilities != result) routing.value = FollowRoutes(id, result)
        return result
    }

    internal suspend fun discover(id: String) = withContext(io) {
        networkLock.withLock {
            tryFollow { if (pairingSnapshot() == id) capabilities(id) }
        }
    }

    internal fun forgetRoute(id: String, sourceKey: String) {
        routing.update { state ->
            if (state.installation != id) state
            else state.copy(scripts = state.scripts - sourceKey, issues = state.issues - sourceKey)
        }
    }

    // A reload can publish a partial snapshot. Only explicit lifecycle events change consent.
    internal val sourceNames = flow {
        val sources = manager.get()
        tryFollow { sources.initialize() }
        emitAll(sources.sourceNames)
    }.flowOn(io)

    private val enabledKeys = combine(sourceNames, implicit.disabledLocalFollowSources) { names, disabled ->
        names.keys - disabled - SourceKeys.LOCAL
    }.distinctUntilChanged()

    internal val configuration = combine(remoteConfiguration, enabledKeys, routing) { config, keys, routes ->
        config.copy(enabledKeys = keys).routed(routes)
    }.distinctUntilChanged()

    // A local schedule depends only on preferences. Avoid loading QuickJS on an idle cold start.
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val periodicConfiguration = remoteConfiguration.flatMapLatest { config ->
        if (config.folder == null || config.policy.mode == FollowMode.LOCAL) flowOf(config)
        else combine(enabledKeys, routing) { keys, routes -> config.copy(enabledKeys = keys).routed(routes) }
    }.distinctUntilChanged()

    internal fun configurationFor(reason: CheckReason) = when (reason) {
        CheckReason.PUSH, CheckReason.SESSION, CheckReason.SUBSCRIPTIONS -> remoteConfiguration
        CheckReason.MANUAL, CheckReason.PERIODIC -> configuration
    }

    // Recreating a folder with the same name must not opt its new contents into server sync.
    internal suspend fun forgetDeletedFolder() {
        val name = settings.current().followUpdatesFolder ?: return
        if (!favorites.observeFolderExists(name).first()) {
            settings.update { if (it.followUpdatesFolder == name) it.copy(followUpdatesFolder = null) else it }
        }
    }

    // Grants must be able to invalidate a running sync, even when the server has stopped responding.
    private val networkLock = Mutex()
    private val pairingLock = Mutex()
    private val progressState = MutableStateFlow<FollowProgress?>(null)
    private val reportState = MutableStateFlow<Pair<FollowConfig, FollowReport>?>(null)
    internal val progress = progressState.asStateFlow()
    internal val report = reportState.asStateFlow()
    @Volatile private var active: Job? = null
    private var lastTest: Pair<String, Long>? = null

    internal fun cancel() = active?.cancel()

    internal suspend fun pairingSnapshot() = gateway.pairedInstallation()

    // Capture the pairing before waiting. Neither a grant nor a removal may cross pairings.
    internal suspend fun withPair(
        installation: String? = null,
        action: suspend (FollowConfig) -> Unit,
    ) {
        val id = installation ?: pairingSnapshot() ?: return
        pairingLock.withLock {
            val config = remoteConfiguration.first()
            currentCoroutineContext().ensureActive()
            if (config.installation == id) action(config.routed())
        }
    }

    internal suspend fun updatePolicy(change: (FollowPreferences) -> FollowPreferences) {
        pairingLock.withLock { implicit.updateFollow(change) }
    }

    internal suspend fun sendTest(installation: String): FollowTestResult = withContext(io) {
        networkLock.withLock {
            val config = remoteConfiguration.first()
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

    // Only a pairing change needs both locks. Always acquire the network lock first.
    private suspend fun changePairing(action: suspend () -> Unit) = withContext(io) {
        networkLock.withLock { pairingLock.withLock { action() } }
    }

    internal suspend fun pair(invite: FollowPairing, googleServices: Uri?) = withContext(io) {
        networkLock.withLock {
            val id = pairingLock.withLock {
                if (gateway.serverMode == FollowMode.PRIVATE_FCM) requireNotNull(googleServices)
                val id = invite.confirm(googleServices)
                routing.value = FollowRoutes()
                withContext(NonCancellable) { implicit.resetFollowPairing(id, gateway.serverMode) }
                id
            }
            // Pairing already committed. A temporary discovery error is retried by the worker.
            tryFollow { capabilities(id) }
            Unit
        }
    }

    private suspend fun clearDynamic(id: String) {
        if (!implicit.hasDynamicSnapshot(id) && implicit.pendingDynamicRevocation(id) == null) return
        if (capabilities(id).dynamicSourcesV1) dynamicSync.clear(id)
        else implicit.discardUnsupportedDynamicState(id)
        routing.update { FollowRoutes(it.installation, it.capabilities) }
    }

    internal suspend fun unpair(id: String) = disconnect(id) {
        clearDynamic(id)
        gateway.unsubscribe(id, forget = true)
    }

    internal suspend fun unpairLocal(id: String) = disconnect(id) { gateway.forgetLocal(id) }

    private suspend fun disconnect(id: String, release: suspend () -> Unit) {
        cancel()
        changePairing {
            check(gateway.connection.first().installation == id) { "配对已变更" }
            release()
            routing.value = FollowRoutes()
            withContext(NonCancellable) { implicit.resetFollowPairing(id, FollowMode.LOCAL) }
        }
    }

    internal suspend fun pendingRevocation(config: FollowConfig): String? =
        config.installation?.let { implicit.pendingFollowRevocation(it) }

    internal suspend fun trackSubscription(config: FollowConfig) {
        val id = config.installation ?: return
        if (config.registrationOnly) return // Track only after a capable server has been discovered.
        if ((config.folder != null || !config.remote) && id in implicit.current().folderlessFollowSources) {
            implicit.clearFolderlessInstalls(id)
        }
        implicit.trackFollowSubscription(id, config.subscribed)
    }

    internal suspend fun pendingStop(config: FollowConfig) =
        config.installation?.let { implicit.pendingFollowStop(it) }

    internal suspend fun cleanupPending(config: FollowConfig) =
        pendingStop(config) != null || pendingDynamic(config) != null || pendingRevocation(config) != null

    internal suspend fun prepareDynamicSources() {
        val config = remoteConfiguration.first()
        if (config.dynamic.isNotEmpty() || pendingDynamic(config) != null || pendingStop(config) != null) {
            tryFollow { manager.get().initialize() }
        }
    }

    internal suspend fun pendingDynamic(config: FollowConfig) =
        config.installation?.let { implicit.pendingDynamicRevocation(it) }

    private suspend fun removeSubscriptions(config: FollowConfig, revision: String?) {
        val id = requireNotNull(config.installation)
        // FCM unsubscribe drops the FID needed to revoke an existing dynamic snapshot.
        clearDynamic(id)
        ensureCurrent(config)
        gateway.unsubscribe(id, forget = false)
        if (revision != null) implicit.confirmFollowRevocation(id, revision)
    }

    // Each check owns a child job. A new folder, policy or grant cancels both queued and in-flight work.
    internal suspend fun check(
        reason: CheckReason,
        expected: FollowConfig? = null,
        stoppedInstallation: String? = null,
    ): FollowReport? = withContext(io) {
        val snapshots = configurationFor(reason)
        val config = expected ?: snapshots.first()
        if (reason == CheckReason.PERIODIC && !config.periodic ||
            reason.fromPush && !config.subscribed ||
            reason == CheckReason.SUBSCRIPTIONS && (config.installation == null ||
                stoppedInstallation != null && stoppedInstallation != config.installation)
        ) return@withContext null
        val generation = coroutineContext.job
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            snapshots.first { it.inputs() != config.inputs() }
            generation.cancel()
        }
        try {
            networkLock.withLock {
                val revocation = pendingRevocation(config)
                if (snapshots.first().inputs() != config.inputs()) return@withLock null
                // A stale refresh alone must never clear a server after a mode or pairing change.
                val stop = if (reason == CheckReason.SUBSCRIPTIONS) pendingStop(config) else null
                val reconcile = revocation != null || stop != null || pendingDynamic(config) != null ||
                    reason == CheckReason.SUBSCRIPTIONS && stoppedInstallation != null
                if (reason == CheckReason.SUBSCRIPTIONS && !config.subscribed &&
                    !config.registrationOnly && !reconcile
                ) return@withLock null
                active = generation
                progressState.value = FollowProgress()
                try {
                    val result = runChecks(config, reason, revocation, reconcile, stop)
                    generation.ensureActive()
                    reportState.value = config to result
                    if (reason == CheckReason.SESSION && result.sessionExpired) tryFollow { notifier.notifySessionExpired() }
                    val updated = progressState.value?.updated ?: 0
                    if (updated > 0 && reason != CheckReason.MANUAL) {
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

    private suspend fun runChecks(
        config: FollowConfig,
        reason: CheckReason,
        revocation: String?,
        reconcile: Boolean,
        stop: String?,
    ): FollowReport {
        val current = config.routed()
        val checkBooks = reason == CheckReason.MANUAL || reason == CheckReason.PERIODIC
        val fcmTimer = reason == CheckReason.PERIODIC && config.policy.mode == FollowMode.PRIVATE_FCM &&
            !current.refreshDynamic
        val localOnly = checkBooks && (config.policy.mode == FollowMode.LOCAL || fcmTimer ||
            current.hasEnabledLocalFallback && (!config.subscribed ||
                config.permissions.isEmpty() && current.routes.capabilities?.dynamicSourcesV1 == false))
        val remote = if (localOnly) null else tryFollow {
            // A resumed subscription must finish a previously interrupted stop before replacing the roster.
            val registerOnly = reason == CheckReason.SUBSCRIPTIONS && config.registrationOnly &&
                capabilities(requireNotNull(config.installation), refresh = true).sourceRegistrationV1
            val remove = reconcile && !config.subscribed && !registerOnly && (reason == CheckReason.SUBSCRIPTIONS ||
                reason == CheckReason.MANUAL && config.remote && !current.hasEnabledLocalFallback)
            if (remove || stop != null) {
                val id = requireNotNull(config.installation)
                removeSubscriptions(config, revocation)
                if (stop != null) implicit.confirmFollowStop(id, stop)
                if (remove) return@tryFollow FollowReport(FollowSyncState.REMOVED, "已取消服务器订阅")
            }
            when {
                registerOnly -> {
                    implicit.trackFollowSubscription(requireNotNull(config.installation), true)
                    sync(config, revocation, reason)
                }
                config.folder == null -> FollowReport(FollowSyncState.LOCAL, "请选择追更收藏夹")
                !config.remote -> FollowReport(FollowSyncState.UNAVAILABLE, "请先配对服务器")
                !config.subscribed -> FollowReport(FollowSyncState.REMOVED, "尚未授权漫画源")
                else -> sync(config, revocation, reason)
            }
        }.getOrElse { FollowReport(FollowSyncState.RETRYING, "检查失败，请检查网络与配对状态后重试") }

        // Resolve the partition after negotiation, so a newly accepted book never runs locally first.
        val routed = config.routed()
        val local = if (checkBooks && config.folder != null && (localOnly || routed.hasEnabledLocalFallback)) {
            tryFollow { checkLocal(config.folder, routed.localKeys) }.getOrElse {
                FollowReport(FollowSyncState.RETRYING, "本机检查失败，请重试")
            }
        } else null
        if (remote == null) return local ?: FollowReport(FollowSyncState.LOCAL, "请选择追更收藏夹")
        return if (local == null) remote else remote.copy(
            state = if (local.state == FollowSyncState.RETRYING) local.state else remote.state,
            message = "${remote.message} · 本机：${local.message}",
        )
    }

    private suspend fun sync(input: FollowConfig, revocation: String?, reason: CheckReason): FollowReport {
        val id = requireNotNull(input.installation)
        val cached = input.routed()
        val initial = roster(cached)
        // Probe an older relay again only when it would skip an installed source.
        val emptySources = input.permissions.size > initial.books.size || input.dynamic.size > initial.dynamic.size
        val refresh = reason == CheckReason.SUBSCRIPTIONS && !input.registrationOnly &&
            (emptySources && !cached.registerSources || input.dynamic.isNotEmpty() && !cached.refreshDynamic)
        val capabilities = capabilities(id, refresh)
        val config = input.routed()
        val roster = if (config.remoteBuiltIns == cached.remoteBuiltIns) initial else roster(config)
        val fcm = config.policy.mode == FollowMode.PRIVATE_FCM
        // FOSS also reconciles its UnifiedPush endpoint on the built-in sync.
        val dynamicOnly = config.permissions.isEmpty() && revocation == null &&
            (!config.snapshot.isComplete || fcm && config.registerSources && capabilities.dynamicSourcesV1)
        val report = if (fcm && reason == CheckReason.PERIODIC || dynamicOnly) {
            FollowReport(FollowSyncState.SYNCED, "刷新动态源")
        } else {
            tryFollow { syncBuiltIns(config, revocation, roster) }.getOrElse {
                FollowReport(FollowSyncState.RETRYING, "内置源同步失败，请重试")
            }
        }
        if (!capabilities.dynamicSourcesV1 || config.dynamicForSync.isEmpty()) {
            clearDynamic(id)
            return report
        }
        if (!config.snapshot.isComplete) {
            return report.copy(state = FollowSyncState.RETRYING, message = "${report.message} · 源加载未完成，保留动态订阅")
        }
        if (roster.dynamicOverflow) {
            if (pendingDynamic(config) != null) clearDynamic(id)
            return report.copy(
                state = if (report.state == FollowSyncState.RETRYING) report.state else FollowSyncState.UNAVAILABLE,
                message = "${report.message} · 动态源最多订阅 500 本",
            )
        }
        val retryRejected = reason == CheckReason.MANUAL || reason == CheckReason.SUBSCRIPTIONS
        val result = dynamicSync.sync(config, roster, retryRejected) { ensureCurrent(config) }
        ensureCurrent(config)
        // A cached login failure is not a new confirmation from the relay.
        val expired = reason == CheckReason.SESSION && result.issues.any { (key, issue) ->
            issue == "login" && key in config.credentials && !roster.dynamic[key].isNullOrEmpty() && config.issue(key) == null
        }
        val accepted = result.accepted - result.issues.keys
        // A newly trusted metadata probe has no books yet. Keep checking locally until the next full sync.
        val issues = result.issues.filterNot { (key, issue) -> issue == "source_untrusted" && key in result.accepted }
        routing.value = FollowRoutes(id, capabilities, config.snapshot.scripts.filterKeys { it in accepted || it in issues }, issues)
        var updated = 0
        var count = 0
        for (key in accepted) {
            val books = roster.dynamic[key].orEmpty()
            count += books.size
            for ((comicId, seconds) in result.changes[key].orEmpty()) {
                val book = books[comicId] ?: continue
                if (recordRemote(listOf(book), seconds)) updated++
            }
        }
        progressState.update { it?.copy(done = it.done + count, total = it.total + count, updated = it.updated + updated) }
        return report.copy(
            message = "${report.message} · 动态源 $count 本，更新 $updated 本",
            sessionExpired = report.sessionExpired || expired,
        )
    }

    private suspend fun recordRemote(aliases: List<FollowBook>, seconds: Long): Boolean {
        if (seconds !in 946684800L..253402300799L) return false
        val date = Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault()).toLocalDate()
        var changed = false
        for (book in aliases) {
            currentCoroutineContext().ensureActive()
            if (favorites.recordCheck(book, date, seconds)) changed = true
        }
        return changed
    }

    private suspend fun checkLocal(folder: String, keys: Set<String>): FollowReport {
        val before = requireNotNull(progressState.value)
        val sources = manager.get()
        val notified = ConcurrentHashMap.newKeySet<Pair<String, String>>()
        if (keys.isEmpty()) return FollowReport(FollowSyncState.LOCAL, "没有已启用的本机检查源")
        var after: FollowBook? = null
        while (true) {
            val page = favorites.followPage(folder, after)
            if (page.isEmpty()) break
            val eligible = page.filter { it.sourceKey in keys }
            progressState.update { it?.copy(total = it.total + eligible.size) }
            for (batch in eligible.chunked(3)) coroutineScope {
                batch.map { book ->
                    async {
                        val result = tryFollow {
                            val source = checkNotNull(sources.find(book.sourceKey))
                            val date = source.loadDetails(book.comicId).updateDay()
                            currentCoroutineContext().ensureActive()
                            val normalized = FollowSource.fromKey(book.sourceKey)?.normalize(book.comicId)
                            favorites.recordCheck(book, date) &&
                                (normalized == null || notified.add(book.sourceKey to normalized))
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
        return FollowReport(
            FollowSyncState.LOCAL,
            "已检查 ${done.done - before.done} 本，更新 ${done.updated - before.updated} 本，失败 ${done.failed - before.failed} 本",
        )
    }

    internal suspend fun roster(config: FollowConfig): FollowRoster {
        val remote = config.routed().remoteBuiltIns
        val roster = FollowRoster(remote, config.dynamicForSync)
        if (config.folder == null) return roster
        var after: FollowBook? = null
        while (true) {
            val page = favorites.followPage(config.folder, after)
            if (page.isEmpty()) return roster
            roster.append(page)
            if ((roster.builtInsOverflow || remote.isEmpty()) &&
                (roster.dynamicOverflow || config.dynamic.isEmpty())
            ) return roster
            after = page.last()
        }
    }

    private suspend fun ensureCurrent(config: FollowConfig) {
        currentCoroutineContext().ensureActive()
        if (remoteConfiguration.first() != config.remoteInputs()) throw CancellationException("Follow settings changed")
    }

    private suspend fun syncBuiltIns(config: FollowConfig, revocation: String?, roster: FollowRoster): FollowReport {
        val id = requireNotNull(config.installation)
        if (roster.builtInsOverflow) {
            if (revocation != null) {
                ensureCurrent(config)
                if (config.refreshDynamic) {
                    // Keep the device channel alive for the independent dynamic table.
                    val unified = config.policy.mode == FollowMode.SELF_HOSTED && config.policy.unifiedPush
                    val result = gateway.sync(id, emptyMap(), unified)
                    ensureCurrent(config)
                    check(result.failedSources.isEmpty())
                    implicit.confirmFollowRevocation(id, revocation)
                } else removeSubscriptions(config, revocation)
                return FollowReport(FollowSyncState.REMOVED, "内置源超过 500 本，已清除内置源旧订阅")
            }
            return FollowReport(FollowSyncState.UNAVAILABLE, "服务器最多订阅 500 本，请减少授权或收藏")
        }
        val sources = manager.get()
        val installed = sources.initialize().associateBy { it.key }
        val status = mutableMapOf<FollowSource, String>()
        val subscriptions = mutableMapOf<FollowSource, FollowSubscription>()
        var missingPicaToken = false
        val remote = config.remoteBuiltIns
        val candidates = if (config.registerSources) config.supportedBuiltIns else remote
        for (type in candidates) {
            val source = installed[type.key]
            val ids = roster.books[type]?.keys.orEmpty()
            if (source == null) {
                status[type] = "源未就绪"
                continue
            }
            if (ids.isEmpty()) {
                if (config.registerSources) {
                    subscriptions[type] = FollowSubscription(emptyList())
                    status[type] = "等待注册"
                } else status[type] = "没有可订阅漫画"
                continue
            }
            val shareSession = type == FollowSource.PICACG && type.key in config.credentials ||
                type == FollowSource.COPY && config.copySession
            val token = if (shareSession) tryFollow {
                if (!source.isLogged()) null else source.call("loadData", listOf("token")) {
                    validToken(type, it as? String)
                }
            }.getOrNull() else ""
            if (token == null) {
                if (type == FollowSource.PICACG) missingPicaToken = true
                status[type] = "请重新登录"
                continue
            }
            subscriptions[type] = FollowSubscription(ids.toList(), token)
            status[type] = "${ids.size} 本"
        }
        // An incomplete refresh ordinarily preserves the previous roster. Revoked credentials cannot be kept.
        val incomplete = candidates.any { it.key !in installed || it in roster.books && it !in subscriptions }
        if (incomplete && revocation == null) {
            val message = if (missingPicaToken) {
                "哔卡请重新登录，已保留原订阅"
            } else "部分源未就绪，已保留原订阅"
            val state = if (config.registerSources && candidates.any { it.key !in installed })
                FollowSyncState.RETRYING else FollowSyncState.UNAVAILABLE
            return FollowReport(state, message, status)
        }
        ensureCurrent(config)
        if (subscriptions.isEmpty() && (config.dynamicForSync.isEmpty() || config.routes.capabilities?.dynamicSourcesV1 == false)) {
            if (revocation == null && remote.isEmpty()) {
                val message = if (FollowSource.PICACG in config.permissions && FollowSource.PICACG.key !in config.credentials)
                    "仅本机检查，请单独授权登录凭据" else "服务器不支持，已回落本机检查"
                return FollowReport(FollowSyncState.UNAVAILABLE, message)
            }
            removeSubscriptions(config, revocation)
            return FollowReport(FollowSyncState.REMOVED, "没有可订阅漫画，已清除旧订阅", status)
        }
        val total = subscriptions.values.sumOf { it.ids.size }
        val previous = requireNotNull(progressState.value)
        progressState.value = previous.copy(total = previous.total + total)
        val result = gateway.sync(id, subscriptions, config.policy.mode == FollowMode.SELF_HOSTED && config.policy.unifiedPush)
        ensureCurrent(config)
        if (revocation != null && result.failedSources.isEmpty()) implicit.confirmFollowRevocation(id, revocation)
        val expired = result.expiredSources.intersect(subscriptions.keys)
        var updated = 0
        var failed = 0
        for (type in subscriptions.keys) {
            val entries = roster.books[type].orEmpty()
            if (type in expired) {
                status[type] = "登录已过期，请重新登录"
                continue
            }
            if (type in result.failedSources) {
                failed += subscriptions.getValue(type).ids.size
                status[type] = "同步失败"
                continue
            }
            if (subscriptions.getValue(type).ids.isEmpty()) {
                status[type] = if (type in remote) "已注册，等待收藏" else "已注册，仅本机检查"
                continue
            }
            val changes = result.changes[type].orEmpty()
            for ((normalized, aliases) in entries) {
                if (recordRemote(aliases, changes[normalized] ?: continue)) updated++
            }
        }
        progressState.value = FollowProgress(
            previous.done + total, previous.total + total, previous.updated + updated, previous.failed + failed,
        )
        val registrationFailed = result.failedSources.any { it !in expired && subscriptions[it]?.ids?.isEmpty() == true }
        if (failed > 0 || registrationFailed || expired.isNotEmpty()) {
            // Only ordinary sync failures benefit from a WorkManager retry.
            val state = if (failed > 0 || registrationFailed) FollowSyncState.RETRYING else FollowSyncState.UNAVAILABLE
            val message = buildString {
                append("更新 $updated 本")
                if (registrationFailed) append("，源注册失败，请重试")
                if (failed > 0) append("，$failed 本同步失败，请重试")
                if (expired.isNotEmpty()) append("。${expired.joinToString("、") { it.zh }}登录已过期，请重新登录")
            }
            return FollowReport(state, message, status, sessionExpired = expired.any { subscriptions.getValue(it).token.isNotEmpty() })
        }
        val note = if (incomplete) "，未就绪的源已暂停订阅" else ""
        return FollowReport(FollowSyncState.SYNCED, "已同步 $total 本，更新 $updated 本$note", status)
    }
}
