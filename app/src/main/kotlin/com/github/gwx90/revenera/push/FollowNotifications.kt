package com.github.gwx90.revenera.push

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.github.gwx90.revenera.BuildConfig
import com.github.gwx90.revenera.MainActivity
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.feature.follow.FollowNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

const val OPEN_FOLLOW = "${BuildConfig.APPLICATION_ID}.action.OPEN_FOLLOW"

internal class FollowNotifications @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : FollowNotifier {
    override fun notifyUpdates(count: Int) {
        if (count > 0) show(1, "漫画有更新", "有 $count 本漫画更新，点击查看")
    }

    override fun notifyTest() = show(2, "测试成功 · 追更推送", "已收到测试通知，点击查看追更设置")

    override fun notifySessionExpired(sources: Set<FollowSource>) =
        show(3, "漫画源登录已过期", "请打开追更设置，查看需要重新登录的漫画源")

    private fun show(id: Int, title: String, text: String) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel("follow.updates", "漫画追更", NotificationManager.IMPORTANCE_DEFAULT)
        manager.createNotificationChannel(channel)
        val open = Intent(context, MainActivity::class.java).setAction(OPEN_FOLLOW)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, channel.id)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(content)
            .setAutoCancel(true)
            .build()
        manager.notify(channel.id, id, notification)
    }
}
