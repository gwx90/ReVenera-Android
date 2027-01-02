package com.github.gwx90.revenera.feature.sources

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.datastore.OFFICIAL_CATALOG_URL
import com.github.gwx90.revenera.core.jsengine.ComicSourceParseException
import com.github.gwx90.revenera.core.jsengine.SourceCatalogEntry
import com.github.gwx90.revenera.core.model.FollowSourceRegistration
import com.github.gwx90.revenera.feature.sources.data.BuiltInCatalog
import com.github.gwx90.revenera.feature.sources.data.CatalogSelection
import com.github.gwx90.revenera.feature.sources.data.OFFICIAL_CATALOG_MIRROR
import com.github.gwx90.revenera.feature.sources.data.SourceCatalogRepository
import com.github.gwx90.revenera.feature.sources.ui.installMessage
import com.github.gwx90.revenera.feature.sources.ui.removalMessage
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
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
class CatalogRepositoryTest {
    private lateinit var environment: SourcesTestEnvironment
    private val installs = mutableListOf<Pair<String, Boolean>>()
    private val removals = mutableListOf<String>()
    private var onRegistration: suspend () -> Unit = {}
    private val registration = object : FollowSourceRegistration {
        override suspend fun onSourceInstalled(sourceKey: String, isFreshInstall: Boolean) {
            assertTrue(environment.manager.find(sourceKey)?.filePath?.isFile == true)
            installs += sourceKey to isFreshInstall
            onRegistration()
        }

        override suspend fun onSourceRemoved(sourceKey: String) {
            assertTrue(environment.manager.find(sourceKey) == null)
            removals += sourceKey
            onRegistration()
        }
    }

    @Before
    fun setUp() {
        environment = SourcesTestEnvironment(ApplicationProvider.getApplicationContext<Context>(), registration = registration)
    }

    @After
    fun tearDown() {
        environment.close()
    }

    @Test
    fun bundledCatalogsShipBothIndexes() = runBlocking {
        val original = environment.repository.builtIn(BuiltInCatalog.ORIGINAL)
        val community = environment.repository.builtIn(BuiltInCatalog.COMMUNITY)
        assertEquals(33, original.size)
        assertEquals(48, community.size)
        assertTrue(original.all { it.url.startsWith("https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/") })
        assertTrue(community.all { it.url.startsWith("https://") && it.url.endsWith(".js") })
        assertTrue(community.any { it.url.contains("cdn.jsdelivr.net/gh/Souitou-iop/venerax-configs-enhanced@") })
        assertTrue(community.any {
            it.url.startsWith("https://raw.githubusercontent.com/Souitou-iop/venerax-configs-enhanced/main/")
        })
        assertEquals(original.map { it.key }.distinct().size, original.size)
        assertTrue(original.any { it.key == "ehentai" })
    }

    @Test
    fun catalogSelectionIsRemembered() = runBlocking {
        assertEquals(OFFICIAL_CATALOG_URL, environment.settings.current().comicSourceListUrl)
        environment.repository.selectCatalog("  https://example.org/index.json ")
        environment.settings.current().let {
            assertEquals("https://example.org/index.json", it.comicSourceListUrl)
            assertEquals("https://example.org/index.json", it.customComicSourceListUrl)
        }
        environment.repository.selectCatalog(BuiltInCatalog.COMMUNITY.address)
        environment.settings.current().let {
            assertEquals(BuiltInCatalog.COMMUNITY.address, it.comicSourceListUrl)
            assertEquals("https://example.org/index.json", it.customComicSourceListUrl)
        }
        assertEquals(
            CatalogSelection(BuiltInCatalog.COMMUNITY.address, "https://example.org/index.json"),
            environment.repository.selection.first(),
        )
        assertEquals("请输入源目录地址", runCatching { environment.repository.selectCatalog("   ") }.exceptionOrNull()?.message)
        assertEquals("请输入源目录地址", runCatching { environment.repository.refresh(" ") }.exceptionOrNull()?.message)
    }

