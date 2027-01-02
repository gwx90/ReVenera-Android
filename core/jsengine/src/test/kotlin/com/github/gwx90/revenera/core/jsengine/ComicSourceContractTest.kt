package com.github.gwx90.revenera.core.jsengine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComicSourceContractTest {
    private lateinit var parser: ComicSourceParser
    private lateinit var manager: ComicSourceManager
    private lateinit var context: Context
    private lateinit var database: ReVeneraDatabase
    private lateinit var runtime: QuickJsRuntime

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val cookies = RoomCookieJar(database.cookieDao())
        val httpClient = ReVeneraHttpClient(
            clientProvider = object : OkHttpClientProvider {
                private val client = OkHttpClient()
                override suspend fun currentClient(): OkHttpClient = client
            },
            cache = MemoryResponseCache(),
            cloudflare = CloudflareChallengeCoordinator(),
        )
        runtime = QuickJsRuntime(context, JsMessageDispatcher(context, httpClient, cookies))
        parser = ComicSourceParser(context, runtime)
        manager = ComicSourceManager(context, parser, runtime)
    }

    @After
    fun tearDown() {
        runtime.close()
        database.close()
    }

    private val script = """
        contractGlobal = 'non-strict';
        class Contract extends ComicSource {
            key = 'contract';
            name = 'Contract';
            version = '1.0.0';
            settings = {theme: {default: 'blue', onChange(v) { return this.default + v; }}};
            async init() {
                await Promise.resolve();
                this.initial = this.loadSetting('theme');
            }
            translation = {en: {home: 'Home'}};
            explore = [{title: 'Popular', load(page) { return this.title + page; }}];
            category = {parts: [{type: 'dynamic', name: 'Tags', async loader() { return [this.name]; }}]};
            categoryComics = {load: () => 'category'};
            favorites = {load: () => 'favorites'};
            search = {
                calls: 0,
                async load(always) {
                    if (++this.calls === 1 || always) throw new Error('Login expired');
                    return this.calls;
                }
            };
            comic = {
                link: {domains: ['example.org'], linkToId() { return this.domains[0]; }},
                idMatch: /^[0-9]+$/,
                onImageLoad(key) {
                    return {key, onLoadFailed() {return this.key;},
                        modifyImage(bytes) {return new Uint8Array(bytes).reverse();}};
                }
            };
            account = {
                attempts: 0,
                async login(user, password) {
                    this.attempts++;
                    return user === 'reader' && password === 'pass';
                },
                loginWithCookies: {fields: ['sid'], validate(c) {return c[0] === this.fields[0];}},
                loginWithWebview: {
                    url: 'https://example.org',
                    checkStatus(url, title) { return url === this.url && title === 'done'; },
                    onLoginSuccess() { return this.url; }
                }
            };
        }
    """.trimIndent()

    @Test
    fun nonCallableDeclarationsNeverEnableSearchOrLogin() = runBlocking {
        val source = manager.install("""
            class Broken extends ComicSource {
                key = 'broken'; name = 'Broken'; version = '1.0.0'
                search = {load: true}
                categoryComics = {ranking: {loadWithNext() { return {} }}}
                account = {loginWithCookies: {fields:['sid']}, loginWithWebview: {url:'https://books.example'}}
                link = {domains: ['books.example'], linkToId() { return '007' }}
            }
        """.trimIndent(), "broken")
        assertFalse(source.capabilities["search"] == true)
        assertFalse(source.capabilities["account.loginWithCookies"] == true)
        assertFalse(source.capabilities["account.loginWithWebview"] == true)
        assertTrue(source.capabilities["rankingNext"] == true)
        assertTrue(source.capabilities["comic.link"] == true)
        assertEquals(SourceError.UNSUPPORTED, (runCatching {
            source.sourceRequest("search.load", listOf("term", emptyList<String>(), 1))
        }.exceptionOrNull() as SourceRequestException).error)
    }

    @Test
    fun protocolV1ReplaysRealQuickJsCallsAndPreservesLegacyIdentifiers() = runBlocking {
        val fixture = java.io.File(checkNotNull(System.getProperty("source.fixture")))
        val protocol = JsValueCodec.decode(fixture.resolve("cases.json").readText()) as Map<*, *>
        assertEquals(1L, protocol["version"])
        val source = manager.install(fixture.resolve("source.js").readText(), "shelf.js")
        val other = manager.install(fixture.resolve("second.js").readText(), "other.js")
        val host: SourceHost = source
        assertEquals(protocol["source"], host.key)
        val cases = protocol["cases"] as List<*>
        assertTrue(cases.isNotEmpty())
        for (raw in cases) {
            val sample = raw as Map<*, *>
            val name = sample["name"] as String
            val operation = sample["operation"] as String
            val args = sample["args"] as List<*>
            if (sample["error"] == "cancelled") {
                val waiting = launch { host.sourceRequest(operation, args) }
                try {
                    withTimeout(5_000) {
                        while (source.loadData("pending") != true) yield()
                    }
                    assertTrue(name, waiting.isActive)
                } finally {
                    waiting.cancelAndJoin()
                }
                assertTrue(name, waiting.isCancelled)
                continue
            }
            if ("error" in sample) {
                val error = runCatching { host.sourceRequest(operation, args) }.exceptionOrNull()
                assertEquals(name, sample["error"], (error as? SourceRequestException)?.error?.code)
                continue
            }
            assertTrue(name, "result" in sample)
            val value = host.sourceRequest(operation, args)
            assertEquals(name, sample["result"], value)
            if (operation == "isLogged" && value == true) {
                assertEquals("b2_other", other.key)
                assertEquals(false, other.sourceRequest("isLogged"))
                val preview = other.sourceRequest("search.load", listOf("风", emptyList<String>(), 1))
                val row = ((preview as Map<*, *>)["comics"] as List<*>).single() as Map<*, *>
                assertEquals("007", row["id"])
                assertEquals("另一部", row["title"])
            }
            if (!operation.startsWith("account.")) {
                // Compare every successful content call, including raw chapter keys and cursors.
                val old = source.invoke(operation, args)
                try {
                    if (name == "data-only-details") {
                        val rawBook = old as Map<*, *>
                        assertTrue(rawBook["onProbe"] is JsCallbackRef)
                        assertTrue(rawBook["bytes"] is ByteArray)
                        assertEquals(rawBook["title"], (value as Map<*, *>)["title"])
                    } else {
                        assertEquals(name, old, value)
                    }
                } finally {
                    JsValues.releaseAll(old)
                }
            }
        }
    }

    @Test
    fun protocolV1RejectsPrivateCallsAndReleasesCallbacksBeforeReturning() = runBlocking {
        val source = manager.install("""
            class DataOnly extends ComicSource {
                key = 'data_only'; name = 'Private'; version = '1.0.0';
                comic = { loadInfo(id) { return { title: id, nested: [{ callback() {} }] } } };
                account = { login(user, secret) { throw Error('Unexpected: ' + secret) } };
            }
        """.trimIndent(), "private.js")
        val before = runtime.callbackCount()
        val book = source.sourceRequest("comic.loadInfo", listOf("01")) as Map<*, *>
        assertEquals("01", book["title"])
        assertEquals(listOf(emptyMap<String, Any>()), book["nested"])
        assertEquals(before, runtime.callbackCount())

        for (operation in listOf("saveData", "account.loginWithCookies", "__proto__", "search.load")) {
            val error = runCatching {
                source.sourceRequest(operation, listOf("风", emptyList<String>(), 1))
            }.exceptionOrNull()
            assertEquals(SourceError.UNSUPPORTED, (error as? SourceRequestException)?.error)
        }
        val failedLogin = runCatching {
            source.sourceRequest("account.login", listOf("fixture", "sensitive"))
        }.exceptionOrNull()
        assertEquals(SourceError.SOURCE_ERROR, (failedLogin as? SourceRequestException)?.error)
        assertFalse(failedLogin.toString().contains("sensitive"))
        assertEquals(false, source.sourceRequest("isLogged"))
    }

    @Test
    fun coldStartDoesNotAuthorizeAnEmptySnapshotUntilTheScanCompletes() = runBlocking {
        assertEquals(InstalledScriptsStatus.UNINITIALIZED, manager.installedScripts.value.status)
        assertFalse(manager.installedScripts.value.isComplete)
        assertTrue(manager.installedScripts.value.scripts.isEmpty())
        assertTrue(manager.initialize().isEmpty())
        assertEquals(InstalledScriptsSnapshot(InstalledScriptsStatus.COMPLETE), manager.installedScripts.value)
    }

    @Test
    fun directoryFailurePublishesIncompleteEvenWithoutAnyMountedSources() = runBlocking {
        val blocker = parser.sourceDirectory()
        assertTrue(blocker.delete()) // Only the empty directory in this Robolectric sandbox.
        assertTrue(blocker.createNewFile())
        val failure = try {
            manager.initialize()
            null
        } catch (error: IllegalStateException) {
            error
        }
        assertTrue(failure != null)
        assertEquals(InstalledScriptsSnapshot(InstalledScriptsStatus.INCOMPLETE), manager.installedScripts.value)
        assertTrue(blocker.delete())
        manager.reload()
        assertTrue(manager.installedScripts.value.isComplete)
    }

    @Test
    fun cancelledScanKeepsPartialScriptsIncomplete() = runBlocking {
        val directory = parser.sourceDirectory()
        directory.resolve("a.js").writeText(script)
        val blocked = directory.resolve("b.js")
        blocked.writeText(script.replace("'contract'", "'pending'").replace(
            "await Promise.resolve();",
            "await new Promise(resolve => globalThis.resumeScan = resolve);",
        ))
        val scan = launch { manager.initialize() }
        withTimeout(5_000) {
            while (runtime.eval("typeof resumeScan") != "function") yield()
        }
        scan.cancelAndJoin()
        assertTrue(scan.isCancelled)
        val partial = manager.installedScripts.value
        assertEquals(InstalledScriptsStatus.INCOMPLETE, partial.status)
        assertFalse(partial.isComplete)
        assertEquals(setOf("contract"), partial.scripts.keys)
        runtime.eval("resumeScan()")
        assertTrue(blocked.delete())
        manager.reload()
        assertTrue(manager.installedScripts.value.isComplete)
    }

    @Test
    fun removingTheLastSourceAfterACompleteScanPublishesCompleteEmpty() = runBlocking {
        manager.initialize()
        val source = manager.install(script, "contract")
        assertTrue(manager.installedScripts.value.isComplete)
        assertTrue(manager.remove(source.key))
        assertEquals(InstalledScriptsSnapshot(InstalledScriptsStatus.COMPLETE), manager.installedScripts.value)
    }

    @Test
    fun sameNameAndVersionReplacementPublishesNewDigest() = runBlocking {
        val first = manager.install(script, "contract")
        val before = manager.installedScripts.value.scripts
        val next = manager.replace(first, script + "\n// local edit")
        assertEquals(first.version, next.version)
        assertEquals(first.name, next.name)
        assertFalse(first.scriptDigest == next.scriptDigest)
        assertEquals(InstalledScript(first.version, first.scriptDigest), before[first.key])
        val expected = InstalledScriptsSnapshot(
            InstalledScriptsStatus.COMPLETE,
            mapOf(next.key to InstalledScript(next.version, next.scriptDigest)),
        )
        assertEquals(expected, manager.installedScripts.value)
        manager.reload()
        assertEquals(expected, manager.installedScripts.value)
        assertTrue(manager.remove(first.key))
        assertTrue(manager.installedScripts.value.scripts.isEmpty())
    }

    @Test
    fun sourceTranslationsAndNamesAreDisplayOnlyAndFollowMounts() = runBlocking {
        val translated = script.replace("en: {home: 'Home'}", """
            zh_CN: {home: '首页', common: ''}, zh_TW: {home: '首頁'}, zh: {common: '通用'}
        """.trimIndent())
        val source = manager.install(translated, "contract")
        val first = manager.sourceNames.value
        assertEquals(mapOf("contract" to "Contract"), first)
        assertEquals("首页", source.translate("home", "zh_CN"))
        assertEquals("首页", source.translate("home", "zh-Hans-CN"))
        assertEquals("首頁", source.translate("home", "zh-Hant"))
        assertEquals("首頁", source.translate("home", "zh_HK"))
        assertEquals("通用", source.translate("common", "zh_CN"))
        assertEquals("通用", source.translate("common", "zh_TW"))
        assertEquals("home", source.translate("home", "en"))
        assertEquals("missing", source.translate("missing"))
        val renamed = translated.replace("name = 'Contract'", "name = '新名称'")
        assertTrue(runCatching { manager.replace(source, renamed.replace("'contract'", "'wrong'")) }.isFailure)
        assertEquals(first, manager.sourceNames.value)
        manager.replace(source, renamed)
        assertEquals("Contract", first["contract"])
        assertEquals("新名称", manager.sourceNames.value["contract"])
        manager.reload()
        assertEquals(mapOf("contract" to "新名称"), manager.sourceNames.value)
        assertTrue(manager.remove("contract"))
        assertTrue(manager.sourceNames.value.isEmpty())
    }

    private fun ComicSource.themeCallback(): JsCallbackRef {
        val settings = metadata["settings"] as Map<*, *>
        return (settings["theme"] as Map<*, *>)["onChange"] as JsCallbackRef
    }

    @Test
    fun logoutDiscardsNestedCallbacksFromBothLogoutAndDeleteData() = runBlocking {
        val source = manager.install(script, "contract")
        val baseline = runtime.callbackCount()
        runtime.eval("""
            const source = ComicSource.sources.contract;
            const remove = source.deleteData.bind(source);
            source.deleteData = key => { remove(key); return [() => 1]; };
            source.account.logout = async () => ({items: [() => 2, {done(){}}]});
            void 0
        """.trimIndent())
        repeat(3) {
            source.login("reader", "pass")
            source.logout()
            assertFalse(source.isLogged())
            assertEquals(baseline, runtime.callbackCount())
        }
        runtime.eval("source.account.logout = () => { throw Error('offline') }; void 0")
        source.login("reader", "pass")
        source.logout()
        assertFalse(source.isLogged())
        assertEquals(baseline, runtime.callbackCount())
        assertTrue(manager.remove(source.key))
        assertEquals(0, runtime.callbackCount())
    }

    @Test
    fun cancelledLogoutClearsAccountAndRejectsLateCallbacks() = runBlocking {
        val source = manager.install(script, "contract")
        val baseline = runtime.callbackCount()
        source.login("reader", "pass")
        runtime.eval("""
            ComicSource.sources.contract.account.logout = () => new Promise(resolve => globalThis.finishLogout = resolve);
            void 0
        """.trimIndent())
        val logout = launch { source.logout() }
        withTimeout(5_000) {
            while (runtime.eval("typeof finishLogout") != "function") yield()
        }
        logout.cancelAndJoin()
        assertTrue(logout.isCancelled)
        assertFalse(source.isLogged())
        runtime.eval("finishLogout({later: [() => 1]})")
        assertEquals(baseline, runtime.callbackCount())
    }

    @Test
    fun invalidAccountResultsAndFailedStorageReturnAllHandles() = runBlocking {
        val source = manager.install(script, "contract")
        val metadataCount = runtime.callbackCount()
        runtime.eval("""
            const account = ComicSource.sources.contract.account;
            account.loginWithWebview.checkStatus = account.loginWithCookies.validate =
                account.login = account.logout = () => ({nested: [() => 0]});
            ComicSource.sources.contract.saveData = ComicSource.sources.contract.deleteData =
                () => { throw Error("storage unavailable") };
            void 0
        """.trimIndent())
        assertEquals(null, source.checkWebViewLoginStatus("https://example.org", "done"))
        assertFalse(source.validateCookies(listOf("sid")))
        assertTrue(runCatching { source.login("reader", "pass") }.isFailure)
        assertTrue(runCatching { source.logout() }.isFailure)
        assertEquals(metadataCount, runtime.callbackCount())
        assertTrue(manager.remove(source.key))
        assertEquals(0, runtime.callbackCount())
    }

    @Test
    fun metadataAndImageCallbacksRetainTheirReceivers() = runBlocking {
        val source = manager.install(script, "contract")
        assertEquals("non-strict", manager.evaluateDebugJs("contractGlobal"))
        assertEquals("blue", source.invoke("initial"))
        for (field in listOf("explore", "category", "categoryComics", "search", "favorites",
            "comic", "account", "settings", "translation", "link", "idMatch")) {
            assertTrue(field, source.capabilities[field] == true && source.metadata[field] != null)
        }
        assertEquals("^[0-9]+$", source.metadata["idMatch"])
        assertEquals("example.org", source.invoke("comic.link.linkToId"))
        assertEquals("Popular2", source.invoke("explore[0].load", listOf(2)))
        assertEquals("Popular3", source.invoke(listOf("explore", 0, "load"), listOf(3)))
        assertEquals(listOf("Tags"), source.invoke("category.parts.0.loader"))
        val parts = (source.metadata["category"] as Map<*, *>)["parts"] as List<*>
        val loader = (parts.first() as Map<*, *>)["loader"] as JsCallbackRef
        assertEquals(listOf("Tags"), loader.invoke())
        assertEquals("blue!", source.themeCallback().invoke("!"))
        val image = source.invoke("comic.onImageLoad", listOf("page")) as Map<*, *>
        try {
            assertEquals("page", (image["onLoadFailed"] as JsCallbackRef).invoke())
            val modified = (image["modifyImage"] as JsCallbackRef).invoke(byteArrayOf(1, 2))
            assertArrayEquals(byteArrayOf(2, 1), modified as ByteArray)
        } finally {
            runtime.releaseCallbacks(image)
        }
    }

    @Test
    fun onlyPasswordSessionsReloginAndOnlyOnce() = runBlocking {
        val source = manager.install(script, "contract.js")
        assertEquals(false, source.login("reader", "bad"))
        assertFalse(source.isLogged())
        assertEquals(true, source.login("reader", "pass"))
        assertEquals(listOf("reader", "pass"), source.loadData("account"))
        assertEquals(2L, source.invoke("search.load"))
        assertEquals(3L, source.invoke("account.attempts"))
        assertTrue(runCatching { source.invoke("search.load", listOf(true)) }.exceptionOrNull()
            is JavaScriptRuntimeException)
        assertEquals(4L, source.invoke("search.calls"))
        assertEquals(4L, source.invoke("account.attempts"))
        source.logout()
        assertFalse(source.isLogged())
        assertFalse(source.validateCookies(listOf("invalid")))
        assertTrue(source.validateCookies(listOf("sid")))
        assertTrue(source.isLogged())
        assertTrue(runCatching { source.invoke("search.load", listOf(true)) }.isFailure)
        assertEquals(5L, source.invoke("search.calls"))
        assertEquals(4L, source.invoke("account.attempts"))
        source.logout()
        assertEquals(true, source.checkWebViewLoginStatus("https://example.org", "done"))
        assertEquals("https://example.org", source.onWebViewLoginSuccess())
        assertEquals("ok", source.loadData("account"))
        assertTrue(source.isLogged())
    }

    @Test
    fun failedUpdateRestoresMountSettingsAndFileAndSuccessfulUpdateClosesOldHandles() = runBlocking {
        val original = manager.install(script, "contract.js")
        val callback = original.themeCallback()
        val updated = script.replace("1.0.0", "1.1.0").replace("blue", "red")
        val broken = updated.replace("await Promise.resolve();", "await Promise.reject('bad init');")
        for (invalid in listOf(broken, updated.replace("'contract'", "'other'"),
            updated.replace("1.1.0", "0.9.0"), updated.replace("name = 'Contract'", "name = ''"))) {
            assertTrue(runCatching { manager.replace(original, invalid) }.isFailure)
            assertEquals(script, original.filePath.readText())
            assertEquals("blue", original.loadSetting("theme"))
            assertEquals("blue!", callback.invoke("!"))
            assertEquals(null, runtime.eval("this.temp"))
        }
        original.filePath.writeText(broken)
        assertTrue(manager.reload().single() === original)
        assertEquals(InstalledScriptsStatus.INCOMPLETE, manager.installedScripts.value.status)
        assertEquals(script, original.filePath.readText())
        val next = manager.replace(original, updated)
        assertEquals("red", next.invoke("initial"))
        assertEquals(updated, next.filePath.readText())
        assertTrue(runCatching { callback.invoke("!") }.isFailure)
        assertTrue(runCatching { manager.replace(original, script) }.isFailure)
        val current = manager.reload().single()
        assertTrue(runCatching { next.themeCallback().invoke("!") }.isFailure)
        assertTrue(manager.remove(current.key))
        assertTrue(runCatching { current.themeCallback().invoke("!") }.isFailure)
        assertFalse(current.filePath.exists())
        assertEquals(null, runtime.eval("ComicSource.sources.contract"))
        assertFalse(manager.remove(current.key))
    }

    @Test
    fun catalogResolutionInstallAndPathGuards() = runBlocking {
        val entries = manager.loadBuiltInCatalogs()
        assertEquals(33 + 48, entries.size)
        assertTrue(entries.all { it.url.startsWith("https://") })
        val json = """[
            {"key":"contract","name":"Demo","version":"1.0.0","filename":"scripts/demo.js"},
            {"key":"other","name":"Other","version":"2.0.0","url":"../other.js"},
            {"key":"bad","name":"Bad","version":"1.0.0","url":"file:///bad.js"}
        ]"""
        val custom = manager.parseCustomCatalog(json, "https://example.org/catalog/index.json")
        assertEquals(listOf("https://example.org/catalog/scripts/demo.js", "https://example.org/other.js"),
            custom.map { it.url })
        val directory = parser.sourceDirectory()
        for (name in listOf("bad.data", "../escape.js", "nested/file.js")) {
            assertTrue(runCatching { parser.parse(script, directory.resolve(name)) }.isFailure)
        }
        assertTrue(runCatching { manager.install(script, "../escape.js") }.isFailure)
        val source = manager.install(script, "demo.js", custom.first())
        assertTrue(runCatching { manager.install(script, "demo.js") }.isFailure)
        assertEquals(listOf(source.filePath), directory.listFiles()!!.filter { it.extension == "js" })
        assertEquals(source.key, manager.initialize().single().key)
        assertTrue(manager.remove(source.key))
    }

    @Test
    fun startupSkipsBrokenScriptsAndUpdatesSelectHighestCatalogVersion() = runBlocking {
        val directory = parser.sourceDirectory()
        directory.resolve("broken.js").writeText("class Broken extends ComicSource {")
        directory.resolve("copy.js").writeText(script.replace("'contract'", "'copy_manga'"))
        directory.resolve("ignored.txt").writeText(script)
        val loaded = manager.initialize().single()
        assertEquals("copy_manga", loaded.key)
        assertEquals(InstalledScriptsStatus.INCOMPLETE, manager.installedScripts.value.status)
        assertEquals(setOf(loaded.key), manager.installedScripts.value.scripts.keys)
        assertTrue(manager.initialize().single() === loaded)
        assertEquals("1.6.1", manager.availableUpdates()[loaded.key]?.version)
        val update = manager.availableUpdates().getValue(loaded.key)
        assertTrue(runCatching { manager.replace(loaded, loaded.filePath.readText(), update) }.isFailure)
        manager.replace(loaded, loaded.filePath.readText().replace("1.0.0", update.version), update)
        assertTrue(manager.availableUpdates().isEmpty())
        assertFalse(manager.installedScripts.value.isComplete)
        assertTrue(manager.remove(loaded.key))
        assertEquals(InstalledScriptsSnapshot(InstalledScriptsStatus.INCOMPLETE), manager.installedScripts.value)
        manager.install(script, "contract")
        assertFalse(manager.installedScripts.value.isComplete)
        assertTrue(directory.resolve("broken.js").delete())
        manager.reload()
        assertTrue(manager.installedScripts.value.isComplete)
        assertTrue(directory.resolve("ignored.txt").isFile)
    }

    @Test
    fun rejectedLoginAndFailedInitCannotPublishScriptWrites() = runBlocking {
        val guarded = script.replace("this.attempts++;", """
            this.attempts++;
            ComicSource.sources.contract.saveData('account', [user, password]);
            ComicSource.sources.contract.saveData('draft', user);
            if (ComicSource.sources.contract.loadData('draft') !== user) throw Error('staged read');
        """.trimIndent())
        val source = manager.install(guarded, "contract.js")
        assertEquals(false, source.login("denied", "bad"))
        assertEquals(null, source.loadData("draft"))
        assertFalse(source.isLogged())
        assertEquals(true, source.login("reader", "pass"))
        val session = source.mediaSession
        assertEquals("reader", source.loadData("draft"))
        val failed = guarded.replace("await Promise.resolve();", """
            this.saveData('draft', 'failed');
            throw Error('no init');
        """.trimIndent())
        assertTrue(runCatching { manager.replace(source, failed) }.isFailure)
        assertEquals("reader", source.loadData("draft"))
        assertEquals(session, source.mediaSession)
        assertTrue(source.isLogged())
        val updated = manager.replace(source, guarded + "\n// edit")
        assertTrue(runCatching { source.login("reader", "pass") }.isFailure)
        assertTrue(runCatching { source.invoke("search.load") }.isFailure)
        assertTrue(updated !== source)
        updated.saveData("readerPreference", "keep")
        updated.logout()
        assertEquals(null, updated.loadData("draft"))
        assertEquals("keep", updated.loadData("readerPreference"))
    }

    @Test
    fun cancelledLoginCannotWriteFromItsLatePromise() = runBlocking {
        val source = manager.install(script, "contract.js")
        runtime.eval("""
            ComicSource.sources.contract.account.login = async () => {
                await new Promise(resolve => globalThis.finishLogin = resolve);
                ComicSource.sources.contract.saveData("account", "cancelled");
                return true;
            };
            void 0
        """.trimIndent())
        val login = launch { source.login("reader", "pass") }
        withTimeout(5_000) {
            while (runtime.eval("typeof finishLogin") != "function") yield()
        }
        login.cancelAndJoin()
        runtime.eval("finishLogin(true)")
        assertFalse(source.isLogged())
    }

    @Test
    fun logoutWinsOverAPreviouslyStartedSignIn() = runBlocking {
        val source = manager.install(script, "contract.js")
        runtime.eval("""
            ComicSource.sources.contract.account.login = () => new Promise(resolve => globalThis.finishLogin = resolve);
            void 0
        """.trimIndent())
        val pending = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val login = launch { pending.complete(runCatching { source.login("reader", "pass") }.isFailure) }
        withTimeout(5_000) {
            while (runtime.eval("typeof finishLogin") != "function") yield()
        }
        source.logout()
        runtime.eval("finishLogin(true)")
        withTimeout(5_000) { login.join() }
        assertTrue(pending.await())
        assertFalse(source.isLogged())
    }

    @Test
    fun webFixtureRejectsCrossOriginBeforeCallingTheScriptAndExpiresOnlyItsOwnAccount() = runBlocking {
        val sample = java.io.File(System.getProperty("source.fixture"), "web.js").readText()
        val source = manager.install(sample, "sample.js")
        val other = manager.install(script, "contract.js")
        assertEquals(true, other.login("reader", "pass"))
        assertEquals(false, source.checkWebViewLoginStatus("https://other.invalid/done", "Done"))
        assertEquals(true, source.checkWebViewLoginStatus("https://login.example.invalid/done", "Done"))
        assertEquals(false, source.onWebViewLoginSuccess(mapOf("token" to "refused")))
        assertEquals(null, source.loadData("_localStorage"))
        assertEquals(true, source.onWebViewLoginSuccess(mapOf("token" to "accepted")))
        assertTrue(source.isLogged())
        val failure = runCatching {
            source.sourceRequest("categoryComics.ranking.load", listOf("day", 1))
        }.exceptionOrNull()
        assertEquals(SourceError.LOGIN_REQUIRED, (failure as? SourceRequestException)?.error)
        assertFalse(source.isLogged())
        assertEquals(null, source.loadData("_localStorage"))
        assertTrue(other.isLogged())
    }

    @Test
    fun lateSourceReadCannotRestoreASignedOutAccount() = runBlocking {
        val source = manager.install(script, "contract")
        source.login("reader", "pass")
        runtime.eval("""
            ComicSource.sources.contract.pendingRead = async function() {
                await new Promise(resolve => globalThis.finishRead = resolve);
                this.saveData('account', 'late');
            };
            void 0
        """.trimIndent())
        val read = launch { runCatching { source.invoke("pendingRead") } }
        withTimeout(5_000) {
            while (runtime.eval("typeof finishRead") != "function") yield()
        }
        source.logout()
        runtime.eval("finishRead(true)")
        withTimeout(5_000) { read.join() }
        assertFalse(source.isLogged())
    }
}
