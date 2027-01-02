package com.github.gwx90.revenera.feature.library.download

import android.app.*
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.startup.Initializer
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.feature.library.ui.ShelfCleanup
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import kotlinx.coroutines.*

private const val ID = 0x44574E
private const val CHANNEL = "downloads"

internal fun scheduleDownloads(context: Context, current: Int? = null, retiring: Boolean = false): Int? {
    if (Build.VERSION.SDK_INT >= 34) {
        val scheduler = checkNotNull(context.getSystemService(JobScheduler::class.java))
        // jobFinished is asynchronous. Never coalesce with the retiring job or replace it in place.
        if (!retiring) {
            if (current != null && scheduler.getPendingJob(current) != null) return current
            if (current == null) {
                for (id in ID..ID + 1) if (scheduler.getPendingJob(id) != null) return id
            }
        }
        val id = if (retiring && current == ID) ID + 1 else ID
        val job = JobInfo.Builder(id, ComponentName(context, DownloadJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .build()
        check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) { "调度失败，请在下载页重试" }
        return id
    }
    checkNotNull(context.startForegroundService(Intent(context, DownloadService::class.java)))
    return null
}

private fun Context.progressNotification(): Notification {
    val channel = NotificationChannel(CHANNEL, "漫画下载", NotificationManager.IMPORTANCE_LOW)
    getSystemService(NotificationManager::class.java)!!.createNotificationChannel(channel)
    return Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("正在下载漫画")
        .setContentText("可在下载队列暂停或取消")
        .setProgress(0, 0, true)
        .setOngoing(true)
        .build()
}

@AndroidEntryPoint
class DownloadJobService : JobService() {
    @Inject lateinit var queue: DownloadQueue
    private val runs = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        setNotification(params, params.jobId, progressNotification(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        runs[params.jobId] = CoroutineScope(Dispatchers.Main).launch {
            try {
                queue.drain(finish = { jobFinished(params, false) }, jobId = params.jobId)
            } catch (failure: Exception) {
                ensureActive()
                Log.e("DownloadJob", "下载队列中断", failure)
                jobFinished(params, true)
            } finally {
                runs.remove(params.jobId, coroutineContext.job)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        runs.remove(params.jobId)?.cancel()
        return params.stopReason != JobParameters.STOP_REASON_USER
    }

    override fun onDestroy() {
        runs.values.toList().forEach { it.cancel() }
        super.onDestroy()
    }
}

@AndroidEntryPoint
class DownloadService : Service() {
    @Inject lateinit var queue: DownloadQueue
    private var run: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(ID, progressNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (run?.isActive != true) {
            run = CoroutineScope(Dispatchers.Main).launch {
                try {
                    queue.drain(finish = { run = null; stopSelf() })
                } catch (failure: Exception) {
                    ensureActive()
                    Log.e("DownloadService", "下载队列中断", failure)
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        run?.cancel()
        super.onDestroy()
    }
}

/** UIDT must be requested from a visible app. No database or source parsing on the startup thread. */
class LibraryInitializer : Initializer<Unit>, Application.ActivityLifecycleCallbacks {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Access {
        fun queue(): DownloadQueue
        fun database(): ReVeneraDatabase
        fun history(): HistoryRepository
    }

    override fun dependencies() = emptyList<Class<out Initializer<*>>>()
    override fun create(context: Context) {
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityResumed(activity: Activity) {
        val app = activity.application
        app.unregisterActivityLifecycleCallbacks(this)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val access = EntryPointAccessors.fromApplication(app, Access::class.java)
                ShelfCleanup.recover(app, access.database(), access.history())
                access.queue().restore()
            } catch (e: Exception) {
                Log.w("Library", "恢复任务失败，请打开下载队列重试", e)
            }
        }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