    @Test
    fun officialCatalogFallsBackToTheGitHubMirror() = runBlocking {
        val requested = mutableListOf<String>()
        val entries = environment.repository.refresh(OFFICIAL_CATALOG_URL) { url ->
            requested += url
            if (url == OFFICIAL_CATALOG_URL) error("jsdelivr down")
            """[{"key":"demo","name":"Demo","version":"1.0.0","fileName":"demo.js"}]"""
        }
        assertEquals(listOf(OFFICIAL_CATALOG_URL, OFFICIAL_CATALOG_MIRROR), requested)
        assertEquals(
            "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/demo.js",
            entries.single().url,
        )
    }

    @Test
    fun customCatalogDoesNotFallBack() = runBlocking {
        val requested = mutableListOf<String>()
        val failure = runCatching {
            environment.repository.refresh("https://example.org/index.json") { url ->
                requested += url
                error("offline")
            }
        }
        assertTrue(failure.isFailure)
        assertEquals(listOf("https://example.org/index.json"), requested)
    }

    @Test
    fun cancellationDoesNotRetryTheCatalogOrScriptViaMirror() = runBlocking {
        val requested = mutableListOf<String>()
        val cancelled = CancellationException("left source store")
        val fetch: suspend (String) -> String = { url ->
            requested += url
            throw cancelled
        }
        val repository = environment.repository
        assertEquals(cancelled, runCatching { repository.refresh(OFFICIAL_CATALOG_URL, fetch) }.exceptionOrNull())
        assertEquals(cancelled, runCatching { repository.scriptText(SOURCE_SCRIPT_URL, fetch) }.exceptionOrNull())
        assertEquals(listOf(OFFICIAL_CATALOG_URL, SOURCE_SCRIPT_URL), requested)
    }

    @Test
    fun scriptsRetryThroughTheMirror() = runBlocking {
        val requested = mutableListOf<String>()
        val text = environment.repository.scriptText(SOURCE_SCRIPT_URL) { url ->
            requested += url
            if (url == SOURCE_SCRIPT_URL) error("jsdelivr down") else SCRIPT_V1
        }
        assertEquals(SCRIPT_V1, text)
        assertEquals(2, requested.size)
        assertEquals(
            "https://raw.githubusercontent.com/venera-app/venera-configs/main/demo.js",
            requested[1],
        )
        assertTrue(
            runCatching {
                environment.repository.scriptText("https://example.org/demo.js") { error("offline") }
            }.isFailure,
        )
    }

    @Test
    fun installUpdateAndRemove() = runBlocking {
        val entry = SourceCatalogEntry("Demo", "demo", "1.0.0", "demo.js", SOURCE_SCRIPT_URL)
        val source = environment.repository.install(entry) { SCRIPT_V1 }.value
        assertEquals("1.0.0", source.version)
        assertEquals(listOf("demo" to true), installs)
        assertEquals(1, environment.repository.sources().size)
        assertTrue(environment.repository.availableUpdates(listOf(entry)).isEmpty())

        val newer = entry.copy(version = "1.1.0")
        assertEquals(setOf("demo"), environment.repository.availableUpdates(listOf(newer)).keys)
        val updated = environment.repository.update(source, newer) { SCRIPT_V2 }
        assertEquals("1.1.0", updated.version)
        assertEquals(listOf("demo" to true), installs)
        assertTrue(removals.isEmpty())
        assertEquals(listOf("demo"), environment.repository.sources().map { it.key })
        assertTrue(environment.repository.availableUpdates(listOf(newer)).isEmpty())

        assertTrue(environment.repository.remove("demo").value)
        assertEquals(listOf("demo"), removals)
        assertFalse(updated.filePath.exists())
        assertTrue(environment.repository.sources().isEmpty())
    }

