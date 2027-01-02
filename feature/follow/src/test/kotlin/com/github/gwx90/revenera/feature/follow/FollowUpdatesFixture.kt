package com.github.gwx90.revenera.feature.follow

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.inspector.WindowInspector
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.allViews
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
internal abstract class FollowUpdatesFixture {
    protected val app = ApplicationProvider.getApplicationContext<Context>()
    protected val db = DatabaseModule.provideDatabase(app)
    protected val favorites = LocalFavoritesRepository(db.favoriteDao())
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun store(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        File(app.filesDir, "$name.preferences_pb")
    }
    protected val settings = AppSettingsStore(store("settings"))
    protected val preferences = store("implicit")
    protected val implicit = ImplicitDataStore(preferences)
    private val http = ReVeneraHttpClient(object : OkHttpClientProvider {
        override suspend fun currentClient() = error("Unexpected external request")
    }, MemoryResponseCache(), CloudflareChallengeCoordinator())
    private val dispatcher = JsMessageDispatcher(app, http, RoomCookieJar(db.cookieDao()))
    protected val runtime = QuickJsRuntime(app, dispatcher)
    protected val sources = ComicSourceManager(app, ComicSourceParser(app, runtime), runtime)
    protected val gateway = TestGateway()
    protected val notifications = mutableListOf<Int>()
    protected var sessionAlerts = 0
    protected val repository = FollowUpdatesRepository(
        favorites, settings, implicit, { sources }, gateway, object : FollowNotifier {
            override fun notifyUpdates(count: Int) { notifications.add(count) }
            override fun notifySessionExpired() { sessionAlerts++ }
        }, Dispatchers.IO,
    )
    protected val registrar: FollowSourceRegistration = FollowSourceRegistrar(app, repository, implicit)

    @Before
    fun prepare() = runBlocking {
        favorites.createFolder("F")
        settings.update { it.copy(followUpdatesFolder = "F") }
    }

