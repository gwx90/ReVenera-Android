package com.github.gwx90.revenera.feature.sources

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.core.view.allViews
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.feature.sources.domain.SourceAccountConfig
import com.github.gwx90.revenera.feature.sources.ui.AccountSection
import com.github.gwx90.revenera.feature.sources.ui.DebugEvaluatorRoute
import com.github.gwx90.revenera.feature.sources.ui.DebugEvaluatorViewModel
import com.github.gwx90.revenera.feature.sources.ui.SourceCatalogRoute
import com.github.gwx90.revenera.feature.sources.ui.SourceCatalogViewModel
import com.github.gwx90.revenera.feature.sources.ui.SourceDetailActions
import com.github.gwx90.revenera.feature.sources.ui.SourceDetailRoute
import com.github.gwx90.revenera.feature.sources.ui.SourceDetailViewModel
import com.github.gwx90.revenera.feature.sources.ui.SourcesRoute
import com.github.gwx90.revenera.feature.sources.ui.SourcesViewModel
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp")
class CatalogInputTest {
    private fun frames(count: Int = 5) {
        repeat(count) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
    }

    private fun await(ready: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (!ready() && System.nanoTime() < deadline) frames()
        assertTrue(ready())
        frames()
    }

    private fun RootForTest.textStart(value: String) =
        semanticsOwner.getAllSemanticsNodes(true).single { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == value }
        }.boundsInRoot.left

    @Test
    @Config(qualifiers = "w320dp-h800dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowDetailWrapsActionsAtDoubleFontScale() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    SourceDetailActions(busy = true, edit = {}, delete = {})
                }
            }
            frames()
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun action(label: String) = root.semanticsOwner.getAllSemanticsNodes(true).single { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
            }
            val edit = action("编辑脚本")
            val delete = action("删除")
            assertTrue(SemanticsProperties.Disabled in edit.config && SemanticsProperties.Disabled in delete.config)
            assertTrue(delete.boundsInRoot.top >= edit.boundsInRoot.bottom)
            assertEquals(edit.boundsInRoot.left, delete.boundsInRoot.left, 1f)
        }
    }

    @Test fun detailActionsStartAtTheSameInsetAsTheSourceAddress() {
        ShadowChoreographer.setPaused(true)
        SourcesTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            val address = "https://example.org/demo.js"
            runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key='demo'; name='Demo'; version='1.0.0'; url='$address';
                    }
                """.trimIndent(), "demo.js")
            }
            val model = SourceDetailViewModel(env.manager, env.cookieJar, env.repository)
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    host.get().setContent { SourceDetailRoute("demo", {}, model) }
                    await { !model.state.value.loading }
                    val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
                    val edit = root.semanticsOwner.getAllSemanticsNodes(true).single { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "编辑脚本" }
                    }
                    assertEquals(28 * host.get().resources.displayMetrics.density, root.textStart(address), 1f)
                    assertEquals(root.textStart(address), edit.boundsInRoot.left, 1f)
                    val delete = root.semanticsOwner.getAllSemanticsNodes(true).single { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "删除" }
                    }
                    assertEquals(edit.boundsInRoot.top, delete.boundsInRoot.top, 1f)
                    assertTrue(delete.config[SemanticsActions.OnClick].action!!.invoke())
                    frames(24)
                    assertTrue(WindowInspector.getGlobalWindowViews().asSequence()
                        .flatMap { it.allViews }.filterIsInstance<RootForTest>()
                        .flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }.any { node ->
                            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "删除源" }
                        })
                    assertTrue(env.manager.find("demo") != null)
                    runBlocking { env.implicit.setComicSourceEnabled("demo", false) }
                    model.delete()
                    await { model.state.value.deleted }
                    assertTrue(env.manager.find("demo") == null)
                    assertTrue(runBlocking { env.implicit.disabledComicSources.first().isEmpty() })
                }
            } finally {
                model.viewModelScope.cancel()
                frames()
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h900dp-mdpi")
    fun accountButtonsRemainReachableAndRespectBusyAcrossLoginStates() {
        ShadowChoreographer.setPaused(true)
        val loggedIn = mutableStateOf(false)
        val busy = mutableStateOf(false)
        val calls = mutableListOf<String>()
        val website = "https://example.org/login"
        val account = SourceAccountConfig(true, true, true, listOf("session"), website, null)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                AccountSection(
                    account, loggedIn.value, busy.value, "demo",
                    onLogin = { name, password -> calls += "$name/$password" },
                    onLoginWithCookies = { calls += it.single() },
                    onReLogin = { calls += "refresh" },
                    onLogout = { calls += "logout" },
                    onWebViewLogin = { calls += it },
                )
            }
            frames()
            val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val fields = root.semanticsOwner.getAllSemanticsNodes(true).filter { SemanticsActions.SetText in it.config }
            assertEquals(3, fields.size)
            fields.zip(listOf("demo", "password", "cookie")).forEach { (field, value) ->
                assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
            }
            fun checkButtons(vararg labels: String) {
                for (blocked in listOf(true, false)) {
                    busy.value = blocked
                    frames()
                    for (label in labels) {
                        val button = root.semanticsOwner.getAllSemanticsNodes(true).single { node ->
                            SemanticsActions.OnClick in node.config &&
                                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                        }
                        assertFalse(label, button.boundsInRoot.isEmpty)
                        assertEquals(label, blocked, SemanticsProperties.Disabled in button.config)
                        if (!blocked) assertTrue(label, button.config[SemanticsActions.OnClick].action!!.invoke())
                    }
                }
            }
            checkButtons("登录", "用 Cookie 登录", "浏览器登录")
            loggedIn.value = true
            checkButtons("重新登录", "退出登录")
            assertEquals(listOf("demo/password", "cookie", website, "refresh", "logout"), calls)
        }
        // Dispatch the disposed window's pending frame before Robolectric replaces its looper.
        frames()
    }

    @Test fun evaluatorHeadingsAlignWithScriptInput() {
        ShadowChoreographer.setPaused(true)
        SourcesTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            val model = DebugEvaluatorViewModel(env.manager)
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    host.get().setContent { DebugEvaluatorRoute({}, model) }
                    frames()
                    val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
                    val input = root.semanticsOwner.getAllSemanticsNodes(true).single {
                        SemanticsActions.SetText in it.config
                    }
                    for (heading in listOf("脚本", "结果")) {
                        assertEquals(input.boundsInRoot.left, root.textStart(heading), 1f)
                    }
                }
            } finally {
                model.viewModelScope.cancel()
                frames()
            }
        }
    }

    @Test
    @Config(qualifiers = "w420dp-h1200dp-mdpi")
    fun installedSourceActionsOpenSettingsAndRemoveOnlyTheChosenSource() {
        ShadowChoreographer.setPaused(true)
        SourcesTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            runBlocking {
                env.manager.install("class Demo extends ComicSource {key='sample'; name='Sample'; version='1.0.0'}", "demo.js")
            }
            val model = SourcesViewModel(env.repository)
            val opened = mutableListOf<String>()
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    val events = mutableListOf<String>()
                    val haptics = object : ReVeneraHaptics {
                        override fun tap() { events += "tap" }
                        override fun select() { events += "select" }
                        override fun longPress() { events += "longPress" }
                    }
                    host.get().setContent {
                        CompositionLocalProvider(LocalReVeneraHaptics provides haptics) {
                            SourcesRoute({}, {}, { opened += it }, {}, model)
                        }
                    }
                    await { !model.state.value.loading && !model.state.value.busy }
                    fun click(label: String) {
                        val action = WindowInspector.getGlobalWindowViews().asSequence()
                            .flatMap { it.allViews }.filterIsInstance<RootForTest>()
                            .flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }.single { node ->
                                label in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                            }.config
                        assertFalse(action.getOrNull(SemanticsProperties.Selected) == true)
                        assertTrue(action[SemanticsActions.OnClick].action!!.invoke())
                        frames(24)
                    }
                    val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
                    fun addresses() = root.semanticsOwner.getAllSemanticsNodes(true)
                        .filter { SemanticsActions.SetText in it.config }
                    val drafts = listOf("https://example.org/index.json", "https://example.org/source.js")
                    assertEquals(2, addresses().size)
                    val scale = host.get().resources.displayMetrics.density
                    assertEquals(12 * scale, root.textStart("源列表"), 1f)
                    assertEquals(12 * scale, addresses()[0].boundsInRoot.left, 1f)
                    assertEquals(28 * scale, root.textStart("添加源"), 1f)
                    assertEquals(28 * scale, addresses()[1].boundsInRoot.left, 1f)
                    assertEquals(12 * scale, root.textStart("已安装 1"), 1f)
                    addresses().forEachIndexed { index, field ->
                        assertEquals(ImeAction.Done, field.config[SemanticsProperties.ImeAction])
                        assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(drafts[index])))
                        frames()
                    }
                    assertEquals(drafts, addresses().map { it.config[SemanticsProperties.EditableText].text })
                    val list = root.semanticsOwner.getAllSemanticsNodes(true).single {
                        SemanticsActions.ScrollToIndex in it.config
                    }
                    assertTrue(list.config[SemanticsActions.ScrollBy].action!!.invoke(0f, list.size.height.toFloat()))
                    frames(32)
                    events.clear()
                    click("更多操作")
                    assertEquals(listOf("tap"), events)
                    click("设置")
                    assertEquals(listOf("tap", "tap"), events)
                    assertEquals(listOf("sample"), opened)
                    assertTrue(env.manager.find("sample") != null)
                    click("更多操作")
                    click("删除")
                    assertEquals(List(4) { "tap" }, events)
                    await { model.state.value.sources.isEmpty() }
                    assertEquals(12 * scale, root.textStart("还没有安装任何漫画源，先从上面的目录里挑一个。"), 1f)
                    assertTrue(env.manager.find("sample") == null)
                }
            } finally {
                model.viewModelScope.cancel()
                frames()
            }
        }
    }

    @Test fun emptyStorePullRefreshesInstalledSourcesAndRejectsConcurrentReload() {
        ShadowChoreographer.setPaused(true)
        SourcesTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            val model = SourcesViewModel(env.repository)
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    host.get().setContent { SourcesRoute({}, {}, {}, {}, model) }
                    await { !model.state.value.loading }
                    assertTrue(model.state.value.sources.isEmpty())
                    // The refresh indicator consumes nested scroll until its initial dismissal finishes.
                    frames(32)
                    runBlocking {
                        env.manager.install("class Demo extends ComicSource {key='added'; name='New'; version='1.0.0'}", "added.js")
                    }
                    val view = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
                    val down = SystemClock.uptimeMillis()
                    fun drag(action: Int, y: Float) {
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, view.width / 2f, y, 0)
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        view.dispatchTouchEvent(event)
                        event.recycle()
                        frames(1)
                    }
                    val start = view.height * .35f
                    drag(MotionEvent.ACTION_DOWN, start)
                    repeat(8) { drag(MotionEvent.ACTION_MOVE, start + view.height * .06f * (it + 1)) }
                    drag(MotionEvent.ACTION_UP, view.height * .83f)
                    await { model.state.value.sources.singleOrNull()?.key == "added" && !model.state.value.busy }
                    model.reload()
                    assertTrue(model.state.value.loading)
                    val scope = model.viewModelScope.coroutineContext.job
                    val jobs = scope.children.toList()
                    model.reload()
                    assertEquals(jobs, scope.children.toList())
                    // Selecting a catalog during a pull must not clear the refresh flag early.
                    model.selectCatalog("https://example.org/custom.json")
                    assertTrue(model.state.value.loading)
                    await { !model.state.value.busy && model.state.value.customAddress.endsWith("/custom.json") }
                    model.reload()
                    assertTrue(model.state.value.loading)
                    model.viewModelScope.cancel()
                    await { !model.state.value.loading && !model.state.value.busy }
                }
            } finally {
                model.viewModelScope.cancel()
                frames()
            }
        }
    }

    @Test fun confirmUpdateAllKeepsTheSelectedTargetsUntilTheViewModelConsumesThem() {
        ShadowChoreographer.setPaused(true)
        val offline = OkHttpClient.Builder().addInterceptor { chain ->
            val body = if (chain.request().url.encodedPath.endsWith(".js")) {
                "class Demo extends ComicSource {key='demo'; name='Demo'; version='1.1.0'}"
            } else """[{"name":"Demo","key":"demo","version":"1.1.0","fileName":"demo.js"}]"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        SourcesTestEnvironment(ApplicationProvider.getApplicationContext(), offline).use { env ->
            runBlocking {
                env.manager.install("class Demo extends ComicSource {key='demo'; name='Demo'; version='1.0.0'}", "demo.js")
            }
            val model = SourcesViewModel(env.repository)
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    host.get().setContent { SourcesRoute({}, {}, {}, {}, model) }
                    await { !model.state.value.loading && !model.state.value.busy }
                    model.checkUpdates()
                    await { model.state.value.pendingUpdates.size == 1 }
                    val confirm = WindowInspector.getGlobalWindowViews().asSequence()
                        .flatMap { it.allViews }.filterIsInstance<RootForTest>()
                        .flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }.single { node ->
                            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "全部更新" }
                        }
                    assertTrue(confirm.config[SemanticsActions.OnClick].action!!.invoke())
                    await { !model.state.value.busy && model.state.value.pendingUpdates.isEmpty() }
                    assertEquals("1.1.0", env.manager.find("demo")?.version)
                }
            } finally {
                model.viewModelScope.cancel()
                frames()
            }
        }
    }

    @Test fun firstTapOpensEditorAndTypingFiltersUntilCleared() {
        ShadowChoreographer.setPaused(true)
        val index = """[
            {"name":"Alpine","key":"alpha","version":"1.0.0","fileName":"alpha.js"},
            {"name":"Coast","key":"beta","version":"1.0.0","fileName":"beta.js"}
        ]"""
        val offline = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.encodedPath == "/offline.json") throw IOException("Offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(index.toResponseBody()).build()
        }.build()
        SourcesTestEnvironment(ApplicationProvider.getApplicationContext(), offline).use { env ->
            val model = SourceCatalogViewModel(env.repository)
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    host.get().setContent {
                        SourceCatalogRoute("https://example.org/index.json", {}, model)
                    }
                    await { model.state.value.entries.size == 2 }
                    val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
                    assertEquals(12 * host.get().resources.displayMetrics.density,
                        root.textStart("https://example.org/index.json"), 1f)
                    val view = root as View
                    fun nodes() = root.run {
                        measureAndLayoutForTest()
                        semanticsOwner.getAllSemanticsNodes(true)
                    }
                    fun field() = nodes().single { SemanticsActions.SetText in it.config }
                    fun tap(center: Offset) {
                        val down = SystemClock.uptimeMillis()
                        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, center.x, center.y, 0)
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            assertTrue(view.dispatchTouchEvent(event))
                            event.recycle()
                            frames()
                        }
                    }

                    fun visible(title: String) = nodes().any { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == title }
                    }
                    assertTrue(visible("Alpine") && visible("Coast"))
                    tap(field().boundsInRoot.center)
                    assertTrue("field focused after one tap", field().config[SemanticsProperties.Focused])
                    frames(10)
                    assertTrue("field focused after one tap and 160 ms", field().config[SemanticsProperties.Focused])
                    val info = EditorInfo()
                    val connection = checkNotNull(view.onCreateInputConnection(info)) { "no IME connection after tap" }
                    assertEquals(EditorInfo.IME_ACTION_SEARCH, info.imeOptions and EditorInfo.IME_MASK_ACTION)
                    assertTrue(connection.commitText("beta", 1))
                    frames()
                    assertTrue(visible("Coast") && !visible("Alpine"))
                    assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_SEARCH))
                    frames()
                    assertFalse(field().config[SemanticsProperties.Focused])
                    val clearButton = nodes().single {
                        "清空搜索" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    }
                    assertFalse(clearButton.boundsInRoot.isEmpty)
                    tap(clearButton.boundsInRoot.center)
                    assertEquals("", field().config[SemanticsProperties.EditableText].text)
                    assertTrue(visible("Alpine") && visible("Coast"))

                    model.open("https://example.org/offline.json")
                    await { model.state.value.error != null }
                    assertEquals(field().boundsInRoot.left, root.textStart(checkNotNull(model.state.value.error)), 1f)
                }
            } finally {
                model.viewModelScope.cancel()
                frames()
            }
        }
    }
}