    @Test
    fun onlySuccessfulRemovalClearsTheDisabledKeyBeforeReinstall() = runBlocking {
        val repository = environment.repository
        val store = environment.implicit
        val source = repository.installScript("demo.js", SCRIPT_V1).value
        store.setComicSourceEnabled("demo", false)
        store.setComicSourceEnabled("missing", false)
        assertFalse(repository.remove("missing").value)
        source.filePath.writeText(SCRIPT_V2)
        try {
            repository.remove("demo")
            error("modified source should not be removed")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("文件已变更"))
        }
        assertEquals(setOf("missing", "demo"), store.disabledComicSources.first())
        assertTrue(removals.isEmpty())
        source.filePath.writeText(SCRIPT_V1)
        assertTrue(repository.remove("demo").value)
        assertEquals(setOf("missing"), store.disabledComicSources.first())
        repository.installScript("demo.js", SCRIPT_V2)
        assertEquals(listOf("demo" to true, "demo" to true), installs)
        assertEquals(listOf("demo"), removals)
        assertEquals(setOf("missing"), store.disabledComicSources.first())
    }

    @Test
    fun localScriptImportUsesTheFileStemAsName() = runBlocking {
        val source = environment.repository.installFromAddress("https://example.org/my-source.js") { SCRIPT_V1 }.value
        assertEquals("my-source.js", source.filePath.name)
        assertEquals("demo", source.key)
        assertEquals(listOf("demo" to true), installs)
    }

    @Test
    fun duplicateRejectionIsSilentAndSuccessfulReimportDoesNotGrantAgain() = runBlocking {
        val repository = environment.repository
        val original = environment.manager.install(SCRIPT_V1, "demo.js")
        try {
            repository.installScript("demo.js", SCRIPT_V2)
            error("mounted duplicate should be rejected")
        } catch (error: ComicSourceParseException) {
            assertTrue(error.message.orEmpty().contains("已安装相同标识"))
        }
        assertTrue(installs.isEmpty())
        // Simulate a lost JS mount while the manager still owns the installed key.
        assertEquals(true, environment.manager.evaluateDebugJs("delete ComicSource.sources.demo"))
        val repaired = repository.installScript("demo.js", SCRIPT_V2).value
        assertEquals("1.1.0", repaired.version)
        assertEquals(original.filePath, repaired.filePath)
        assertTrue(runCatching { original.isLogged() }.isFailure)
        assertEquals("1.1.0", environment.manager.reload().single().version)
        assertEquals(listOf("demo" to false), installs)
    }

    @Test
    fun freshInstallResetsAStaleDisabledKeyButUpdatesKeepIt() = runBlocking {
        val repository = environment.repository
        val store = environment.implicit
        store.setComicSourceEnabled("demo", false)
        store.setComicSourceEnabled("other", false)
        val source = repository.installScript("demo.js", SCRIPT_V1).value
        assertEquals(setOf("other"), store.disabledComicSources.first())
        store.setComicSourceEnabled("demo", false)
        val entry = SourceCatalogEntry("Demo", "demo", "1.1.0", "demo.js", SOURCE_SCRIPT_URL)
        repository.update(source, entry) { SCRIPT_V2 }
        assertEquals(setOf("other", "demo"), store.disabledComicSources.first())
    }

    @Test
    fun removalReportsPreferenceFailureAndNextInstallRepairsIt() = runBlocking {
        val prefs = environment.implicitPreferences
        val broken = object : DataStore<Preferences> by prefs {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                throw IOException("unavailable")
        }
        val repository = SourceCatalogRepository(
            ApplicationProvider.getApplicationContext(), environment.manager, environment.http, environment.settings,
            ImplicitDataStore(broken), registration,
        )
        val source = environment.repository.installScript("demo.js", SCRIPT_V1).value
        environment.implicit.setComicSourceEnabled("demo", false)
        val removed = repository.remove("demo")
        assertEquals("已删除，停用状态未重置，请检查漫画源设置", removed.removalMessage())
        assertFalse(source.filePath.exists())
        assertEquals(listOf("demo"), removals)
        assertEquals(setOf("demo"), environment.implicit.disabledComicSources.first())
        assertEquals("已安装 Demo", environment.repository.installScript("demo.js", SCRIPT_V2).installMessage())
        assertTrue(environment.implicit.disabledComicSources.first().isEmpty())
    }

    @Test
    fun registrationFailuresCannotUndoCommittedInstallOrRemoval() = runBlocking {
        onRegistration = { throw IOException("registration unavailable") }
        val repository = environment.repository
        val installed = repository.installScript("demo.js", SCRIPT_V1)
        assertEquals("已安装 Demo，追更未同步，请在追更设置中重试", installed.installMessage())
        val source = installed.value
        assertTrue(source.filePath.isFile)
        assertEquals(source, repository.find("demo"))
        environment.implicit.setComicSourceEnabled("demo", false)
        val removed = repository.remove("demo")
        assertTrue(removed.value)
        assertEquals("已删除，追更未同步，请在追更设置中重试", removed.removalMessage())
        assertFalse(source.filePath.exists())
        assertTrue(repository.sources().isEmpty())
        assertTrue(environment.implicit.disabledComicSources.first().isEmpty())
        assertEquals(listOf("demo" to true), installs)
        assertEquals(listOf("demo"), removals)
    }

    @Test
    fun registrationCancellationPropagatesAfterBothCommits() = runBlocking {
        val repository = environment.repository
        val cancelled = CancellationException("registration cancelled")
        onRegistration = { throw cancelled }
        try {
            repository.installScript("demo.js", SCRIPT_V1)
            error("install swallowed cancellation")
        } catch (error: CancellationException) {
            assertEquals(cancelled.message, error.message)
        }
        assertTrue(repository.find("demo") != null)
        try {
            repository.remove("demo")
            error("remove swallowed cancellation")
        } catch (error: CancellationException) {
            assertEquals(cancelled.message, error.message)
        }
        assertTrue(repository.sources().isEmpty())
    }

    @Test
    fun cancelledInstallerFinishesRegistrationWithoutReportingSuccess() = runBlocking {
        var registered = false
        val installing = launch(start = CoroutineStart.LAZY) {
            environment.repository.installScript("demo.js", SCRIPT_V1)
            error("cancelled caller must not receive a success result")
        }
        onRegistration = {
            installing.cancel()
            yield()
            registered = true
        }
        installing.join()
        assertTrue(registered)
        assertTrue(installing.isCancelled)
        assertEquals(listOf("demo" to true), installs)
        assertTrue(environment.repository.find("demo")?.filePath?.isFile == true)
    }

    @Test
    fun cancellingRemovalStillFinishesRevocationBeforeReinstall() = runBlocking {
        val repository = environment.repository
        repository.installScript("demo.js", SCRIPT_V1)
        val revoking = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var revoked = false
        onRegistration = {
            revoking.complete(Unit)
            release.await()
            revoked = true
        }
        val removing = launch {
            repository.remove("demo")
            error("cancelled caller must not receive a success result")
        }
        try {
            withTimeout(5000) { revoking.await() }
            removing.cancel()
            onRegistration = { assertTrue("reinstall must wait for revocation", revoked) }
            val reinstall = async(start = CoroutineStart.UNDISPATCHED) { repository.installScript("demo.js", SCRIPT_V2) }
            assertFalse(reinstall.isCompleted)
            release.complete(Unit)
            removing.join()
            assertEquals("1.1.0", reinstall.await().value.version)
            assertTrue(revoked)
            assertEquals(listOf("demo" to true, "demo" to true), installs)
        } finally {
            release.complete(Unit)
        }
    }

    private companion object {
        const val SOURCE_SCRIPT_URL =
            "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/demo.js"

        val SCRIPT_V1 = """
            class Demo extends ComicSource {
                key = 'demo';
                name = 'Demo';
                version = '1.0.0';
            }
        """.trimIndent()

        val SCRIPT_V2 = """
            class Demo extends ComicSource {
                key = 'demo';
                name = 'Demo';
                version = '1.1.0';
            }
        """.trimIndent()
    }
}
