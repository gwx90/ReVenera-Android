package com.github.gwx90.revenera.feature.sources

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.JavaScriptRuntimeException
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef
import com.github.gwx90.revenera.core.jsengine.JsValues
import com.github.gwx90.revenera.core.model.FollowSourceRegistration
import com.github.gwx90.revenera.feature.sources.domain.CallbackSetting
import com.github.gwx90.revenera.feature.sources.domain.InputSetting
import com.github.gwx90.revenera.feature.sources.domain.SelectSetting
import com.github.gwx90.revenera.feature.sources.domain.SwitchSetting
import com.github.gwx90.revenera.feature.sources.domain.accountConfig
import com.github.gwx90.revenera.feature.sources.domain.completeWebViewLogin
import com.github.gwx90.revenera.feature.sources.domain.initialValue
import com.github.gwx90.revenera.feature.sources.domain.loginOutcome
import com.github.gwx90.revenera.feature.sources.domain.parseWebViewCapture
import com.github.gwx90.revenera.feature.sources.domain.persistSetting
import com.github.gwx90.revenera.feature.sources.domain.reLoginOutcome
import com.github.gwx90.revenera.feature.sources.domain.settingsSpecs
import com.github.gwx90.revenera.feature.sources.domain.storedSettings
import com.github.gwx90.revenera.feature.sources.domain.textOf
import com.github.gwx90.revenera.feature.sources.ui.SourceDetailViewModel
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SourceSourcesContractTest {
    private lateinit var environment: SourcesTestEnvironment

    @Before
    fun setUp() {
        environment = SourcesTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        environment.close()
    }

    private suspend fun install(): ComicSource = environment.manager.install(SCRIPT, "feature.js")

    @Test
    fun settingsFormFollowsTheDeclarations() = runBlocking {
        val source = install()
        val specs = source.settingsSpecs()
        assertEquals(listOf("theme", "safe", "token", "probe"), specs.map { it.key })

        val select = specs.filterIsInstance<SelectSetting>().single()
        assertEquals(listOf("Blue", "Red"), select.options.map { it.text })
        assertEquals("blue", select.defaultValue)
        assertEquals("Blue", select.textOf(select.initialValue(emptyMap())))
        assertEquals("Blue", select.textOf("blue"))
        assertEquals("Blue", select.initialValue(emptyMap()).let(select::textOf))

        val toggle = specs.filterIsInstance<SwitchSetting>().single()
        assertEquals(false, toggle.defaultValue)

        val input = specs.filterIsInstance<InputSetting>().single()
        assertEquals("none", input.defaultValue)
        assertNull(input.validationError("AB12"))
        assertNull(input.validationError("xAB12x"))
        assertEquals("输入格式不正确", input.validationError("bad-value"))

        val callback = specs.filterIsInstance<CallbackSetting>().single()
        assertEquals("Probe now", callback.buttonText)
        val result = callback.callback.invoke() as Map<*, *>
        try {
            assertEquals("nested", (result["nested"] as JsCallbackRef).invoke())
        } finally {
            withContext(NonCancellable) { JsValues.releaseAll(result) }
        }
    }

    @Test
    fun translatedSettingsKeepScriptValuesAndCallbackIdentity() = runBlocking {
        val script = SCRIPT.replace("title: 'Token', ", "").replace("settings = {", """
            translation = {zh_CN: {
                Theme: '主题', Red: '红色', 'Safe mode': '安全模式', token: '令牌',
                Probe: '测试', 'Probe now': '立即测试', theme: '不应写入', red: '不应保存', none: '无'
            }};
            settings = {
        """.trimIndent())
        val source = environment.manager.install(script, "feature.js")
        val raw = source.settingsSpecs("en")
        val translated = source.settingsSpecs("zh-CN")
        assertEquals(listOf("主题", "安全模式", "令牌", "测试"), translated.map { it.title })
        val select = translated.filterIsInstance<SelectSetting>().single()
        assertEquals("Blue", select.textOf("blue"))
        val option = select.options.single { it.text == "红色" }
        source.persistSetting(select.key, option.value)
        assertEquals("red", source.invoke("themeNow"))
        assertEquals("none", translated.filterIsInstance<InputSetting>().single().defaultValue)
        val callback = translated.filterIsInstance<CallbackSetting>().single()
        assertEquals("立即测试", callback.buttonText)
        assertTrue(callback.callback === raw.filterIsInstance<CallbackSetting>().single().callback)
        assertEquals("Red", source.settingsSpecs("en").filterIsInstance<SelectSetting>().single().textOf("red"))
    }

    @Test
    fun settingsPersistThroughTheSourceData() = runBlocking {
        val source = install()
        assertEquals("blue", source.invoke("initialTheme"))
        source.persistSetting("theme", "red")
        source.persistSetting("safe", true)
        assertEquals("red", source.invoke("themeNow"))
        assertEquals(true, source.invoke("syncOn"))

        val stored = source.storedSettings()
        assertEquals("red", stored["theme"])
        assertEquals(true, stored["safe"])
        val specs = source.settingsSpecs()
        assertEquals("red", specs.first { it.key == "theme" }.initialValue(stored))
        assertEquals("none", specs.first { it.key == "token" }.initialValue(emptyMap()))
        assertEquals("Red", specs.filterIsInstance<SelectSetting>().single().textOf("red"))
    }

    @Test
    fun onlyAConfirmedLoginCanPublishItsCookiesAndStorage() = runBlocking {
        val script = SCRIPT.replace("return this.ok ? 'ok' : false;", """
            const cookies = Network.getCookies('https://example.org/home');
            const reflected = cookies.some(c => c.name === 'sid' && c.value === 'test');
            return this.ok && reflected;
        """.trimIndent())
        val source = environment.manager.install(script, "web.js")
        val site = "https://example.org/home"
        val jar = environment.cookieJar
        source.invoke("setWebviewResult", listOf(false))
        assertFalse(source.completeWebViewLogin(jar, site, "sid=test", CAPTURE).success)
        assertTrue(jar.getCookies(site).isEmpty())
        assertNull(source.invoke("local"))
        source.invoke("setWebviewResult", listOf(true))
        assertFalse(source.completeWebViewLogin(jar, site, "sid=test", CAPTURE.replace("example.org", "other.invalid")).success)
        assertFalse(source.completeWebViewLogin(jar, "https://other.invalid/", "sid=test", CAPTURE).success)
        assertTrue(jar.getCookies(site).isEmpty())
        assertTrue(source.completeWebViewLogin(jar, site, "sid=test", CAPTURE).success)
        assertEquals("test", jar.getCookies(site).single().value)
        assertEquals(mapOf("token" to "abc"), source.invoke("local"))
    }

    @Test
    fun passwordCookieAndWebViewLogins() = runBlocking {
        val source = install()
        val config = source.accountConfig()!!
        assertTrue(config.hasPasswordLogin)
        assertTrue(config.hasCookieLogin)
        assertTrue(config.hasWebViewLogin)
        assertEquals(listOf("sid", "uid"), config.cookieFields)
        assertEquals("https://example.org/login", config.loginWebsite)
        assertEquals("https://example.org/register", config.registerWebsite)

        assertFalse(source.isLogged())
        val rejected = source.loginOutcome("reader", "wrong")
        assertFalse(rejected.success)
        assertEquals("Bad credentials", rejected.message)
        assertFalse(source.isLogged())

        val accepted = source.loginOutcome("reader", "pass")
        assertTrue(accepted.success)
        assertNull(accepted.message)
        assertTrue(source.isLogged())
        assertEquals(listOf("reader", "pass"), source.loadData("account"))
        assertTrue(source.reLoginOutcome().success)

        source.logout()
        assertFalse(source.isLogged())
        assertFalse(source.validateCookies(listOf("sid-x", "uid-1")))
        assertTrue(source.validateCookies(listOf("sid-1", "uid-1")))
        assertTrue(source.isLogged())

        source.logout()
        assertEquals(true, source.checkWebViewLoginStatus("https://example.org/home", "Home"))
        assertEquals(false, source.checkWebViewLoginStatus("https://example.org/login", "Login"))

        // The source's own success callback decides the outcome of a WebView login.
        source.invoke("setWebviewResult", listOf(false))
        val refused = source.completeWebViewLogin(
            environment.cookieJar,
            "https://example.org/home",
            "sid=sid-1",
            CAPTURE,
        )
        assertFalse(refused.success)
        assertEquals("登录失败", refused.message)
        assertFalse(source.isLogged())

        source.invoke("setWebviewResult", listOf(true))
        val acceptedWebView = source.completeWebViewLogin(
            environment.cookieJar,
            "https://example.org/home",
            "sid=sid-1; uid=uid-1",
            CAPTURE,
        )
        assertTrue(acceptedWebView.success)
        assertNull(acceptedWebView.message)
        assertEquals(
            setOf("sid", "uid"),
            environment.cookieJar.getCookies("https://example.org/home").map { it.name }.toSet(),
        )
        assertEquals(mapOf("token" to "abc"), source.invoke("local"))
        assertTrue(source.isLogged())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun detailOnlyRefreshesFollowRegistrationOnSuccessfulSignIns() = runBlocking {
        val source = install()
        val authenticated = mutableListOf<String>()
        var failure: Exception? = null
        val registration = object : FollowSourceRegistration {
            override suspend fun onSourceAuthenticated(sourceKey: String) {
                authenticated += sourceKey
                failure?.let { throw it }
            }
        }
        Dispatchers.setMain(Dispatchers.Unconfined)
        val model = SourceDetailViewModel(environment.manager, environment.cookieJar, environment.repository, registration)
        try {
            suspend fun runAction(expectedCount: Int, action: SourceDetailViewModel.() -> Unit) {
                model.consumeMessage()
                model.action()
                withTimeout(5000) { model.viewModelScope.coroutineContext.job.children.toList().joinAll() }
                assertFalse(model.state.value.busy)
                assertEquals(List(expectedCount) { source.key }, authenticated)
            }

            runAction(0) { open(source.key) }
            runAction(0) { reLogin() }
            assertEquals("没有保存的账号", model.state.value.message)
            runAction(0) { login("reader", "wrong") }
            assertEquals("Bad credentials", model.state.value.message)
            runAction(1) { login("reader", "pass") }
            assertTrue(model.state.value.loggedIn)
            runAction(2) { reLogin() }
            assertEquals("重新登录成功", model.state.value.message)

            // A previous session may still be logged in even when this attempt fails.
            source.saveData("account", listOf("reader", "wrong"))
            runAction(2) { reLogin() }
            assertEquals("Bad credentials", model.state.value.message)
            runAction(2) { loginWithCookies(listOf("wrong", "uid-1")) }
            assertEquals("Cookie 无效", model.state.value.message)
            runAction(3) { loginWithCookies(listOf("sid-1", "uid-1")) }
            runAction(3) { logout() }
            assertFalse(model.state.value.loggedIn)
            val url = "https://example.org/home"
            source.invoke("setWebviewResult", listOf(false))
            runAction(3) { completeWebViewLogin(url, "sid=sid-1", CAPTURE) }
            assertEquals("登录失败", model.state.value.message)
            source.invoke("setWebviewResult", listOf(true))
            runAction(4) { completeWebViewLogin(url, "sid=sid-1", CAPTURE) }
            assertTrue(model.state.value.loggedIn)

            failure = IOException("registration unavailable")
            runAction(5) { login("reader", "pass") }
            assertEquals("登录成功，追更未同步，请在追更设置中重试", model.state.value.message)
            failure = CancellationException("registration cancelled")
            runAction(6) { reLogin() }
            assertNull(model.state.value.message)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun returnedHandlesAreReleasedInFinally() = runBlocking {
        install()
        // Debug evaluator path.
        val value = environment.manager.evaluateDebugJs("({probe() { return 'x'; }})") as Map<*, *>
        val probe = value["probe"] as JsCallbackRef
        assertEquals("x", probe.invoke())
        withContext(NonCancellable) { JsValues.releaseAll(value) }
        assertTrue(runCatching { probe.invoke() }.isFailure)

        // Settings callback path.
        val source = environment.manager.find("feature")!!
        val callback = source.settingsSpecs().filterIsInstance<CallbackSetting>().single()
        val result = callback.callback.invoke() as Map<*, *>
        val nested = result["nested"] as JsCallbackRef
        assertEquals("nested", nested.invoke())
        withContext(NonCancellable) { JsValues.releaseAll(result) }
        assertTrue(runCatching { nested.invoke() }.isFailure)
        // Releasing the result must not release the setting that produced it.
        assertEquals("nested", ((callback.callback.invoke() as Map<*, *>)["nested"] as JsCallbackRef).invoke())
    }

    @Test
    fun logoutWithNestedObjectCompletes() = runBlocking {
        val source = install()
        assertTrue(source.loginOutcome("reader", "pass").success)
        assertTrue(source.isLogged())
        // account.logout returns an object holding a function; it must not leak or throw.
        source.logout()
        assertFalse(source.isLogged())
        assertNull(source.loadData("account"))
    }

    @Test
    fun cancelledLoginsRethrowCancellation() = runBlocking {
        val source = environment.manager.install(HANG_SCRIPT, "hang.js")
        assertTrue(source.accountConfig()?.hasPasswordLogin == true)

        // A swallowed cancellation would hand back LoginOutcome(false, ...) and be visible here.
        val login = captureWhenCancelled { source.loginOutcome("u", "p") }
        assertEquals("login must rethrow", UNSET, login)

        source.saveData("account", listOf("u", "p"))
        val relogin = captureWhenCancelled { source.reLoginOutcome() }
        assertEquals("re-login must rethrow", UNSET, relogin)

        val webview = captureWhenCancelled {
            source.completeWebViewLogin(
                environment.cookieJar,
                "https://example.org/home",
                "sid=sid-1",
                null,
            )
        }
        assertEquals("webview login must rethrow", UNSET, webview)
    }

    /** Cancels a child scope mid-call and reports whatever the call returned, if anything. */
    private suspend fun captureWhenCancelled(block: suspend () -> Any?): Any? {
        var captured: Any? = UNSET
        val scope = CoroutineScope(coroutineContext + Job())
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { captured = block() }
        delay(CANCEL_AFTER_MS)
        scope.cancel()
        job.join()
        return captured
    }

    @Test
    fun editedScriptIsParsedAndHotReloaded() = runBlocking {
        val source = install()
        val original = source.filePath.readText()
        val edited = original
            .replace("version = '1.0.0'", "version = '1.1.0'")
            .replace("name = 'Feature Source'", "name = 'Edited Source'")
        val next = environment.manager.replace(source, edited)
        assertEquals("1.1.0", next.version)
        assertEquals("Edited Source", next.name)
        assertEquals(edited, next.filePath.readText())

        val broken = edited.replace("settings = {", "settings = {{")
        assertTrue(runCatching { environment.manager.replace(next, broken) }.isFailure)
        assertEquals(edited, next.filePath.readText())
        assertEquals("Edited Source", environment.manager.find("feature")?.name)
    }

    @Test
    fun debugEvaluatorReturnsValuesAndErrors() = runBlocking {
        install()
        assertEquals(3L, environment.manager.evaluateDebugJs("1 + 2"))
        assertEquals("Feature Source", environment.manager.evaluateDebugJs("ComicSource.sources.feature.name"))
        val failure = runCatching { environment.manager.evaluateDebugJs("nope()") }.exceptionOrNull()
        assertTrue(failure is JavaScriptRuntimeException)
        assertTrue(failure!!.message.orEmpty().contains("nope"))
        assertEquals(emptyMap<String, String>(), parseWebViewCapture("\"not json\"").storage)
    }

    private companion object {
        const val CANCEL_AFTER_MS = 200L
        const val UNSET = "unset"

        /** Both login entry points and the WebView success callback never settle. */
        val HANG_SCRIPT = """
            class Hang extends ComicSource {
                key = 'hang';
                name = 'Hang';
                version = '1.0.0';
                account = {
                    async login(user, password) { await new Promise(() => {}); },
                    loginWithWebview: {
                        url: 'https://example.org/login',
                        checkStatus() { return true; },
                        onLoginSuccess() { return new Promise(() => {}); }
                    }
                };
            }
        """.trimIndent()

        /** evaluateJavascript answers with a JSON string literal around the capture object. */
        const val CAPTURE =
            "\"{\\\"href\\\":\\\"https://example.org/home\\\",\\\"storage\\\":{\\\"token\\\":\\\"abc\\\"}}\""

        val SCRIPT = """
            class Feature extends ComicSource {
                key = 'feature';
                name = 'Feature Source';
                version = '1.0.0';
                settings = {
                    theme: {type: 'select', title: 'Theme', default: 'blue',
                        options: [{value: 'blue', text: 'Blue'}, {value: 'red', text: 'Red'}]},
                    safe: {type: 'switch', title: 'Safe mode', default: false},
                    token: {type: 'input', title: 'Token', default: 'none', validator: '^[A-Za-z0-9]{4,}$'},
                    probe: {type: 'callback', title: 'Probe', buttonText: 'Probe now',
                        callback() { return {nested() { return 'nested'; }}; }}
                };
                async init() { this.initialTheme = this.loadSetting('theme'); }
                themeNow() { return this.loadSetting('theme'); }
                syncOn() { return this.loadSetting('safe'); }
                storedSettings() { return this.loadData('settings'); }
                local() { return this.loadData('_localStorage'); }
                setWebviewResult(v) { this.account.loginWithWebview.ok = v; }
                account = {
                    registerWebsite: 'https://example.org/register',
                    async login(user, password) {
                        if (user === 'reader' && password === 'pass') {
                            return {ok: true, done() { return 'done'; }};
                        }
                        throw new Error('Bad credentials');
                    },
                    loginWithCookies: {
                        fields: ['sid', 'uid'],
                        validate(cookies) { return cookies[0] === 'sid-1' && cookies[1] === 'uid-1'; }
                    },
                    async logout() { return {nested() { return 'logged-out'; }}; },
                    loginWithWebview: {
                        url: 'https://example.org/login',
                        ok: true,
                        checkStatus(url, title) { return url.endsWith('/home') && title === 'Home'; },
                        onLoginSuccess() { return this.ok ? 'ok' : false; }
                    }
                };
            }
        """.trimIndent()
    }
}
