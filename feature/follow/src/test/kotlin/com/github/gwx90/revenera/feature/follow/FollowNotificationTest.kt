package com.github.gwx90.revenera.feature.follow

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.model.*
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class FollowNotificationTest : FollowUpdatesFixture() {
    private suspend fun FollowViewModel.awaitTest() = withTimeout(5_000) {
        while (sendingTest) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    @Test
    fun testNotificationPanelChecksChannelAndStopsWhenDismissed() = runBlocking {
        prepareServer()
        implicit.updateFollow { it.copy(unifiedPush = true) }
        val config = repository.configuration.first()
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        val open = mutableStateOf(true)
        val send = "发送测试通知"
        val manager = checkNotNull(app.getSystemService(NotificationManager::class.java))
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowChoreographer.setPaused(true)
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent {
                    if (open.value) FollowOptions(vm, config) { open.value = false }
                }
                awaitUi { label(send) != null }
                assertTrue(SemanticsProperties.Disabled in button(send))
                assertNotNull(label("UnifiedPush 未连接，当前使用定期同步。请先启用并连接分发器再测试。"))
                gateway.connection.value = FollowConnection("device", unifiedPushActive = true)
                awaitUi { SemanticsProperties.Disabled !in button(send) }
                shadowOf(manager).setNotificationsEnabled(false)
                button(send)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label("请在系统设置中允许应用发送通知") != null }
                assertEquals(0, gateway.testCalls.get())
                shadowOf(manager).setNotificationsEnabled(true)
                vm.message.value = "通知权限未授予，仍可在追更页查看更新"
                val entered = CompletableDeferred<Unit>()
                gateway.onTest = {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                button(send)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label("正在发送…") != null }
                assertNull(vm.message.value)
                assertTrue(SemanticsProperties.Disabled in button("正在发送…"))
                withTimeout(5_000) { entered.await() }
                button("完成")[SemanticsActions.OnClick].action!!.invoke()
                frames(3)
                vm.awaitTest()
                assertFalse(open.value)
                assertNull(vm.testMessage)
                assertEquals(1, gateway.testCalls.get())
                manager.createNotificationChannel(
                    NotificationChannel("follow.updates", "漫画追更", NotificationManager.IMPORTANCE_NONE),
                )
                open.value = true
                awaitUi { label(send) != null && SemanticsProperties.Disabled !in button(send) }
                button(send)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label("请在系统设置中开启「漫画追更」通知渠道") != null }
                assertEquals(1, gateway.testCalls.get())
            }
        } finally {
            vm.viewModelScope.cancel()
            frames()
        }
    }

    @Test
    fun testNotificationMapsResultsAndLimitsOnlyTheCurrentPairing() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        val document = Uri.parse("content://test/config")
        repository.pair(gateway.parseInvite("invite"), document)
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        try {
            suspend fun send(id: String = "device") {
                vm.sendTest(id)
                vm.awaitTest()
            }
            val reply = CompletableDeferred<FollowTestResult>()
            gateway.onTest = { reply.await() }
            vm.sendTest("device")
            vm.sendTest("device")
            assertTrue(vm.sendingTest)
            assertNull(repository.progress.value)
            reply.complete(FollowTestResult.SENT)
            vm.awaitTest()
            assertEquals("已发送，请检查系统通知", vm.testMessage)
            assertEquals(1, gateway.testCalls.get())
            send()
            assertTrue(vm.testMessage.orEmpty().contains("10 秒"))
            assertEquals(1, gateway.testCalls.get())
            for ((result, text) in listOf(
                FollowTestResult.RATE_LIMITED to "10 秒",
                FollowTestResult.UNAVAILABLE to "FCM 通道尚未就绪",
                FollowTestResult.UPSTREAM_FAILED to "推送服务发送失败",
            )) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
                gateway.onTest = { result }
                send()
                assertTrue(vm.testMessage.orEmpty().contains(text))
            }
            assertEquals(4, gateway.testCalls.get())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            gateway.onTest = { throw IOException("not for display") }
            send()
            assertEquals("无法连接追更服务器，请检查网络与配对状态", vm.testMessage)
            vm.unpair("device")
            vm.awaitPairing()
            assertNull(vm.testMessage)
            repository.pair(gateway.parseInvite("new"), document)
            gateway.onTest = { FollowTestResult.SENT }
            assertEquals(FollowTestResult.UNAVAILABLE, repository.sendTest("device"))
            send("replacement")
            assertEquals("已发送，请检查系统通知", vm.testMessage)
            assertEquals(6, gateway.testCalls.get())
            assertTrue(notifications.isEmpty())
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun testNotificationUnpairCancelsInFlightAndRejectsLateSuccess() = runBlocking {
        prepareServer()
        implicit.updateFollow { it.copy(unifiedPush = true) }
        gateway.connection.value = FollowConnection("device", unifiedPushActive = true)
        val entered = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<FollowTestResult>()
        gateway.onTest = {
            entered.complete(Unit)
            withContext(NonCancellable) { reply.await() }
        }
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        try {
            vm.sendTest("device")
            withTimeout(5_000) { entered.await() }
            vm.unpair("device")
            vm.sendTest("device")
            reply.complete(FollowTestResult.SENT)
            vm.awaitPairing()
            vm.awaitTest()
            assertNull(vm.testMessage)
            assertNull(gateway.connection.value.installation)
            assertEquals(1, gateway.testCalls.get())
        } finally {
            reply.cancel()
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun testNotificationRequiresActiveUnifiedPushAndPropagatesCancellation() = runBlocking {
        prepareServer()
        assertEquals(FollowTestResult.UNAVAILABLE, repository.sendTest("device"))
        implicit.updateFollow { it.copy(unifiedPush = true) }
        assertEquals(FollowTestResult.UNAVAILABLE, repository.sendTest("device"))
        assertEquals(0, gateway.testCalls.get())
        gateway.connection.value = FollowConnection("device", unifiedPushActive = true)
        val entered = CompletableDeferred<Unit>()
        gateway.onTest = {
            entered.complete(Unit)
            awaitCancellation()
        }
        val test = async { repository.sendTest("device") }
        withTimeout(5_000) {
            entered.await()
            repository.unpair("device")
            test.join()
        }
        assertTrue(test.isCancelled)
        assertNull(gateway.connection.value.installation)
    }

    @Test fun subscriptionAndPushNotifyOnceInEitherOrderAndManualStaysSilent() = runBlocking {
        prepareServer()
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(listOf(1), notifications)
        repository.check(CheckReason.PUSH)
        assertEquals(listOf(1), notifications)
        gateway.changes[FollowSource.JM] = mapOf("123" to 1_800_000_001L)
        repository.check(CheckReason.PUSH)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(listOf(1, 1), notifications)
        gateway.changes[FollowSource.JM] = mapOf("123" to 1_800_000_002L)
        repository.check(CheckReason.MANUAL)
        repository.check(CheckReason.PUSH)
        assertTrue(favorites.followPage("F", null).all { it.lastRemoteUpdate == 1_800_000_002L })
        assertEquals(listOf(1, 1), notifications)
    }

    @Test fun pushNotifiesOnceForFreshDynamicLoginAndIgnoresCachedIssue() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        runtime.eval("ComicSource.sources.extra.loadData = key => key + '_private'")
        implicit.setFollowCredential("device", "extra", true)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(repository.configuration.first().accepted("extra"))
        gateway.issue = "login"
        repository.check(CheckReason.SESSION)
        assertEquals("token_private", gateway.snapshots.first().second.single().token)
        assertEquals(1, sessionAlerts)
        gateway.issue = null
        repository.check(CheckReason.SESSION)
        assertEquals("login", repository.configuration.first().routes.issues["extra"])
        assertEquals(1, sessionAlerts)
    }

    @Test fun mixedDynamicAndBuiltinPushNotifiesOnceAfterRoomCasAndNeverChecksAcceptedLocally() = runBlocking {
        pairDynamic()
        installJm()
        registrar.onSourceInstalled("jm")
        installExtra()
        gateway.dynamicChanges = mapOf("extra" to mapOf("x" to 1_800_000_000L))
        repository.check(CheckReason.PUSH)
        repository.check(CheckReason.PUSH)
        repository.check(CheckReason.PERIODIC)
        assertEquals(listOf(2), notifications)
        assertEquals(0, localCalls())
        assertEquals(listOf("123"), gateway.sent.getValue(FollowSource.JM).ids)
        assertEquals(listOf("x"), gateway.snapshots.last().second.single().ids)
        assertTrue(favorites.folderItems("F").all { it.hasNewUpdate })
        assertEquals(1, gateway.discoveries)
    }

    @Test fun absentBuiltinFallsBackAndNotifiesNormalizedAliasesOnce() = runBlocking {
        gateway.omitted = setOf("jm")
        pairDynamic(FollowMode.PRIVATE_FCM)
        sources.install(localScript("别名").replace("extra", "jm"), "jm.js")
        registrar.onSourceInstalled("jm")
        for (id in listOf("JM123", "123")) favorites.addToFolder("F", Comic(id, "Alias", "jm"))
        repository.check(CheckReason.MANUAL)
        assertEquals(setOf("jm"), repository.configuration.first().localKeys)
        runtime.eval("ComicSource.sources.jm.day = 2")
        repository.check(CheckReason.PERIODIC)
        assertEquals(listOf(1), notifications)
        assertTrue(gateway.sent.isEmpty())
        assertTrue(favorites.folderItems("F").all { it.hasNewUpdate })
        implicit.setFollowSource("device", FollowSource.JM, false)
        assertTrue(repository.configuration.first().localKeys.isEmpty())
    }
}
