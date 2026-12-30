package com.github.gwx90.revenera.feature.follow

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.github.gwx90.revenera.core.common.di.IoDispatcher
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSourceRegistration
import com.github.gwx90.revenera.core.model.FollowSyncState
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

internal const val PERIODIC_WORK = "follow.periodic"
internal const val SUBSCRIPTION_WORK = "follow.subscriptions"
private const val PUSH_WORK = "follow.push"
private const val SESSION_WORK = "follow.session"
private const val REASON = "reason"
private const val STOPPED_INSTALLATION = "stoppedInstallation"

private fun constraints(wifiOnly: Boolean) = Constraints.Builder()
    .setRequiresBatteryNotLow(true)
    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
    .build()

private fun WorkManager.queue(
    name: String,
    reason: CheckReason,
    policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
    stoppedInstallation: String? = null,
) {
    val request = OneTimeWorkRequestBuilder<FollowCheckWorker>()
        .setInputData(workDataOf(REASON to reason.name, STOPPED_INSTALLATION to stoppedInstallation))
        .setConstraints(constraints(false))
        .build()
    enqueueUniqueWork(name, policy, request)
}

class FollowCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun updates(): FollowUpdatesRepository
    }

    override suspend fun doWork(): Result {
        val repository = EntryPointAccessors.fromApplication(applicationContext, Dependencies::class.java).updates()
        val reason = when (inputData.getString(REASON)) {
            CheckReason.PUSH.name -> CheckReason.PUSH
            CheckReason.SESSION.name -> CheckReason.SESSION
            CheckReason.SUBSCRIPTIONS.name -> CheckReason.SUBSCRIPTIONS
            else -> CheckReason.PERIODIC
        }
        val network = applicationContext.getSystemService(ConnectivityManager::class.java)
        val capabilities = network?.getNetworkCapabilities(network.activeNetwork)
        return runCheck(repository, reason, inputData.getString(STOPPED_INSTALLATION), runAttemptCount, capabilities)
    }

    companion object {
        internal suspend fun runCheck(
            repository: FollowUpdatesRepository,
            reason: CheckReason,
            stoppedInstallation: String?,
            attempt: Int,
            network: NetworkCapabilities?,
        ): Result {
            if (reason == CheckReason.SUBSCRIPTIONS || reason.fromPush) repository.prepareDynamicSources()
            val config = repository.configurationFor(reason).first()
            if (reason == CheckReason.PERIODIC && !config.periodic) return Result.success()
            if (!canCheck(network, reason == CheckReason.PERIODIC && config.policy.wifiOnly)) return Result.retry()
            val report = repository.check(reason, config, stoppedInstallation)
            val pending = reason == CheckReason.SUBSCRIPTIONS && repository.cleanupPending(config)
            return if (report?.state == FollowSyncState.RETRYING && (pending || attempt < 3)) Result.retry()
            else Result.success()
        }

        /** Called by the app only after verifying and deduplicating the push. No payload goes into WorkData. */
        fun onPush(context: Context, session: Boolean) {
            val work = WorkManager.getInstance(context)
            if (session) work.queue(SESSION_WORK, CheckReason.SESSION) else work.queue(PUSH_WORK, CheckReason.PUSH)
        }

        internal fun canCheck(network: NetworkCapabilities?, wifiOnly: Boolean): Boolean =
            network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                (!wifiOnly || network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }
}

