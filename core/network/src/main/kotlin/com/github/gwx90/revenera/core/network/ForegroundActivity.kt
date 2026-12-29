package com.github.gwx90.revenera.core.network

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.os.Bundle
import androidx.startup.AppInitializer
import androidx.startup.Initializer
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Register before the first onResume, even when Hilt creates the HTTP client much later. */
class ForegroundActivity : Initializer<ForegroundActivity>, Application.ActivityLifecycleCallbacks {
    companion object {
        fun get(context: Context): ForegroundActivity =
            AppInitializer.getInstance(context).initializeComponent(ForegroundActivity::class.java)
    }

    private var resumed = WeakReference<Activity>(null)
    private val dialogs = WeakHashMap<Dialog, Unit>()

    fun watch(dialog: Dialog) { dialogs[dialog] = Unit }
    fun unwatch(dialog: Dialog) { dialogs.remove(dialog) }

    override fun create(context: Context) = apply {
        (context.applicationContext as? Application)?.registerActivityLifecycleCallbacks(this)
    }

    override fun dependencies() = emptyList<Class<out Initializer<*>>>()

    fun current(): Activity? = resumed.get()?.takeUnless { it.isFinishing || it.isDestroyed }

    override fun onActivityResumed(activity: Activity) {
        resumed = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumed.get() === activity) resumed.clear()
        dialogs.keys.filter { it.ownerActivity === activity }.forEach { it.dismiss() }
    }

    override fun onActivityDestroyed(activity: Activity) = onActivityPaused(activity)
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