    @After
    fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        // WorkManager outlives the test's scheduler and DataStore in Robolectric.
        if (WorkManager.isInitialized()) {
            val work = WorkManager.getInstance(app)
            work.cancelUniqueWork(SUBSCRIPTION_WORK).result.get(5, TimeUnit.SECONDS)
            work.cancelUniqueWork(PERIODIC_WORK).result.get(5, TimeUnit.SECONDS)
        }
        runtime.close()
        dispatcher.close()
        db.close()
    }

    protected fun workManager() = try {
        WorkManager.getInstance(app)
    } catch (_: IllegalStateException) {
        WorkManager.initialize(app, Configuration.Builder().build())
        WorkManager.getInstance(app)
    }

    protected fun localScript(name: String = "独立源") = """
        class Extra extends ComicSource {
            name = "$name"
            key = "extra"
            version = "1.0.0"
            day = 1
            calls = 0
            comic = {loadInfo: async id => {
                this.calls++
                return { title: id, updateTime: "2026-3-" + this.day }
            }}
        }
    """.trimIndent()

    protected suspend fun installExtra() {
        sources.install(localScript(), "extra.js")
        registrar.onSourceInstalled("extra")
        favorites.addToFolder("F", Comic("x", "Extra", "extra"))
    }

    protected suspend fun localCalls() = (runtime.eval("ComicSource.sources.extra.calls") as Number).toInt()

    protected suspend fun installJm() {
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

    protected suspend fun prepareServer() {
        installJm()
        repository.pair(gateway.parseInvite("invite"), null)
        assertTrue(repository.configuration.first().permissions.isEmpty())
        implicit.setFollowSource("device", FollowSource.JM, true)
    }

    protected fun pendingSubscriptions() = workManager().getWorkInfosForUniqueWork(SUBSCRIPTION_WORK)
        .get(5, TimeUnit.SECONDS).filterNot { it.state.isFinished }

    protected fun observeWork(work: WorkManager) = scope.launch {
        FollowScheduler(app, repository, favorites, Dispatchers.IO).observe(work)
    }

    protected suspend fun awaitSubscription(previous: WorkInfo? = null) = withTimeout(5_000) {
        workManager().getWorkInfosForUniqueWorkFlow(SUBSCRIPTION_WORK).first { requests ->
            requests.singleOrNull { !it.state.isFinished }?.let { it.id != previous?.id } == true
        }.single { !it.state.isFinished }
    }

    protected suspend fun FollowViewModel.awaitPairing() = withTimeout(5_000) {
        while (pairing.value) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    protected fun frames(count: Int = 1) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
    }

    protected fun nodes() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
        .filter { it.isAttachedToWindow }.filterIsInstance<RootForTest>().flatMap {
            it.measureAndLayoutForTest()
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        }.toList()

    protected fun textNode(text: String) = nodes().singleOrNull {
        it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == text
    }

    protected fun label(text: String) = textNode(text)?.config

    protected fun button(text: String) = checkNotNull(label(text)) { text }

    protected fun awaitUi(ready: () -> Boolean) {
        // Advancing the test clock alone can starve real DataStore and source IO.
        repeat(200) {
            frames()
            if (ready()) return
            Thread.sleep(10)
        }
        error("Follow options did not settle")
    }

    protected suspend fun installCopy() {
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "copy_manga"
                version = "1.0.0"
                day = 1
                comic = {loadInfo: async id => ({ title: id, updateTime: "2026-3-" + this.day })}
                get isLogged() { return true }
                loadData(key) { return key === "token" ? "test-copy-token" : null }
            }
        """.trimIndent(), "copy_manga.js")
    }

    protected suspend fun prepareCopy() {
        installCopy()
        favorites.addToFolder("F", Comic("chapter", "Copy", "copy_manga"))
        repository.pair(gateway.parseInvite("invite"), null)
        implicit.setFollowSource("device", FollowSource.COPY, true)
    }

    protected suspend fun shareCopy() {
        prepareCopy()
        implicit.setPrivateFollowCopySession("device", true)
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals("test-copy-token", gateway.sent.getValue(FollowSource.COPY).token)
    }

    protected suspend fun pairDynamic(mode: FollowMode = FollowMode.SELF_HOSTED) {
        gateway.dynamicEnabled = true
        gateway.serverMode = mode
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
    }

    protected class TestGateway : FollowPushGateway {
        override var serverMode = FollowMode.SELF_HOSTED
        override val connection = MutableStateFlow(FollowConnection())
        override val scanner = object : ActivityResultContract<Unit, String?>() {
            override fun createIntent(context: Context, input: Unit) = Intent("scan")
            override fun parseResult(resultCode: Int, intent: Intent?) = intent?.getStringExtra("invite")
        }
        var registration = false
        var dynamicEnabled = false
        var discoveries = 0
        var staleReceipt = false
        var omitted = emptySet<String>()
        var issue: String? = null
        var reply: ((Long, Set<String>) -> DynamicResult)? = null
        var dynamicChanges = emptyMap<String, Map<String, Long>>()
        val snapshots = mutableListOf<Pair<Long, List<DynamicEntry>>>()

        override suspend fun capabilities(installation: String): FollowCapabilities {
            check(connection.value.installation == installation)
            discoveries++
            val legacy = super.capabilities(installation)
            return FollowCapabilities(legacy.builtIns - omitted, dynamicEnabled, registration)
        }

        override suspend fun syncDynamic(installation: String, revision: Long, entries: List<DynamicEntry>): DynamicResult {
            check(connection.value.installation == installation && dynamicEnabled)
            snapshots += revision to entries
            if (offline) throw IOException("offline")
            val keys = entries.map { it.script.key }.toSet()
            reply?.let { return it(revision, keys) }
            val accepted = if (issue == "source_untrusted") emptySet() else keys
            return DynamicResult(if (staleReceipt) revision - 1 else revision, accepted, dynamicChanges.filterKeys { it in accepted },
                issue?.let { reason -> keys.associateWith { reason } }.orEmpty())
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
        var unsubscribeAttempts = 0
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
            unsubscribeAttempts++
            if (offline) throw IOException("relay offline")
            unsubscribeCount++
            sent = emptyMap()
            if (forget) connection.value = FollowConnection()
        }
    }
}
