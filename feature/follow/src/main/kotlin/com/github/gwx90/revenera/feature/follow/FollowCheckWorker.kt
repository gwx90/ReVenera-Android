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
import com.github.gwx90.revenera.core.model.FollowSyncState
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal const val PERIODIC_WORK = "follow.periodic"
internal const val SUBSCRIPTION_WORK = "follow.subscriptions"
private const val PUSH_WORK = "follow.push"
private const val REASON = "reason"

private fun constraints(wifiOnly: Boolean) = Constraints.Builder()
    .setRequiresBatteryNotLow(true)
    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
    .build()

private fun WorkManager.queue(
    name: String,
    reason: CheckReason,
    policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
) {
    val request = OneTimeWorkRequestBuilder<FollowCheckWorker>()
        .setInputData(workDataOf(REASON to reason.name))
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
            CheckReason.SUBSCRIPTIONS.name -> CheckReason.SUBSCRIPTIONS
            else -> CheckReason.PERIODIC
        }
        val config = repository.configuration.first()
        if (reason == CheckReason.PERIODIC && !config.periodic) return Result.success()
        val network = applicationContext.getSystemService(ConnectivityManager::class.java)
        val capabilities = network?.getNetworkCapabilities(network.activeNetwork)
        if (!canCheck(capabilities, reason == CheckReason.PERIODIC && config.policy.wifiOnly)) return Result.retry()
        val report = repository.check(reason, config)
        return if (report?.state == FollowSyncState.RETRYING && runAttemptCount < 3) Result.retry() else Result.success()
    }

    companion object {
        /** Called by the app only after verifying and deduplicating the push. No payload goes into WorkData. */
        fun onPush(context: Context) {
            WorkManager.getInstance(context).queue(PUSH_WORK, CheckReason.PUSH)
        }

        internal fun canCheck(network: NetworkCapabilities?, wifiOnly: Boolean): Boolean =
            network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                (!wifiOnly || network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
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

    internal suspend fun observe(work: WorkManager) {
        // On process startup keep the very request that may have started us.
        var initial = true
        var subscribed = false
        repository.configuration.collectLatest { config ->
            if (config.periodic) {
                val hours = config.policy.intervalHours.toLong()
                val request = PeriodicWorkRequestBuilder<FollowCheckWorker>(hours, TimeUnit.HOURS)
                    .setInitialDelay(hours, TimeUnit.HOURS)
                    .setConstraints(constraints(config.policy.wifiOnly))
                    .build()
                work.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                work.cancelUniqueWork(PERIODIC_WORK)
            }
            var policy = if (initial) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            initial = false
            val wasSubscribed = subscribed
            subscribed = config.subscribed
            if (!subscribed) {
                work.cancelUniqueWork(PUSH_WORK)
                // Revoking the last source stops periodic work. Resume an unconfirmed removal on cold start.
                if (config.installation != null && (wasSubscribed || repository.pendingRevocation(config) != null)) {
                    work.queue(SUBSCRIPTION_WORK, CheckReason.SUBSCRIPTIONS, policy)
                }
                if (config.folder == null) repository.forgetDeletedFolder()
                return@collectLatest
            }
            // Room invalidates on status writes too. Only changed membership should trigger another sync.
            favorites.observeFolderCount(requireNotNull(config.folder)).map {
                repository.roster(config)?.books?.mapValues { (_, books) -> books.keys.toSet() }
            }.distinctUntilChanged().collect {
                work.queue(SUBSCRIPTION_WORK, CheckReason.SUBSCRIPTIONS, policy)
                policy = ExistingWorkPolicy.REPLACE
            }
        }
    }
}
