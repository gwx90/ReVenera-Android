package com.github.gwx90.revenera.core.network

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal const val WEB_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
    "(KHTML, like Gecko) Chrome/119.0.0.0 Safari/537.36"

// Install both stages together. BridgeInterceptor injects the target jar between them.
fun OkHttpClient.Builder.sourceUserAgent(webView: String?): OkHttpClient.Builder =
    addInterceptor(UserAgentInterceptor(webView?.trim()?.takeIf { it.isNotEmpty() }))
        .addNetworkInterceptor { chain -> chain.proceed(chain.request().forExchange()) }

class UserAgentInterceptor internal constructor(private val webView: String?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val explicit = !request.header("User-Agent").isNullOrBlank()
        val policy = ExchangeHeaders(request, if (explicit) null else webView)
        return chain.proceed(request.newBuilder()
            .removeHeader("Cookie")
            .removeHeader("Proxy-Authorization")
            .tag(ExchangeHeaders::class.java, policy)
            .apply { if (!explicit) header("User-Agent", WEB_USER_AGENT) }
            .build())
    }
}

// One instance per call. Once we leave the origin, even a redirect back must use the jar.
private class ExchangeHeaders(var caller: Request?, val webView: String?)

internal fun Request.forExchange(): Request {
    val policy = tag(ExchangeHeaders::class.java) ?: return this
    val origin = policy.caller?.url
    if (origin != null && (url.scheme != origin.scheme || url.host != origin.host || url.port != origin.port)) {
        policy.caller = null
    }
    // Both redirect engines strip Authorization. Preserve credentials from a fresh proxy challenge.
    val proxy = policy.caller?.header("Proxy-Authorization")
    val supplied = policy.caller?.headers("Cookie").orEmpty()
    val cookies = supplied.ifEmpty { headers("Cookie") }
    val webView = policy.webView?.takeIf { cookies.any(::hasClearanceCookie) }
    if (supplied.isEmpty() && proxy == null && webView == null) return this
    return newBuilder().apply {
        if (proxy != null) header("Proxy-Authorization", proxy)
        if (supplied.isNotEmpty()) header("Cookie", supplied.joinToString("; "))
        if (webView != null) header("User-Agent", webView)
    }.build()
}
