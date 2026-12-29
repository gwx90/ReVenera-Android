package com.github.gwx90.revenera.core.network

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.startup.AppInitializer
import androidx.startup.InitializationProvider
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.network.di.NetworkModule
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.ReflectionHelpers

class CloudflareTest {
    @Test
    fun detectsMitigatedChallengeOn403And503() {
        val headers = mapOf("cf-mitigated" to listOf("challenge"))
        assertTrue(CloudflareDetector.isChallenge(403, headers, ByteArray(0)))
        assertTrue(CloudflareDetector.isChallenge(503, headers, ByteArray(0)))
        assertFalse(CloudflareDetector.isChallenge(200, headers, ByteArray(0)))
    }

    @Test
    fun detectsCloudflareHtmlMarker() {
        val body = "<html><title>Just a moment...</title><div id=challenge-form>".toByteArray(
            StandardCharsets.UTF_8,
        )
        assertTrue(
            CloudflareDetector.isChallenge(
                403,
                mapOf("server" to listOf("cloudflare")),
                body,
            ),
        )
    }

    @Test
    fun staleChallengeNeitherOpensNorRetriesAndNextRequestStillSucceeds() = runBlocking {
        val challenge = HttpResponse(403, mapOf("cf-mitigated" to listOf("challenge")), byteArrayOf(), "https://example.com")
        val ok = challenge.copy(statusCode = 200)
        var dialogs = 0
        var retries = 0
        val coordinator = CloudflareChallengeCoordinator {
            if (++dialogs == 1) currentCoroutineContext().cancel()
            CloudflareChallengeResult()
        }
        suspend fun request() = coordinator.retryIfChallenged(challenge) { retries++; ok }
        async { cancel(); request() }.join()
        assertEquals(0, dialogs)
        async { request() }.join()
        assertEquals(1, dialogs)
        assertEquals(0, retries)
        assertSame(ok, request())
        assertEquals(2, dialogs)
        assertEquals(1, retries)
    }

    @Test
    fun challengeAddressIsSeparateFromUserMessage() {
        val challenge = CloudflareException("https://example.com/")
        assertEquals("https://example.com/", challenge.url)
        assertEquals("请先通过 Cloudflare 验证", challenge.message)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [CloudflareWebViewTest.MainThreadWebView::class])
class CloudflareWebViewTest {
    @Implements(WebViewFeature::class, isInAndroidSdk = false)
    class ProxyFeature {
        companion object {
            @Implementation @JvmStatic
            fun isFeatureSupported(feature: String) = feature == WebViewFeature.PROXY_OVERRIDE
        }
    }

    @Implements(ProxyController::class, isInAndroidSdk = false)
    class DelayedProxy {
        companion object {
            var acknowledge: Runnable? = null

            @Implementation @JvmStatic
            fun getInstance(): ProxyController = object : ProxyController() {
                override fun setProxyOverride(config: ProxyConfig, executor: Executor, listener: Runnable) {
                    assertEquals("http://proxy.test:8080", config.proxyRules.single().url)
                    executor.execute(listener)
                }

                override fun clearProxyOverride(executor: Executor, listener: Runnable) {
                    acknowledge = Runnable { executor.execute(listener) }
                }
            }
        }
    }

    @Implements(WebView::class)
    class MainThreadWebView : ShadowWebView() {
        @Implementation
        fun stopLoading() = assertSame(Looper.getMainLooper(), Looper.myLooper())

        @Implementation
        override fun loadUrl(url: String) {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            super.loadUrl(url)
        }

        @Implementation
        override fun destroy() {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            assertFalse(wasDestroyCalled())
            super.destroy()
        }
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(Dispatchers.IO)
    private val db = Room.inMemoryDatabaseBuilder(app, ReVeneraDatabase::class.java).build()
    private val jar = RoomCookieJar(db.cookieDao())
    private val implicit = ImplicitDataStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("challenge.preferences_pb")
    })
    private val main = shadowOf(Looper.getMainLooper())
    private val url = "https://img.example.com/verify"

    @After
    fun tearDown() {
        scope.cancel()
        main.idle()
        db.close()
        // Robolectric replaces Application between tests but retains the App Startup singleton.
        ReflectionHelpers.setStaticField(AppInitializer::class.java, "sInstance", null)
    }

