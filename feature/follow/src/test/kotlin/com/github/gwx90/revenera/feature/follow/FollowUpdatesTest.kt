package com.github.gwx90.revenera.feature.follow

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.allViews
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.model.*
import com.github.gwx90.revenera.core.network.*
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FollowUpdatesTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val favorites = LocalFavoritesRepository(db.favoriteDao())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun store(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        File(app.filesDir, "$name.preferences_pb")
    }
    private val settings = AppSettingsStore(store("settings"))
    private val implicit = ImplicitDataStore(store("implicit"))
    private val http = ReVeneraHttpClient(object : OkHttpClientProvider {
        override suspend fun currentClient() = error("Unexpected external request")
    }, MemoryResponseCache(), CloudflareChallengeCoordinator())
    private val dispatcher = JsMessageDispatcher(app, http, RoomCookieJar(db.cookieDao()))
    private val runtime = QuickJsRuntime(app, dispatcher)
    private val sources = ComicSourceManager(app, ComicSourceParser(app, runtime), runtime)
    private val gateway = TestGateway()
    private val notifications = mutableListOf<Int>()
    private val repository = FollowUpdatesRepository(
        favorites, settings, implicit, { sources }, gateway, { notifications.add(it) }, Dispatchers.IO,
    )

    @Before
    fun prepare() = runBlocking {
        favorites.createFolder("F")
        settings.update { it.copy(followUpdatesFolder = "F") }
    }

    @After
    fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        runtime.close()
        dispatcher.close()
        db.close()
    }

    @Test
    fun localUsesRealQuickJsAndKeepsFailedBooksIndependent() = runBlocking {
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "demo"
                version = "1.0.0"
                day = 1
                active = 0
                peak = 0
                comic = {loadInfo: async id => {
                    if (id === "bad") throw Error("offline")
                    this.peak = Math.max(this.peak, ++this.active)
                    await new Promise(resolve => setTimeout(resolve, 30))
                    this.active--
                    return { title: id, updateTime: "2026-3-" + this.day }
                }}
            }
        """.trimIndent(), "demo.js")
        for (id in (1..7).map { it.toString() } + "bad") favorites.addToFolder("F", Comic(id, id, "demo"))
        assertNull(repository.check(CheckReason.PERIODIC))
        assertTrue(repository.check(CheckReason.MANUAL)!!.message.contains("失败 1 本"))
        val books = favorites.folderItems("F")
        assertEquals(7, books.count { it.lastUpdateTime == "2026-03-01" })
        assertTrue(books.none { it.hasNewUpdate })
        assertTrue((runtime.eval("ComicSource.sources.demo.peak") as Number).toInt() in 1..3)
        runtime.eval("ComicSource.sources.demo.day = 2")
        implicit.updateFollow { it.copy(localEnabled = true) }
        repository.check(CheckReason.PERIODIC)
        assertEquals(7, favorites.observeFollowing("F", true, 100).first().size)
        favorites.markAllFollowRead("F")
        repository.check(CheckReason.PERIODIC)
        assertEquals(listOf(7), notifications)
        assertTrue(favorites.observeFollowing("F", true, 100).first().isEmpty())
    }

    private fun workManager() = try {
        WorkManager.getInstance(app)
    } catch (_: IllegalStateException) {
        WorkManager.initialize(app, Configuration.Builder().build())
        WorkManager.getInstance(app)
    }

    @Test
    fun scheduleUpdatesInPlaceAndStopsWhenDisabledOrFolderDeleted() = runBlocking {
        val work = workManager()
        val scheduler = FollowScheduler(app, repository, favorites, Dispatchers.IO)
        val watch = scope.launch { scheduler.observe(work) }
        fun scheduled() = work.getWorkInfosForUniqueWork(PERIODIC_WORK).get(5, TimeUnit.SECONDS)
            .filterNot { it.state.isFinished }

        suspend fun awaitHours(hours: Long): WorkInfo? = withTimeout(8_000) {
            while (true) {
                val requests = scheduled()
                if (hours == 0L && requests.isEmpty()) break
                if (requests.singleOrNull()?.periodicityInfo?.repeatIntervalMillis == TimeUnit.HOURS.toMillis(hours)) break
                delay(25)
            }
            scheduled().singleOrNull()
        }
        try {
            assertFalse(repository.configuration.first().periodic)
            assertTrue(scheduled().isEmpty())
            implicit.updateFollow { it.copy(localEnabled = true) }
            val first = requireNotNull(awaitHours(6))
            assertTrue(first.constraints.requiresBatteryNotLow())
            assertEquals(NetworkType.UNMETERED, first.constraints.requiredNetworkType)
            implicit.updateFollow { it.copy(intervalHours = 1, wifiOnly = false) }
            val changed = requireNotNull(awaitHours(1))
            assertEquals(first.id, changed.id)
            assertEquals(NetworkType.CONNECTED, changed.constraints.requiredNetworkType)
            assertTrue(changed.constraints.requiresBatteryNotLow())
            implicit.updateFollow { it.copy(localEnabled = false) }
            assertNull(awaitHours(0))
            implicit.updateFollow { it.copy(localEnabled = true, intervalHours = 24) }
            assertNotNull(awaitHours(24))
            favorites.createFolder("other")
            settings.update { it.copy(followUpdatesFolder = "other") }
            favorites.deleteFolder("F")
            assertEquals("other", repository.configuration.first().folder)
            assertNotNull(awaitHours(24))
            favorites.deleteFolder("other")
            assertNull(awaitHours(0))
            withTimeout(3_000) { settings.settings.first { it.followUpdatesFolder == null } }
            favorites.createFolder("other")
            assertNull(repository.configuration.first().folder)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test
    fun runtimeNetworkCheckRejectsUnmeteredCellularAndMeteredWifiByDefault() {
        fun network(transport: Int, free: Boolean) = ShadowNetworkCapabilities.newInstance().apply {
            val shadow = shadowOf(this)
            shadow.addTransportType(transport)
            shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (free) shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
        val cellular = network(NetworkCapabilities.TRANSPORT_CELLULAR, true)
        assertFalse(FollowCheckWorker.canCheck(null, false))
        assertFalse(FollowCheckWorker.canCheck(cellular, true))
        assertFalse(FollowCheckWorker.canCheck(network(NetworkCapabilities.TRANSPORT_WIFI, false), true))
        assertTrue(FollowCheckWorker.canCheck(network(NetworkCapabilities.TRANSPORT_WIFI, true), true))
        assertTrue(FollowCheckWorker.canCheck(cellular, false))
    }

    private suspend fun installJm() {
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "jm"
                version = "1.0.0"
            }
        """.trimIndent(), "jm.js")
        favorites.addToFolder("F", Comic("JM123", "One", "jm"))
        favorites.addToFolder("F", Comic("123", "One alias", "jm"))
    }

    private suspend fun prepareServer() {
        installJm()
        repository.pair(gateway.parseInvite("invite"), null)
        assertTrue(repository.configuration.first().permissions.isEmpty())
        implicit.setFollowSource("device", FollowSource.JM, true)
    }

    @Test
    fun serverRejectsAnOversizedRosterWithoutReplacingPreviousSubscriptions() = runBlocking {
        prepareServer()
        val book = favorites.folderItems("F").first()
        favorites.importFolder("many", (1..500).map { book.copy(comicId = it.toString()) })
        settings.update { it.copy(followUpdatesFolder = "many") }
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(500, gateway.sent.getValue(FollowSource.JM).ids.size)
        favorites.addToFolder("many", Comic("JM501", "Extra", "jm"))
        val report = requireNotNull(repository.check(CheckReason.SUBSCRIPTIONS))
        assertTrue(report.message.contains("500"))
        assertEquals(FollowSyncState.UNAVAILABLE, report.state)
        assertEquals(1, gateway.calls.get())
        assertEquals(0, gateway.unsubscribeCount)
        implicit.setFollowSource("device", FollowSource.COPY, true)
        implicit.setFollowSource("device", FollowSource.COPY, false)
        assertEquals(FollowSyncState.REMOVED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(1, gateway.unsubscribeCount)
        assertNull(implicit.pendingFollowRevocation("device"))
    }

    private suspend fun FollowViewModel.awaitPairing() = withTimeout(5_000) {
        while (pairing.value) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    private suspend fun FollowViewModel.awaitTest() = withTimeout(5_000) {
        while (sendingTest) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    private fun frames(count: Int = 1) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
    }

    private fun nodes() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
        .filter { it.isAttachedToWindow }.filterIsInstance<RootForTest>().flatMap {
            it.measureAndLayoutForTest()
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        }.toList()

    private fun textNode(text: String) = nodes().singleOrNull {
        it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == text
    }

    private fun label(text: String) = textNode(text)?.config

    private fun button(text: String) = checkNotNull(label(text)) { text }

    private fun awaitUi(ready: () -> Boolean) {
        repeat(40) {
            frames()
            if (ready()) return
        }
        error("Follow options did not settle")
    }

    @Test
    @Config(qualifiers = "w400dp-h820dp-mdpi")
    fun emptyUnreadGridPullIsSingleFlightAndChangingFolderStopsIt() = runBlocking {
        prepareServer()
        favorites.createFolder("other")
        gateway.hold = true
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        ShadowChoreographer.setPaused(true)
        suspend fun waitFor(ready: () -> Boolean) = withTimeout(5_000) {
            while (!ready()) {
                frames()
                delay(5)
            }
        }
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent { FollowContent(vm, {}, { _, _, _, _, _ -> }) }
                frames()
                waitFor { label("暂无更新") != null && vm.config.value.folder == "F" }
                assertFalse(vm.isRefreshing)
                val view = host.get().window.decorView
                val down = SystemClock.uptimeMillis()
                for (i in 0..15) {
                    val action = when (i) {
                        0 -> MotionEvent.ACTION_DOWN
                        15 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        view.width / 2f, view.height - 340f + 20f * i, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    view.dispatchTouchEvent(event)
                    event.recycle()
                    frames()
                }
                waitFor { gateway.entered.isCompleted && label("取消检查") != null }
                assertTrue(vm.isRefreshing)
                vm.refresh()
                frames(4)
                assertTrue(vm.isRefreshing)
                assertEquals(1, gateway.calls.get())
                vm.select("other")
                waitFor { vm.config.value.folder == "other" && !vm.isRefreshing }
                assertNull(repository.progress.value)
                assertEquals(1, gateway.calls.get())
            }
        } finally {
            vm.viewModelScope.cancel()
            frames()
        }
    }

    @Test fun followOptionsLocalAndSelfHostedScrollToLastHourAndDismiss() {
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        val open = mutableStateOf(true)
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                if (open.value) FollowOptions(vm, vm.config.collectAsState().value) { open.value = false }
            }
            frames(20)
            fun click(text: String) {
                button(text)[SemanticsActions.OnClick].action!!.invoke()
                frames(12)
            }
            assertEquals(Role.Switch, button("定期检查")[SemanticsProperties.Role])
            assertEquals(ToggleableState.Off, button("定期检查")[SemanticsProperties.ToggleableState])
            click("定期检查")
            awaitUi { label("定期检查")?.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On }
            click("定期检查")
            awaitUi { label("定期检查")?.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.Off }
            click("自建服务器")
            assertNotNull(label("扫码"))
            assertNull(label("选择 google-services.json"))
            click("每 6 小时检查一次")
            assertTrue(button("6 小时")[SemanticsProperties.Selected])
            assertFalse(button("24 小时")[SemanticsProperties.Selected])
            val scroll = nodes().last { SemanticsActions.ScrollBy in it.config }.config
            val range = scroll[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(range.maxValue() > 0)
            scroll[SemanticsActions.ScrollBy].action!!.invoke(0f, range.maxValue())
            awaitUi { range.value() == range.maxValue() }
            assertFalse(checkNotNull(textNode("24 小时")).boundsInRoot.isEmpty)
            click("24 小时")
            awaitUi { label("每 24 小时检查一次") != null }
            click("每 24 小时检查一次")
            assertTrue(button("24 小时")[SemanticsProperties.Selected])
            click("24 小时")
            click("完成")
            awaitUi { !open.value }
        }
        frames()
    }

    @Test fun followOptionsPredictiveBackCancelsThenClosesSheet() {
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        val open = mutableStateOf(true)
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                if (open.value) FollowOptions(vm, FollowConfig()) { open.value = false }
            }
            frames(20)
            val dialog = ShadowDialog.getLatestDialog()
            assertTrue(nodes().any { SemanticsActions.Dismiss in it.config })
            val back = (dialog as OnBackPressedDispatcherOwner).onBackPressedDispatcher
            fun drag() {
                back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
                back.dispatchOnBackProgressed(BackEventCompat(100f, 80f, .6f, BackEventCompat.EDGE_LEFT))
                frames(3)
            }
            drag()
            back.dispatchOnBackCancelled()
            frames(15)
            assertTrue(dialog.isShowing && open.value)
            drag()
            back.onBackPressed()
            frames(20)
            assertFalse(open.value)
            assertFalse(dialog.isShowing)
            assertFalse(host.get().isFinishing)
        }
        frames()
    }

    @Test fun privateFcmDocumentSurvivesPrivacyLockBeforePasting() = pairingAcrossLock(fileFirst = true)

    @Test fun privateFcmInviteSurvivesPrivacyLockBeforeChoosingFile() = pairingAcrossLock(fileFirst = false)

    private fun pairingAcrossLock(fileFirst: Boolean) = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        val config = FollowConfig(policy = FollowPreferences(mode = gateway.serverMode))
        val unlocked = mutableStateOf(true)
        val document = Uri.parse("content://test/google-services.json")
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setContent {
                if (unlocked.value) FollowOptions(vm, config) {}
            }
            awaitUi { label("选择 google-services.json") != null }
            val preview = "即将配对 https://test.invalid"
            fun chooseFile() {
                button("选择 google-services.json")[SemanticsActions.OnClick].action!!.invoke()
                val picker = shadowOf(activity).nextStartedActivityForResult.intent
                shadowOf(activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(document))
                awaitUi { label("已选择配置，点击重选") != null }
            }
            fun paste() {
                fun field() = nodes().single { SemanticsActions.SetText in it.config }.config
                assertTrue(SemanticsProperties.Password in field())
                val setText = checkNotNull(field()[SemanticsActions.SetText].action)
                // Below the character limit but over the invitation's UTF-8 byte limit.
                setText(AnnotatedString("测".repeat(342)))
                awaitUi { SemanticsProperties.Error in field() }
                assertTrue(SemanticsProperties.Disabled in button("确认配对"))
                setText(AnnotatedString("new"))
                awaitUi { label(preview) != null }
                assertFalse(SemanticsProperties.Error in field())
                assertEquals("new", vm.pendingInvite.value)
            }
            if (fileFirst) chooseFile() else paste()
            unlocked.value = false
            awaitUi { nodes().none { SemanticsActions.SetText in it.config } }
            unlocked.value = true
            awaitUi { nodes().any { SemanticsActions.SetText in it.config } }
            if (fileFirst) paste() else chooseFile()
            fun ready() = SemanticsProperties.Disabled !in button("确认配对")
            assertTrue("input lost after lock", ready())
            assertEquals(document, vm.pendingDocument.value)
            assertEquals("new", vm.pendingInvite.value)
            vm.pair(FollowPairing("https://test.invalid") { throw IOException("pairing failed") })
            vm.awaitPairing()
            awaitUi { label("确认配对") != null }
            assertNotNull(vm.message.value)
            assertTrue(ready())
            button("确认配对")[SemanticsActions.OnClick].action!!.invoke()
            vm.awaitPairing()
            awaitUi { label("确认配对") != null && label("选择 google-services.json") != null }
            assertEquals("replacement", gateway.connection.value.installation)
            assertEquals(document, gateway.pairedDocument)
            assertNull(vm.pendingDocument.value)
            assertEquals("", vm.pendingInvite.value)
            assertFalse(ready())
            assertNull(label(preview))
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
    }

    @Test
    fun privateFcmRequiresTheDocumentAndDoesNotScheduleLocalChecks() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        implicit.updateFollow { it.copy(localEnabled = true) }
        val pairing = gateway.parseInvite("invite")
        assertTrue(tryFollow { repository.pair(pairing, null) }.isFailure)
        assertNull(gateway.connection.value.installation)
        repository.pair(pairing, Uri.parse("content://test/google-services.json"))
        assertEquals("device", gateway.connection.value.installation)
        assertTrue(repository.configuration.first().permissions.isEmpty())
        implicit.setFollowSource("device", FollowSource.JM, true)
        val config = repository.configuration.first()
        assertEquals(FollowMode.PRIVATE_FCM, config.policy.mode)
        assertTrue(config.subscribed)
        assertFalse(config.periodic)
        assertNull(repository.check(CheckReason.PERIODIC))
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

    @Test
    fun privateFcmSkipsOnlySubmittedExpiredSourcesAndRecoversOnFreshLogin() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
        installJm()
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "picacg"
                version = "1.0.0"
                length = 16
                get isLogged() { return true }
                loadData() { return "x".repeat(this.length) }
            }
        """.trimIndent(), "picacg.js")
        val id = "1234567890abcdef12345678"
        val source = FollowSource.PICACG
        favorites.addToFolder("F", Comic(id, "Pica", source.key))
        implicit.setFollowSource("device", source, true)
        implicit.setFollowSource("device", FollowSource.JM, true)
        gateway.changes[source] = mapOf(id to 1_800_000_000L)
        gateway.expiredSources = setOf(source, FollowSource.COPY)
        gateway.failedSources = setOf(source)
        val expired = requireNotNull(repository.check(CheckReason.PUSH))
        assertEquals(FollowSyncState.UNAVAILABLE, expired.state)
        assertEquals("登录已过期，请重新登录", expired.sources[source])
        assertTrue(expired.message.contains("重新登录"))
        assertFalse(FollowSource.COPY in expired.sources)
        assertTrue(favorites.folderItems("F").filter { it.sourceKey == "jm" }.all { it.hasNewUpdate })
        assertFalse(favorites.folderItems("F").single { it.sourceKey == source.key }.hasNewUpdate)
        gateway.failedSources = setOf(FollowSource.JM)
        val mixed = requireNotNull(repository.check(CheckReason.MANUAL))
        assertEquals(FollowSyncState.RETRYING, mixed.state)
        assertEquals("同步失败", mixed.sources[FollowSource.JM])
        assertEquals("登录已过期，请重新登录", mixed.sources[source])
        runtime.eval("ComicSource.sources.picacg.length = 17")
        gateway.expiredSources = setOf(FollowSource.COPY)
        gateway.failedSources = emptySet()
        val recovered = requireNotNull(repository.check(CheckReason.MANUAL))
        assertEquals(FollowSyncState.SYNCED, recovered.state)
        assertEquals("1 本", recovered.sources[source])
        assertTrue(favorites.folderItems("F").single { it.sourceKey == source.key }.hasNewUpdate)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun subscriptionsRequireAnInitializedSourceAndSendOnlyAuthorizedIds() = runBlocking {
        prepareServer()
        favorites.addToFolder("F", Comic("42", "Private", "baihehui"))
        implicit.setFollowSource("device", FollowSource.YAMIBO, true)
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(0, gateway.calls.get())
        assertEquals(0, gateway.unsubscribeCount)
        implicit.setFollowSource("device", FollowSource.YAMIBO, false)
        implicit.updateFollow { it.copy(unifiedPush = true) }
        gateway.failedSources = setOf(FollowSource.JM)
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.PERIODIC)?.state)
        assertNotNull(implicit.pendingFollowRevocation("device"))
        assertTrue(favorites.observeFollowing("F", true, 100).first().isEmpty())
        gateway.failedSources = emptySet()
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.PUSH)?.state)
        assertNull(implicit.pendingFollowRevocation("device"))
        assertTrue(gateway.useEndpoint)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        assertEquals(listOf("123"), gateway.sent.getValue(FollowSource.JM).ids)
        assertEquals("", gateway.sent.getValue(FollowSource.JM).token)
        assertEquals(2, favorites.observeFollowing("F", true, 100).first().size)
        favorites.markAllFollowRead("F")
        repository.check(CheckReason.PERIODIC)
        assertTrue(favorites.observeFollowing("F", true, 100).first().isEmpty())
        implicit.setFollowSource("device", FollowSource.JM, false)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(1, gateway.unsubscribeCount)
        assertNull(repository.check(CheckReason.PUSH))
    }

    private suspend fun prepareCopy() {
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "copy_manga"
                version = "1.0.0"
                get isLogged() { return true }
                loadData(key) { return key === "token" ? "test-copy-token" : null }
            }
        """.trimIndent(), "copy_manga.js")
        favorites.addToFolder("F", Comic("chapter", "Copy", "copy_manga"))
        repository.pair(gateway.parseInvite("invite"), null)
        implicit.setFollowSource("device", FollowSource.COPY, true)
    }

    private suspend fun shareCopy() {
        prepareCopy()
        implicit.setPrivateFollowCopySession("device", true)
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals("test-copy-token", gateway.sent.getValue(FollowSource.COPY).token)
    }

    @Test
    fun copySessionNeedsSeparateConsentAndCannotSurviveRevocation() = runBlocking {
        prepareCopy()
        suspend fun token(): String {
            repository.check(CheckReason.MANUAL)
            return gateway.sent.getValue(FollowSource.COPY).token
        }
        assertEquals("", token())
        implicit.setPrivateFollowCopySession("device", true)
        assertEquals("test-copy-token", token())
        implicit.setFollowSource("device", FollowSource.COPY, false)
        implicit.setFollowSource("device", FollowSource.COPY, true)
        assertEquals("", token())
    }

    @Test
    fun revokedSessionSendsEmptyTokenDespiteMissingSourceThenResumesNormalProtection() = runBlocking {
        shareCopy()
        implicit.setFollowSource("device", FollowSource.YAMIBO, true)
        // A routine refresh must leave all remote subscriptions alone while a source is missing.
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(1, gateway.calls.get())
        implicit.setPrivateFollowCopySession("device", false)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals("", gateway.sent.getValue(FollowSource.COPY).token)
        assertEquals(2, gateway.calls.get())
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(2, gateway.calls.get())
    }

    @Test
    fun revokedSourceClearsServerWithoutForgettingPairWhenRemainingSourceIsLoggedOut() = runBlocking {
        shareCopy()
        sources.install("""
            class Unauthenticated extends ComicSource {
                name = "Picacg"
                key = "picacg"
                version = "1.0.0"
                get isLogged() { return false }
            }
        """.trimIndent(), "picacg.js")
        favorites.addToFolder("F", Comic("1234567890abcdef12345678", "Pica", "picacg"))
        implicit.setFollowSource("device", FollowSource.PICACG, true)
        implicit.setFollowSource("device", FollowSource.COPY, false)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(1, gateway.unsubscribeCount)
        assertTrue(gateway.sent.isEmpty())
        assertEquals("device", gateway.connection.value.installation)
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(1, gateway.unsubscribeCount)
    }

    @Test
    fun offlineRevocationRetriesWithoutDroppingReadySources() = runBlocking {
        shareCopy()
        installJm()
        implicit.setFollowSource("device", FollowSource.JM, true)
        implicit.setFollowSource("device", FollowSource.YAMIBO, true)
        implicit.setFollowSource("device", FollowSource.COPY, false)
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertTrue(FollowSource.COPY in gateway.sent)
        gateway.offline = false
        repository.check(CheckReason.MANUAL)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        assertEquals(0, gateway.unsubscribeCount)
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
    }

    @Test
    fun lastSourceRevocationCanRetryEvenWithoutAnActiveSubscription() = runBlocking {
        shareCopy()
        implicit.setFollowSource("device", FollowSource.COPY, false)
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        gateway.offline = false
        repository.check(CheckReason.MANUAL)
        assertTrue(gateway.sent.isEmpty())
        assertEquals("device", gateway.connection.value.installation)
        repository.check(CheckReason.MANUAL)
        assertEquals(1, gateway.unsubscribeCount)
    }

    @Test
    fun coldStartSchedulesFailedRemovalEvenWhenLastGrantIsGone() = runBlocking {
        shareCopy()
        implicit.setFollowSource("device", FollowSource.COPY, false)
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        val work = workManager()
        val scheduler = FollowScheduler(app, repository, favorites, Dispatchers.IO)
        val watch = scope.launch { scheduler.observe(work) }
        try {
            withTimeout(5_000) { work.getWorkInfosForUniqueWorkFlow(SUBSCRIPTION_WORK).first { it.isNotEmpty() } }
            assertFalse(repository.configuration.first().periodic)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test
    fun normalUnpairWaitsForRemoteAcknowledgement() = runBlocking {
        shareCopy()
        implicit.updateFollow { it.copy(unifiedPush = true) }
        val before = implicit.current()
        gateway.offline = true
        assertTrue(tryFollow { repository.unpair("device") }.isFailure)
        assertEquals(before, implicit.current())
        assertEquals("device", gateway.connection.value.installation)
        gateway.offline = false
        repository.unpair("device")
        assertNull(gateway.connection.value.installation)
        val after = implicit.current()
        assertTrue(after.enabledFollowSources("device").isEmpty())
        assertFalse(after.allowCopySession("device"))
        assertFalse(after.follow.unifiedPush)
        assertEquals(FollowMode.LOCAL, after.follow.mode)
    }

    @Test
    fun failedUnpairOffersLocalRemovalAndAllowsImmediatePairing() = runBlocking {
        shareCopy()
        implicit.updateFollow { it.copy(unifiedPush = true) }
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        vm.unpairLocal("device")
        vm.awaitPairing()
        assertNull(gateway.forgotten)
        gateway.offline = true
        vm.unpair("device")
        vm.awaitPairing()
        assertTrue(vm.message.value.orEmpty().contains("远端"))
        assertEquals("device", gateway.connection.value.installation)
        assertTrue(implicit.current().allowCopySession("device"))
        assertEquals("device", vm.unconfirmedUnpair.value)
        vm.unpairLocal("device")
        vm.awaitPairing()
        assertEquals("device", gateway.forgotten)
        assertEquals("test-copy-token", gateway.sent.getValue(FollowSource.COPY).token)
        assertNull(vm.message.value)
        assertNull(vm.unconfirmedUnpair.value)
        assertNull(gateway.connection.value.installation)
        val local = implicit.current()
        assertEquals(FollowMode.LOCAL, local.follow.mode)
        assertFalse(local.follow.unifiedPush)
        assertFalse(local.allowCopySession("device"))
        assertTrue(local.enabledFollowSources("device").isEmpty())

        vm.pair(gateway.parseInvite("new"))
        vm.awaitPairing()
        val replacement = repository.configuration.first()
        assertEquals("replacement", replacement.installation)
        assertEquals(FollowMode.SELF_HOSTED, replacement.policy.mode)
        assertTrue(replacement.permissions.isEmpty())
        assertFalse(replacement.copySession)
    }

    @Test
    fun manualPeriodicAndPushSerializeAndChangingFolderCancelsTheGeneration() = runBlocking {
        prepareServer()
        favorites.createFolder("other")
        gateway.hold = true
        val manual = async { repository.check(CheckReason.MANUAL) }
        withTimeout(5_000) { gateway.entered.await() }
        val periodic = async { repository.check(CheckReason.PERIODIC) }
        val push = async { repository.check(CheckReason.PUSH) }
        delay(100)
        assertEquals(1, gateway.calls.get())
        settings.update { it.copy(followUpdatesFolder = "other") }
        withTimeout(5_000) { joinAll(manual, periodic, push) }
        assertTrue(manual.isCancelled)
        assertEquals(1, gateway.calls.get())
        assertTrue(favorites.folderItems("F").none { it.hasNewUpdate })
        assertNull(repository.progress.value)
        gateway.hold = false
        settings.update { it.copy(followUpdatesFolder = "F") }
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(2, gateway.calls.get())
    }

    private class TestGateway : FollowPushGateway {
        override var serverMode = FollowMode.SELF_HOSTED
        override val connection = MutableStateFlow(FollowConnection())
        override val scanner = object : ActivityResultContract<Unit, String?>() {
            override fun createIntent(context: Context, input: Unit) = Intent("scan")
            override fun parseResult(resultCode: Int, intent: Intent?) = intent?.getStringExtra("invite")
        }
        var pairedDocument: Uri? = null
        val calls = AtomicInteger()
        val testCalls = AtomicInteger()
        var onTest: suspend () -> FollowTestResult = { FollowTestResult.UNAVAILABLE }
        val entered = CompletableDeferred<Unit>()
        var sent: Map<FollowSource, FollowSubscription> = emptyMap()
        var failedSources = emptySet<FollowSource>()
        var expiredSources = emptySet<FollowSource>()
        val changes = mutableMapOf(FollowSource.JM to mapOf("123" to 1_800_000_000L))
        var useEndpoint = false
        var hold = false
        var unsubscribeCount = 0
        var offline = false
        var forgotten: String? = null

        override fun parseInvite(raw: String) = FollowPairing("https://test.invalid") {
            check(connection.value.installation == null)
            pairedDocument = it
            val id = if (raw == "new") "replacement" else "device"
            connection.value = FollowConnection(id)
            id
        }

        override suspend fun sendTest(installation: String): FollowTestResult {
            check(installation == connection.value.installation)
            testCalls.incrementAndGet()
            return onTest()
        }

        override suspend fun sync(
            installation: String,
            sources: Map<FollowSource, FollowSubscription>,
            unifiedPush: Boolean,
        ): FollowSyncResult {
            entered.complete(Unit)
            calls.incrementAndGet()
            useEndpoint = unifiedPush
            if (hold) awaitCancellation()
            if (offline) throw IOException("relay offline")
            sent = sources
            return FollowSyncResult(changes, failedSources, expiredSources)
        }

        override suspend fun forgetLocal(installation: String) {
            check(connection.value.installation == installation)
            forgotten = installation
            connection.value = FollowConnection()
        }

        override suspend fun unsubscribe(installation: String, forget: Boolean) {
            if (offline) throw IOException("relay offline")
            unsubscribeCount++
            sent = emptyMap()
            if (forget) connection.value = FollowConnection()
        }
    }
}