@Singleton
class FollowSourceRegistrar @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: FollowUpdatesRepository,
    private val implicit: ImplicitDataStore,
) : FollowSourceRegistration {
    override suspend fun onSourceInstalled(sourceKey: String, isFreshInstall: Boolean) {
        if (isFreshInstall) changeSource(sourceKey, installed = true)
    }

    override suspend fun onSourceRemoved(sourceKey: String) = changeSource(sourceKey, installed = false)

    // Retry a transient local write once, always against the original pairing. Network retries belong to the scheduler.
    private suspend fun changeSource(key: String, installed: Boolean) {
        val pairing = tryFollow { repository.pairingSnapshot() }
        val id = pairing.getOrNull()
        suspend fun applyChange() {
            if (installed || id == null) implicit.setLocalFollowSourceEnabled(key, true)
            if (id == null) {
                pairing.getOrThrow()
            } else if (installed) {
                register(key, freshInstall = true, installation = id)
            } else {
                implicit.removeFollowSource(id, key)
                repository.withPair(id) { repository.forgetRoute(id, key) }
            }
        }
        try {
            applyChange()
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            applyChange()
        }
    }

    override suspend fun onSourceAuthenticated(sourceKey: String) = register(sourceKey, freshInstall = false)

    // A sign-in only refreshes an existing grant. Changed grants are observed by FollowScheduler.
    private suspend fun register(sourceKey: String, freshInstall: Boolean, installation: String? = null) {
        val source = FollowSource.fromKey(sourceKey)
        repository.withPair(installation) { config ->
            val id = requireNotNull(config.installation)
            // A process death after file deletion must not transfer consent to a same-key reinstall.
            if (freshInstall && (sourceKey in config.credentials || source == FollowSource.COPY && config.copySession)) {
                implicit.setFollowCredential(id, sourceKey, false)
            }
            if (!config.remote) return@withPair
            val granted = if (source == null) sourceKey in config.dynamic else source in config.permissions
            if (freshInstall && !granted) {
                if (sourceKey in config.disabledDynamic) return@withPair
                if (source != null) implicit.setFollowSource(id, source, true)
                else implicit.setDynamicFollowSource(id, sourceKey, true)
            }
            if (freshInstall && config.folder == null) implicit.noteFolderlessInstall(id, sourceKey)
            if (granted && (config.subscribed || config.registrationOnly)) {
                WorkManager.getInstance(context).queue(SUBSCRIPTION_WORK, CheckReason.SUBSCRIPTIONS)
            }
        }
    }
}

/** Application calls start once. Reconcile persisted work even when the follow page is closed. */
@Singleton
class FollowScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: FollowUpdatesRepository,
    private val favorites: LocalFavoritesRepository,
    @IoDispatcher io: CoroutineDispatcher,
) {
    private val monitor = CoroutineScope(SupervisorJob() + io).launch(start = CoroutineStart.LAZY) {
        observe(WorkManager.getInstance(context))
    }

    fun start() {
        monitor.start()
    }

    internal suspend fun observe(work: WorkManager) = coroutineScope {
        launch { observePeriodic(work) }
        observeSubscriptions(work)
    }

    private suspend fun observePeriodic(work: WorkManager) {
        repository.periodicConfiguration.map { config ->
            config.policy.takeIf { config.periodic }
        }.distinctUntilChanged().collect { policy ->
            if (policy == null) {
                work.cancelUniqueWork(PERIODIC_WORK)
            } else {
                val hours = policy.intervalHours.toLong()
                val request = PeriodicWorkRequestBuilder<FollowCheckWorker>(hours, TimeUnit.HOURS)
                    .setInitialDelay(hours, TimeUnit.HOURS)
                    .setConstraints(constraints(policy.wifiOnly))
                    .build()
                work.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
            }
        }
    }

    private suspend fun observeSubscriptions(work: WorkManager) {
        // On process startup keep the very request that may have started us.
        var initial = true
        // Persist transitions before collectLatest can cancel the previous scheduling action.
        repository.remoteConfiguration.onEach(repository::trackSubscription).collectLatest { config ->
            var policy = if (initial) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            initial = false
            if (!config.subscribed) {
                work.cancelUniqueWork(PUSH_WORK)
                work.cancelUniqueWork(SESSION_WORK)
                // Stopping a subscription and retrying an offline revocation both require cleanup.
                if (config.registrationOnly) {
                    work.queue(SUBSCRIPTION_WORK, CheckReason.SUBSCRIPTIONS, policy)
                } else if (config.installation != null && repository.cleanupPending(config)) {
                    work.queue(
                        SUBSCRIPTION_WORK, CheckReason.SUBSCRIPTIONS, policy,
                        stoppedInstallation = config.installation,
                    )
                } else {
                    work.cancelUniqueWork(SUBSCRIPTION_WORK)
                }
                if (config.folder == null) repository.forgetDeletedFolder()
                return@collectLatest
            }
            // Room invalidates on status writes too. Only changed membership should trigger another sync.
            favorites.observeFolderCount(requireNotNull(config.folder)).map {
                val roster = repository.roster(config)
                val builtIns = if (roster.builtInsOverflow) null else roster.books.mapValues { it.value.keys.toSet() }
                val dynamic = if (roster.dynamicOverflow) null else roster.dynamic.mapValues { (key, books) ->
                    if (key in roster.invalid) null else books.keys.toSet()
                }
                builtIns to dynamic
            }.distinctUntilChanged().collect {
                work.queue(SUBSCRIPTION_WORK, CheckReason.SUBSCRIPTIONS, policy)
                policy = ExistingWorkPolicy.REPLACE
            }
        }
    }
}
