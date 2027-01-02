package com.github.gwx90.revenera.feature.follow

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class FollowOptionsTest : FollowUpdatesFixture() {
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

    @Test fun privateFcmOptionsFollowLiveSourcesAndOnlyOfferRemovalForMissingGrants() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
        implicit.setFollowSource("device", FollowSource.JM, true)
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        ShadowChoreographer.setPaused(true)
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent {
                    // Opening settings on a cold start can precede the first saved configuration.
                    FollowOptions(vm, vm.config.collectAsState().value) {}
                }
                val missing = "禁漫天堂"
                val local = "独立源"
                val timer = "每 6 小时检查一次"
                awaitUi { label(missing) != null }
                assertNull(label(timer))
                button(missing)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label(missing) == null }
                assertNotNull(implicit.pendingFollowRevocation("device"))
                installExtra()
                awaitUi { label(local) != null && label(timer) != null }
                assertNotNull(label("定期检查仅用非计费 Wi-Fi"))
                assertNotNull(label("电量不足时暂停定期检查"))
                button(local)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label(timer) == null }
                assertEquals(ToggleableState.Off, button(local)[SemanticsProperties.ToggleableState])
                sources.replace(requireNotNull(sources.find("extra")), localScript("改名"))
                awaitUi { label("改名") != null }
                assertNull(label(timer))
                assertTrue(sources.remove("extra"))
                registrar.onSourceRemoved("extra")
                awaitUi { label("改名") == null }
                assertNull(label(timer))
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

    @Test fun privateFcmShowsOnlySourceNamesAndOptOutStillStopsBothChannels() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        gateway.issue = "source_untrusted"
        repository.check(CheckReason.MANUAL)
        assertEquals(1, localCalls())
        assertTrue(repository.configuration.first().periodic)
        installCopy()
        registrar.onSourceInstalled("copy_manga")
        sources.install(localScript("哔卡").replace("extra", "picacg"), "picacg.js")
        registrar.onSourceInstalled("picacg")
        implicit.setFollowCredential("device", "picacg", true)
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        ShadowChoreographer.setPaused(true)
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent { FollowOptions(vm, vm.config.collectAsState().value) {} }
                val names = listOf("哔卡", "Demo", "独立源")
                awaitUi { names.all { label(it) != null } }
                for (name in names) assertEquals(ToggleableState.On, button(name)[SemanticsProperties.ToggleableState])
                val labels = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                assertFalse(labels.any { "令牌" in it.text || "Cookie" in it.text || "凭据" in it.text })
                assertEquals(setOf("picacg"), implicit.current().followCredentials["device"])
                assertFalse(implicit.current().allowCopySession("device"))
                button("独立源")[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label("独立源")?.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.Off }
                assertFalse(repository.configuration.first().periodic)
                repository.check(CheckReason.MANUAL)
                assertEquals(1, localCalls())
            }
        } finally {
            vm.viewModelScope.cancel()
            frames()
        }
    }
}
