package com.github.gwx90.revenera

import android.app.Application
import com.github.gwx90.revenera.feature.follow.FollowScheduler
import com.github.gwx90.revenera.feature.settings.WebDavStartup
import com.github.gwx90.revenera.push.PushStartup
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class ReVeneraApplication : Application() {
    @Inject internal lateinit var pushStartup: PushStartup
    @Inject lateinit var followScheduler: FollowScheduler
    @Inject lateinit var webDavStartup: WebDavStartup

    override fun onCreate() {
        super.onCreate()
        pushStartup.start()
        followScheduler.start()
        webDavStartup.start()
    }
}