    @Test
    @Config(instrumentedPackages = ["androidx.webkit"], shadows = [ProxyFeature::class, DelayedProxy::class])
    fun unconfirmedClearBlocksOtherHandlersUntilLateAcknowledgement() = runBlocking {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val manual = AndroidWebViewCloudflareChallengeHandler(app, jar, implicit, host::get,
                proxyProvider = { ProxySpecParser.parse("proxy.test:8080") })
            val direct = AndroidWebViewCloudflareChallengeHandler(app, jar, implicit, host::get)
            val first = scope.async { manual.solve(url) }
            val (dialog, _) = awaitDialog(first)
            dialog.cancel()
            pumpUntil { DelayedProxy.acknowledge != null }
            assertFalse(first.isCompleted)
            main.idleFor(Duration.ofSeconds(2))
            pumpUntil { first.isCompleted }
            assertNull(first.await())
            assertTrue(ShadowLog.getLogsForTag("ReVeneraNetwork").any { "timed out" in it.msg })
            val blocked = scope.async { direct.solve(url) }
            pumpUntil { blocked.isCompleted || ShadowDialog.getLatestDialog()?.isShowing == true }
            assertSame(dialog, ShadowDialog.getLatestDialog())
            assertNull(blocked.await())
            DelayedProxy.acknowledge!!.run()
            main.idle()
            val next = scope.async { direct.solve(url) }
            awaitDialog(next).first.cancel()
            pumpUntil { next.isCompleted }
            assertNull(next.await())
        }
    }

    @Test
    fun backgroundSolveUsesMainLooperAndPersistsBeforeReturning() = runBlocking {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val handler = AndroidWebViewCloudflareChallengeHandler(app, jar, implicit, activityProvider = {
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                host.get()
            })
            val result = scope.async { handler.solve(url) }
            val (dialog, view) = awaitDialog(result)
            assertEquals(url, shadowOf(view).lastLoadedUrl)
            val client = shadowOf(view).webViewClient
            client.onPageFinished(view, url)
            assertFalse(result.isCompleted)
            view.settings.userAgentString = "Reader/Test"
            CookieManager.getInstance().setCookie(url, "cf_clearance=test")
            repeat(2) { client.onPageFinished(view, url) }
            pumpUntil { result.isCompleted }
            assertEquals("Reader/Test", result.await()?.userAgent)
            assertEquals("Reader/Test", implicit.current().ua)
            assertEquals("test", jar.getCookies("https://www.example.com/").single().value)
            assertFalse(dialog.isShowing)
            assertNull(view.parent)
            assertTrue(shadowOf(view).wasDestroyCalled())
        }
    }

    @Test
    fun firstActivityPrecedesLazyNetworkInjectionAndPauseDismissesChallenge() = runBlocking {
        Robolectric.setupContentProvider(InitializationProvider::class.java)
        assertTrue(AppInitializer.getInstance(app).isEagerlyInitialized(ForegroundActivity::class.java))
        val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) {
            app.filesDir.resolve("settings.preferences_pb")
        })
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val handler = NetworkModule.provideCloudflareHandler(app, jar, implicit, settings)
            val foreground = AppInitializer.getInstance(app).initializeComponent(ForegroundActivity::class.java)
            assertSame(host.get(), foreground.current())
            val result = scope.async { handler.solve(url) }
            val (dialog, view) = awaitDialog(result)
            assertSame(host.get(), dialog.ownerActivity)
            host.pause()
            assertNull(foreground.current())
            pumpUntil { result.isCompleted }
            assertNull(result.await())
            assertFalse(dialog.isShowing)
            assertTrue(shadowOf(view).wasDestroyCalled())
            host.resume()
            assertSame(host.get(), foreground.current())
            host.get().finish()
            assertNull(foreground.current())
        }
    }

    @Test
    fun backgroundRequestWithoutResumedActivityDoesNotOpenWindow() = runBlocking {
        val handler = AndroidWebViewCloudflareChallengeHandler(app, jar, implicit)
        val result = scope.async { handler.solve(url) }
        pumpUntil { result.isCompleted }
        assertNull(result.await())
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun cancelledQueuedChallengeNeverReplacesActiveDialog() = runBlocking {
        val handler = AndroidWebViewCloudflareChallengeHandler(app, jar, implicit)
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val live = scope.async { handler.solve(url) }
            val (dialog, _) = awaitDialog(live)
            val queued = async(Dispatchers.Main.immediate) { handler.solve(url) }
            main.idle()
            queued.cancel()
            pumpUntil { queued.isCompleted }
            assertTrue(dialog.isShowing)
            dialog.dismiss()
            pumpUntil { live.isCompleted }
            assertSame(dialog, ShadowDialog.getLatestDialog())
            assertFalse(dialog.isShowing)
        }
    }

    @Test
    fun callerCancellationReleasesView() = checkRelease(cancelled = true) { job, _, _ -> job.cancel() }

    @Test
    fun dialogCancellationReleasesView() = checkRelease { _, dialog, _ -> dialog.cancel() }

    @Test
    fun timeoutReleasesView() = checkRelease { _, _, _ -> main.idleFor(Duration.ofSeconds(2)) }

    @Test
    fun rendererExitReleasesView() = checkRelease { _, _, view ->
        assertTrue(shadowOf(view).webViewClient.onRenderProcessGone(view, null))
    }

    private fun checkRelease(
        cancelled: Boolean = false,
        close: (Deferred<*>, Dialog, WebView) -> Unit,
    ) = runBlocking {
        val handler = AndroidWebViewCloudflareChallengeHandler(app, jar, implicit, timeoutMs = 1_000)
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val result = scope.async { handler.solve(url) }
            val (dialog, view) = awaitDialog(result)
            val client = shadowOf(view).webViewClient
            close(result, dialog, view)
            pumpUntil { result.isCompleted }
            assertEquals(cancelled, result.isCancelled)
            if (!cancelled) assertNull(result.await())
            assertFalse(dialog.isShowing)
            assertTrue(shadowOf(view).wasDestroyCalled())
            client.onPageFinished(view, url)
        }
    }

    private suspend fun awaitDialog(result: Deferred<*>): Pair<Dialog, WebView> {
        pumpUntil { result.isCompleted || ShadowDialog.getLatestDialog()?.isShowing == true }
        if (result.isCompleted) error("Challenge closed before display: ${result.await()}")
        val dialog = ShadowDialog.getLatestDialog()
        return dialog to (dialog.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as WebView)
    }

    private suspend fun pumpUntil(done: () -> Boolean) = withTimeout(5_000) {
        while (!done()) {
            main.idle()
            delay(5)
        }
    }
}
