package com.github.gwx90.revenera.feature.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.os.VibratorManager
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.allViews
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import dagger.Lazy
import java.io.File
import java.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsPlatformTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val owner = Robolectric.buildActivity(Activity::class.java).setup()
    private val db = DatabaseModule.provideDatabase(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun prefs(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("$name.preferences_pb")
    }
    private val store = AppSettingsStore(prefs("settings"))
    private val implicit = ImplicitDataStore(prefs("implicit"))
    private val packageStore by lazy { HomePackageStore(prefs("packages")) }
    private val base = listOf(IconOption("write", "合写", true), IconOption("classic", "经典 V", false))
    private val extra = IconOption("dragon", "白龙娘", false)
    private val platform = object : SettingsPlatform {
        override val versionName = "1"
        override val versionCode = 1L
        override val edition = "foss"
        override suspend fun redactedLogs(maxBytes: Int) = ""
        var prompt: suspend () -> AuthResult = { AuthResult.SUCCESS }
        var prompts = 0
        override suspend fun authenticate(activity: Activity): AuthResult {
            assertSame(owner.get(), activity)
            prompts++
            return prompt()
        }
        override var dragonIconSupported = false
        override val icons = MutableStateFlow(base)
        val selections = mutableListOf<String>()
        var rejectSelection = false
        override suspend fun selectIcon(id: String) {
            if (rejectSelection) throw SecurityException("denied")
            selections += id
            icons.value = icons.value.map { it.copy(selected = it.id == id) }
        }
    }
    private val vm = SettingsViewModel(app, store, implicit, db, Lazy { error("sources") }, Lazy { error("disk") },
        WebDavStartup(app, store, implicit, Lazy { db }, Lazy { error("sources") }, Lazy { error("dispatcher") }),
        platform, ReaderConfigResolver(), SavedStateHandle(), Lazy { error("home modules") }, Lazy { packageStore })

    @After fun close() = runBlocking {
        vm.viewModelScope.cancel()
        scope.coroutineContext.job.cancelAndJoin()
        db.close()
        owner.pause().stop().destroy()
        Unit
    }

    @Test fun enablingAndDisablingRequireSuccessfulAuthentication() = runBlocking {
        for (enabled in listOf(true, false)) {
            vm.set(AppSettingsKeys.AUTHORIZATION_REQUIRED, JsonPrimitive(enabled))
            platform.prompt = {
                assertEquals(!enabled, store.current().authorizationRequired)
                AuthResult.SUCCESS
            }
            vm.setAuthorization(owner.get(), enabled)
            assertEquals(enabled, store.current().authorizationRequired)
        }
        assertEquals(2, platform.prompts)
    }

    @Test fun cancellationAndFailureKeepBothExistingLockStates() = runBlocking {
        for (enabled in listOf(false, true)) {
            store.update { it.copy(authorizationRequired = enabled) }
            for (result in listOf(AuthResult.CANCELLED, AuthResult.FAILED, AuthResult.UNAVAILABLE)) {
                vm.message.value = null
                platform.prompt = { result }
                vm.setAuthorization(owner.get(), !enabled)
                assertEquals(enabled, store.current().authorizationRequired)
                when (result) {
                    AuthResult.CANCELLED -> assertNull(vm.message.value)
                    AuthResult.UNAVAILABLE -> assertTrue(vm.message.value.orEmpty().contains("锁屏密码"))
                    else -> assertTrue(vm.message.value.orEmpty().contains("验证失败"))
                }
            }
        }
    }

    @Test fun aSecondTapCannotStartAnotherPromptAndCancellationReleasesIt() = runBlocking {
        platform.prompt = { awaitCancellation() }
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { vm.setAuthorization(owner.get(), true) }
        platform.prompt = { AuthResult.SUCCESS }
        vm.setAuthorization(owner.get(), true)
        assertEquals(1, platform.prompts)
        pending.cancelAndJoin()
        assertNull(vm.message.value)
        assertFalse(store.current().authorizationRequired)
        vm.setAuthorization(owner.get(), true)
        assertTrue(store.current().authorizationRequired)
    }

    @Test fun aSuccessFromAFinishingActivityCannotTurnOffTheLock() = runBlocking {
        store.update { it.copy(authorizationRequired = true) }
        platform.prompt = { owner.get().finish(); AuthResult.SUCCESS }
        vm.setAuthorization(owner.get(), false)
        assertTrue(store.current().authorizationRequired)
    }

    @Test fun disabledFlavorFiltersStaleOptionsAndRejectsHiddenAndAlreadySelectedIds() = runBlocking {
        platform.icons.value = base + extra
        assertEquals(base, vm.icons.first())
        vm.selectIcon(extra.id)
        vm.selectIcon("write")
        vm.selectIcon("classic")
        assertEquals(listOf("classic"), platform.selections)
        assertEquals("经典 V", vm.icons.first().single { it.selected }.name)
    }

    private fun fieldNodes() = WindowInspector.getGlobalWindowViews().flatMap { window ->
        window.allViews.filterIsInstance<RootForTest>().flatMap { root ->
            root.measureAndLayoutForTest()
            root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        }
    }
    private fun settle() = repeat(4) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
    }

    private fun clickField(label: String) {
        val button = fieldNodes().single { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == label }
        assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
    }

    private fun selectPackage(
        activity: ComponentActivity, sample: String, action: String = "从文件安装模块", onRead: () -> Unit = {},
    ) {
        val uri = Uri.parse("content://test/$sample.rvp")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
            onRead()
            File(checkNotNull(System.getProperty("home.package.samples")), "$sample.rvp").inputStream()
        }
        clickField(action)
        val host = shadowOf(activity)
        val picker = host.nextStartedActivityForResult.intent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
        host.receiveResult(picker, Activity.RESULT_OK, Intent().setData(uri))
    }

    private fun waitFor(label: String) = runBlocking {
        withTimeout(10_000) {
            while (true) {
                settle()
                val item = fieldNodes().firstOrNull {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }
                if (item != null && vm.operation.value == null) return@withTimeout item.config
                delay(10)
            }
            error(label)
        }
    }

    @Test fun signedModuleReviewRequiresConsentAndSupportsPauseAndRemoval() {
        ShadowChoreographer.setPaused(true)
        var reads = 0
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { activity ->
            activity.get().setContent { ReVeneraTheme { Column { ModulePackages(vm) } } }
            waitFor("从文件安装模块")
            selectPackage(activity.get(), "continue-reading-1.0.0") { reads++ }
            assertTrue(SemanticsProperties.Disabled in waitFor("安装"))
            clickField("取消")
            assertNull(vm.pendingPackage.value)
            assertTrue(runBlocking { packageStore.installed.first().isEmpty() })
            selectPackage(activity.get(), "continue-reading-1.0.0") { reads++ }
            waitFor("安装")
            clickField("我已核对发布者指纹")
            clickField("读取最近阅读记录")
            clickField("安装")
            waitFor("demo.home")
            val installed = runBlocking { packageStore.installed.first().single() }
            assertEquals(mapOf("demo.home.recent" to null), installed.grants)
            assertEquals(2, reads) // Once per picker result, including the dismissed review.
            clickField("demo.home")
            clickField("启用模块包")
            clickField("保存")
            waitFor("demo.home")
            val paused = runBlocking { packageStore.installed.first().single() }
            assertFalse(paused.enabled)
            assertTrue(paused.grants.isEmpty())
            val initial = HomeLayoutConfig.DEFAULT_B
            runBlocking {
                implicit.saveHomeLayout(initial, initial.copy(orderedIds = initial.orderedIds + "demo.home",
                    isCustomized = true))
            }
            clickField("demo.home")
            clickField("卸载模块")
            clickField("同时清除首页位置")
            clickField("确认卸载")
            waitFor("尚未安装模块包")
            assertTrue(runBlocking { packageStore.installed.first().isEmpty() })
            assertEquals(initial, runBlocking { implicit.homeLayout.first() })
        }
        settle()
    }

    @Test fun signedModuleWeeklyUpdateUsesTheSelectedPublisherWithoutReusingPermission() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { activity ->
            val host = activity.get()
            host.setContent { ReVeneraTheme { Column { ModulePackages(vm) } } }
            waitFor("从文件安装模块")
            selectPackage(host, "weekly-ranking-1.2.0")
            waitFor("安装")
            clickField("我已核对发布者指纹")
            clickField("查询漫画源排行")
            waitFor("暂无可用漫画源，请先安装并启用漫画源。")
            clickField("不授权")
            clickField("安装")
            waitFor("community.weekly")
            val first = runBlocking { packageStore.installed.first().single() }
            assertTrue(first.grants.isEmpty())
            runBlocking {
                packageStore.configure(first, true, mapOf("community.weekly.ranking" to "source_a"), setOf("source_a"))
            }
            waitFor("v1.2.0 · 已启用 · 已授权 1/1")
            clickField("community.weekly")
            selectPackage(host, "weekly-ranking-1.3.0", "从文件更新")
            waitFor("v1.2.0 → v1.3.0 · API 1")
            assertFalse(SemanticsProperties.Disabled in waitFor("更新"))
            clickField("更新")
            waitFor("v1.3.0 · 已启用 · 已授权 0/1")
            val updated = runBlocking { packageStore.installed.first().single() }
            assertEquals("1.3.0", updated.manifest.pluginVersion)
            assertTrue(updated.grants.isEmpty())
        }
        settle()
    }

    @Test fun exploreSelectionKeepsDefaultsUntilEdited() {
        val defaults = JsonArray(emptyList())
        val cleared = Json.parseToJsonElement("""["#none"]""")
        val custom = Json.parseToJsonElement("""["missing#0","feed#2"]""")
        assertEquals(defaults, saveSelection("explore_pages", defaults))
        assertEquals(cleared, saveSelection("explore_pages", cleared))
        assertEquals(custom, saveSelection("explore_pages", custom))
        assertEquals(cleared, saveSelection("explore_pages", defaults, "首页"))
    }

    @Test fun dailySelectionKeepsMissingSourceUntilExplicitReset() {
        val original = Json.parseToJsonElement("""{"enabled":false,"sources":["missing"],"tags":["tag"]}""")
        assertEquals(original, saveSelection("dailyRecommendations", original))
        assertEquals(Json.parseToJsonElement("""{"enabled":false,"sources":[],"tags":["tag"]}"""),
            saveSelection("dailyRecommendations", original, "使用全部漫画源"))
    }

    private fun saveSelection(key: String, value: JsonElement, action: String? = null): JsonElement {
        ShadowChoreographer.setPaused(true)
        var saved: JsonElement? = null
        val options = SourceOptions(mapOf("feed" to "漫画社"), mapOf("feed#1" to "首页", "feed#2" to "排行"))
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent { FieldDialog(key, value, options, vm, {}) { saved = it } }
            settle()
            action?.let(::clickField)
            clickField("保存")
        }
        settle()
        return checkNotNull(saved)
    }

    @Test fun settingsFieldsMaskSecretsValidateOnSaveAndKeepLineBreaks() {
        ShadowChoreographer.setPaused(true)
        var key by mutableStateOf("proxy")
        var saved: JsonElement? = null
        fun fields() = fieldNodes().map { it.config }.filter { SemanticsActions.SetText in it }
        fun edit(value: String) {
            assertTrue(fields().single()[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
            settle()
        }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                androidx.compose.runtime.key(key) {
                    if (key == "webdav") DavDialog(vm, emptyList()) {}
                    else FieldDialog(key, if (key == "proxy") JsonPrimitive("system") else JsonArray(emptyList()),
                        SourceOptions(), vm, {}) { saved = it }
                }
            }
            settle()
            assertTrue(SemanticsProperties.Password in fields().single())
            edit("missing-port")
            clickField("保存")
            assertNull(saved)
            assertTrue(SemanticsProperties.Error in fields().single())
            edit("direct")
            assertFalse(SemanticsProperties.Error in fields().single())
            clickField("保存")
            assertEquals(JsonPrimitive("direct"), saved)
            key = "blockedWords"
            settle()
            assertFalse(SemanticsProperties.Password in fields().single())
            edit("甲\n乙\n甲")
            clickField("保存")
            assertEquals(JsonArray(listOf(JsonPrimitive("甲"), JsonPrimitive("乙"))), saved)
            key = "webdav"
            settle()
            assertEquals(listOf(false, false, true), fields().map { SemanticsProperties.Password in it })
        }
        settle()
    }

    @Test
    @Config(qualifiers = "w360dp-h560dp-mdpi")
    fun detailBadgeStaysAlignedWhileTheBarCollapses() {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            lateinit var view: View
            host.get().setContent {
                ReVeneraTheme {
                    view = LocalView.current
                    SettingsContent(vm, {}, {}, {}, sectionId = "network")
                }
            }
            runBlocking {
                withTimeout(5000) {
                    do {
                        main.idleFor(Duration.ofMillis(32))
                        delay(5)
                    } while (vm.settings.value == null)
                }
            }
            val root = view as RootForTest
            fun measure(): Float {
                repeat(6) {
                    Snapshot.sendApplyNotifications()
                    main.idleFor(Duration.ofMillis(32))
                    root.measureAndLayoutForTest()
                }
                return assertSectionAlignment(root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false))
            }
            val expanded = measure()
            val start = SystemClock.uptimeMillis()
            fun swipe(action: Int, y: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, view.width / 2f, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                view.dispatchTouchEvent(event)
                event.recycle()
                main.idleFor(Duration.ofMillis(32))
            }
            swipe(MotionEvent.ACTION_DOWN, expanded + 240f)
            swipe(MotionEvent.ACTION_MOVE, expanded + 200f)
            swipe(MotionEvent.ACTION_MOVE, expanded + 60f)
            swipe(MotionEvent.ACTION_UP, expanded + 60f)
            assertTrue("Top bar did not collapse", measure() < expanded - 32f)
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test
    @Config(qualifiers = "w400dp-h1200dp-mdpi")
    fun floatingSearchFollowsDockVisibilityWithoutForgettingItsValue() = checkFloatingSearch(reduced = false)

    @Test
    @Config(qualifiers = "w400dp-h1200dp-mdpi")
    fun floatingSearchSnapsWithReducedMotion() = checkFloatingSearch(reduced = true)

    private class SelectionProbe : ReVeneraHaptics, HapticFeedback {
        var ticks = 0
        override fun tap() = error("Expected selection")
        override fun longPress() = error("Expected selection")
        override fun select() { ticks++ }
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = error("Platform feedback")
    }

    private fun View.touch(point: Offset, cancel: Boolean = false) {
        val time = SystemClock.uptimeMillis()
        val end = if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
        for (action in listOf(MotionEvent.ACTION_DOWN, end)) {
            val event = MotionEvent.obtain(time, time, action, point.x, point.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            val handled = dispatchTouchEvent(event)
            event.recycle()
            if (action == MotionEvent.ACTION_DOWN) assertTrue(handled)
        }
    }

    private fun checkFloatingSearch(reduced: Boolean) = runBlocking {
        ShadowChoreographer.setPaused(true)
        val probe = SelectionProbe()
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            lateinit var view: View
            host.get().setContent {
                ReVeneraTheme {
                    view = LocalView.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(1f),
                        LocalReduceMotion provides reduced,
                        LocalReVeneraHaptics provides probe,
                    ) {
                        Box(Modifier.requiredSize(400.dp, 1200.dp)) {
                            SettingsContent(vm, {}, {}, {}, sectionId = "appearance")
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(16))
            val root = view as RootForTest
            val search = "在悬浮栏显示搜索"
            val dock = "悬浮底栏"
            fun row(title: String) = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).singleOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == title } == true
            }
            fun frame() {
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(16))
                root.measureAndLayoutForTest()
            }
            suspend fun await(description: String, ready: () -> Boolean) {
                repeat(120) {
                    frame()
                    if (ready()) return
                    delay(5)
                }
                fail("Timed out waiting for $description")
            }
            fun clickDock() {
                val before = probe.ticks
                assertTrue(row(dock)!!.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(before + 1, probe.ticks)
            }
            fun checked(name: String) = row(name)!!.config[SemanticsProperties.ToggleableState] == ToggleableState.On
            // The toggle semantics include the 2dp top padding on every non-leading row.
            fun searchHeight() = row("触感反馈")!!.boundsInRoot.top - row(dock)!!.boundsInRoot.bottom
            await("first appearance frame") { row("触感反馈") != null }
            val leadingHeight = row(dock)!!.boundsInRoot.height
            val full = leadingHeight + 2f
            assertEquals("initial search should already be expanded", full, searchHeight(), 0f)

            suspend fun settle(visible: Boolean, saved: Boolean) {
                // A spring can cross its target before settling.
                var stableFrames = 0
                await("dock=$visible, search=$saved") {
                    val ready = checked(dock) == visible && (row(search) != null) == visible &&
                        (!visible || checked(search) == saved) && searchHeight() == (if (visible) full else 0f)
                    stableFrames = if (ready) stableFrames + 1 else 0
                    stableFrames >= 3
                }
                assertEquals(visible, row(search) != null)
                assertEquals(saved, store.current().floatingBarSearch)
                if (visible) {
                    assertFalse(SemanticsProperties.Disabled in row(search)!!.config)
                } else {
                    val span = row("触感反馈")!!.boundsInRoot.bottom - row(dock)!!.boundsInRoot.bottom
                    assertEquals(2f, span - leadingHeight, 0f)
                }
            }
            suspend fun midFrame(opening: Boolean) {
                await("intermediate search height (opening=$opening)") {
                    checked(dock) == opening && searchHeight() in (0.2f * full)..(0.8f * full)
                }
                val item = requireNotNull(row(search))
                assertEquals("placement must follow clipped height", item.boundsInRoot.height, searchHeight(), 1f)
                if (!opening) {
                    assertTrue(SemanticsProperties.Disabled in item.config || SemanticsActions.OnClick !in item.config)
                    val before = probe.ticks
                    view.touch(item.boundsInRoot.center)
                    assertEquals(before, probe.ticks)
                }
            }
            settle(visible = true, saved = true)
            for (saved in listOf(true, false)) {
                if (!saved) {
                    val before = probe.ticks
                    view.touch(row(search)!!.boundsInRoot.center)
                    settle(visible = true, saved = false)
                    assertEquals(before + 1, probe.ticks)
                }
                for (opening in listOf(false, true)) {
                    clickDock()
                    if (reduced) {
                        await("dock switch update") { checked(dock) == opening }
                        assertEquals(if (opening) full else 0f, searchHeight(), 0f)
                        assertEquals(opening, row(search) != null)
                    } else midFrame(opening)
                    settle(opening, saved)
                }
            }
            if (!reduced) {
                clickDock()
                midFrame(opening = false)
                clickDock()
                settle(visible = true, saved = false)
            }
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test fun sectionBadgeHasOneNodeAndWideLayoutKeepsSelectionWithoutPushing() {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        var width by mutableStateOf(719.dp)
        var route by mutableStateOf<String?>(null)
        val opened = mutableListOf<String>()
        var pops = 0
        var customizations = 0
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            lateinit var view: View
            host.get().setContent {
                ReVeneraTheme {
                    view = LocalView.current
                    CompositionLocalProvider(LocalDensity provides Density(1f)) {
                        Box(Modifier.requiredSize(width, 1000.dp)) {
                            SettingsContent(vm, { pops++; route = null }, {}, {}, route,
                                onOpenSection = { opened += it; route = it },
                                onCustomizeHome = { customizations++ })
                        }
                    }
                }
            }
            fun nodes(merged: Boolean = false) = (view as RootForTest).let { root ->
                repeat(5) {
                    Snapshot.sendApplyNotifications()
                    main.idleFor(Duration.ofMillis(32))
                    root.measureAndLayoutForTest()
                }
                root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = merged)
            }
            fun badges() = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
                .filter { it.endsWith(".badge") }
            fun click(label: String) {
                val item = nodes(true).single {
                    SemanticsActions.OnClick in it.config &&
                        it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }
                assertTrue(item.config[SemanticsActions.OnClick].action!!.invoke())
            }
            main.idleFor(Duration.ofMillis(96))
            assertEquals(9, badges().distinct().size)
            click("外观")
            assertEquals(listOf("appearance"), opened)
            assertEquals(listOf("settings.appearance.badge"), badges())
            assertCustomizeHomeAction(nodes(true)) { customizations }
            width = 720.dp
            nodes()
            assertEquals(1, pops)
            assertEquals(9, badges().size)
            assertEquals("appearance", vm.selectedSectionId.value)
            assertCustomizeHomeAction(nodes(true)) { customizations }
            assertEquals(2, customizations)
            click("网络")
            nodes()
            assertEquals("network", vm.selectedSectionId.value)
            assertEquals(listOf("appearance"), opened)
            width = 719.dp
            nodes()
            assertEquals(listOf("settings.network.badge"), badges())
            assertEquals(listOf("appearance", "network"), opened)
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test fun compactCategoryAndDetailShareOnOpenAndReturn() {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        var route by mutableStateOf<String?>(null)
        lateinit var shared: SharedTransitionScope
        lateinit var view: View
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                view = LocalView.current
                ReVeneraTheme {
                    SharedTransitionLayout {
                        shared = this
                        AnimatedContent(route) { id ->
                            CompositionLocalProvider(
                                LocalSharedTransitionScope provides shared,
                                LocalAnimatedVisibilityScope provides this,
                            ) {
                                SettingsContent(vm, { route = null }, {}, {}, id,
                                    onOpenSection = if (id == null) ({ route = it }) else null)
                            }
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(96))
            val root = view as RootForTest
            fun frames(count: Int) = repeat(count) {
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(16))
                root.measureAndLayoutForTest()
            }
            frames(4)
            for (target in listOf("reader", null)) {
                route = target
                frames(4)
                assertTrue("No shared bounds going to $target", shared.isTransitionActive)
                frames(48)
                assertFalse(shared.isTransitionActive)
                val badges = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).count {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "settings.reader.badge"
                }
                assertEquals(1, badges)
            }
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test fun settingsHapticsFireOncePerChange() = checkSettingsGestures(true)
    @Test fun mutedSettingsHapticsStillAllowChanges() = checkSettingsGestures(false)

    private fun checkSettingsGestures(enabled: Boolean) {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        val changes = mutableListOf<Boolean>()
        var checked by mutableStateOf(false)
        val probe = SelectionProbe()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val vibrator = shadowOf(checkNotNull(activity.getSystemService(VibratorManager::class.java)).defaultVibrator)
            vibrator.setHasVibrator(true)
            lateinit var view: View
            activity.setContent {
                ReVeneraTheme(hapticFeedback = enabled) {
                    view = LocalView.current
                    CompositionLocalProvider(
                        LocalHapticFeedback provides probe,
                        LocalReVeneraHaptics provides if (enabled) probe else LocalReVeneraHaptics.current,
                    ) {
                        Column {
                            ToggleRow("Toggle", checked) {
                                checked = it
                                changes += it
                            }
                            IconPicker(vm)
                        }
                    }
                }
            }
            main.idleFor(Duration.ofMillis(128))
            val root = view as RootForTest
            fun touch(label: String?, cancel: Boolean = false) {
                root.measureAndLayoutForTest()
                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                val point = nodes.singleOrNull {
                    if (label == null) SemanticsProperties.ToggleableState in it.config &&
                        it.config.getOrNull(SemanticsProperties.Role) == Role.Switch
                    else it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }?.boundsInRoot?.center ?: error("Missing unique control $label: " +
                    nodes.map { it.config.getOrNull(SemanticsProperties.Text) to it.boundsInRoot })
                view.touch(point, cancel)
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(128))
            }
            touch("Toggle", cancel = true)
            touch(null, cancel = true)
            touch("经典 V", cancel = true)
            touch("合写")
            assertTrue(changes.isEmpty() && platform.selections.isEmpty())
            assertEquals(0, probe.ticks)
            touch("Toggle")
            assertEquals(listOf(true), changes)
            assertEquals(if (enabled) 1 else 0, probe.ticks)
            touch(null)
            assertEquals(listOf(true, false), changes)
            assertEquals(if (enabled) 2 else 0, probe.ticks)
            touch("经典 V")
            assertEquals(listOf("classic"), platform.selections)
            assertEquals(if (enabled) 3 else 0, probe.ticks)
            touch("经典 V")
            assertEquals(listOf("classic"), platform.selections)
            assertEquals(if (enabled) 3 else 0, probe.ticks)
            assertNull(vibrator.vibrationAttributesFromLastVibration)
        }
        main.idleFor(Duration.ofMillis(64))
    }

    @Test fun failedAliasSwitchKeepsTheCurrentSelectionAndAllowsRetry() = runBlocking {
        platform.rejectSelection = true
        vm.selectIcon("classic")
        assertEquals(base, vm.icons.first())
        assertTrue(vm.message.value.orEmpty().contains("图标失败"))
        platform.rejectSelection = false
        vm.selectIcon("classic")
        assertEquals("classic", vm.icons.first().single { it.selected }.id)
    }

    @Test fun supportedFlavorRequiresUnlockAndRechecksAvailabilityAtSelectionTime() = runBlocking {
        platform.dragonIconSupported = true
        assertEquals(base, vm.icons.first())
        vm.selectIcon(extra.id)
        assertTrue(platform.selections.isEmpty())
        platform.icons.value = base + extra
        assertEquals(base + extra, vm.icons.first())
        vm.selectIcon(extra.id)
        assertEquals(extra.id, vm.icons.first().single { it.selected }.id)
        platform.icons.value = base
        vm.selectIcon(extra.id)
        assertEquals(listOf(extra.id), platform.selections)
    }
}
