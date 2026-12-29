package com.github.gwx90.revenera.core.network

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.util.Log
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import java.net.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val clearanceCookie = Regex("""(?:^|;)\s*cf_clearance=(?:"[^";\s]+"|[^";\s]+)\s*(?:;|$)""")

internal fun hasClearanceCookie(header: String): Boolean = clearanceCookie.containsMatchIn(header)

class CloudflareException(val url: String) : java.io.IOException("请先通过 Cloudflare 验证")

data class CloudflareChallengeResult(
    val userAgent: String? = null,
    val cookieHeader: String? = null,
)

fun interface CloudflareChallengeHandler {
    suspend fun solve(url: String): CloudflareChallengeResult?
}

object CloudflareDetector {
    private val challengeMarkers = listOf(
        "challenge-platform",
        "window._cf_chl_opt",
        "cf-chl-",
        "#challenge-form",
        "just a moment",
        "verify you are human",
    )

    fun isChallenge(statusCode: Int, headers: Map<String, List<String>>, body: ByteArray): Boolean {
        if (statusCode != 403 && statusCode != 503) return false
        val normalized = headers.entries.associate { it.key.lowercase() to it.value }
        val mitigated = normalized["cf-mitigated"].orEmpty().any {
            it.equals("challenge", ignoreCase = true)
        }
        if (mitigated) return true
        val serverCloudflare = normalized["server"].orEmpty().any {
            it.contains("cloudflare", ignoreCase = true)
        }
        val content = body.toString(Charsets.UTF_8).lowercase()
        return serverCloudflare && challengeMarkers.any(content::contains)
    }
}

class CloudflareChallengeCoordinator(
    private val handler: CloudflareChallengeHandler = CloudflareChallengeHandler { null },
) {
    private fun HttpResponse.isChallenge() = CloudflareDetector.isChallenge(statusCode, headers, bodyBytes)

    /** A retry uses a fresh session and must bypass the original cache key. */
    internal suspend inline fun retryIfChallenged(response: HttpResponse, retry: () -> HttpResponse): HttpResponse? {
        if (!response.isChallenge()) return null
        currentCoroutineContext().ensureActive()
        val clearance = handler.solve(response.finalUrl)
        currentCoroutineContext().ensureActive()
        if (clearance == null) throw CloudflareException(response.finalUrl)
        return retry().also { if (it.isChallenge()) throw CloudflareException(it.finalUrl) }
    }
}

class AndroidWebViewCloudflareChallengeHandler(
    context: Context,
    private val cookieJar: RoomCookieJar,
    private val implicitDataStore: ImplicitDataStore,
    activityProvider: (() -> Activity?)? = null,
    private val proxyProvider: suspend () -> ParsedProxy? = { null },
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : CloudflareChallengeHandler {
    private val foreground = ForegroundActivity.get(context)
    private val activityProvider = activityProvider ?: foreground::current

    override suspend fun solve(url: String): CloudflareChallengeResult? = withContext(Dispatchers.Main.immediate) {
        val host = url.toHttpUrlOrNull()?.host ?: return@withContext null
        if (activityProvider() == null) return@withContext null
        try {
            withTimeoutOrNull(timeoutMs) {
                dialogLock.withLock {
                    currentCoroutineContext().ensureActive()
                    val proxy = withContext(Dispatchers.IO) { proxyProvider() }
                    withProxy(proxy) {
                        val activity = activityProvider() ?: return@withProxy null
                        if (activity.isFinishing || activity.isDestroyed) return@withProxy null
                        showChallenge(activity, url, host)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Missing WebView, invalid proxy, detached window or failed persistence: no HTTP retry.
            null
        }
    }

    private suspend fun showChallenge(activity: Activity, url: String, host: String): CloudflareChallengeResult? {
        val answer = CompletableDeferred<CloudflareChallengeResult?>()
        val dialog = Dialog(activity)
        val webView = WebView(activity)
        var rendererGone = false
        try {
            webView.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = true
                javaScriptEnabled = true
            }
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, pageUrl: String) {
                    if (!answer.isActive || !dialog.isShowing) return
                    val cookies = CookieManager.getInstance().getCookie(url) ?: return
                    if (!hasClearanceCookie(cookies)) return
                    val ua = view.settings.userAgentString?.takeIf { it.isNotBlank() }
                    answer.complete(CloudflareChallengeResult(ua, cookies))
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                    rendererGone = true
                    answer.complete(null)
                    return true
                }
            }
            dialog.setOwnerActivity(activity)
            dialog.setTitle(host)
            dialog.setContentView(webView)
            dialog.setOnDismissListener { answer.complete(null) }
            foreground.watch(dialog)
            currentCoroutineContext().ensureActive()
            dialog.show()
            dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
            webView.loadUrl(url)

            val result = answer.await() ?: return null
            withContext(Dispatchers.IO) {
                cookieJar.importWebViewCookies(url, result.cookieHeader)
                result.userAgent?.let { implicitDataStore.setUserAgent(it) }
            }
            return result
        } finally {
            answer.cancel()
            foreground.unwatch(dialog)
            try {
                dialog.dismiss()
                if (!rendererGone) webView.stopLoading()
            } finally {
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            }
        }
    }

    private suspend fun withProxy(
        proxy: ParsedProxy?,
        load: suspend () -> CloudflareChallengeResult?,
    ): CloudflareChallengeResult? {
        // This guard also covers direct/system requests while a late acknowledgement is pending.
        if (pendingClear?.isActive == true) return null
        if (proxy?.mode != ProxyMode.MANUAL) return load()
        if (proxy.type != Proxy.Type.HTTP || !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            return null
        }
        val host = proxy.host ?: return null
        val port = proxy.port ?: return null
        val address = if (':' in host) "[$host]" else host
        val config = ProxyConfig.Builder().addProxyRule("http://$address:$port").build()
        val controller = ProxyController.getInstance()
        val executor = Dispatchers.Main.asExecutor()
        val applied = CompletableDeferred<Unit>()
        try {
            controller.setProxyOverride(config, executor) { applied.complete(Unit) }
            applied.await()
            return load()
        } finally {
            val cleared = CompletableDeferred<Unit>()
            pendingClear = cleared
            controller.clearProxyOverride(executor) { cleared.complete(Unit) }
            withContext(NonCancellable) {
                if (withTimeoutOrNull(1_000) { cleared.await() } == null) {
                    Log.w("ReVeneraNetwork", "WebView proxy clear timed out; challenges paused until confirmed")
                }
            }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 30_000L
        // A WebView proxy override is process-wide, so only one challenge may own it at a time.
        private val dialogLock = Mutex()
        private var pendingClear: CompletableDeferred<Unit>? = null
    }
}
