package com.github.gwx90.revenera.core.network

import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.nio.charset.StandardCharsets
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

enum class ProxyMode { DIRECT, SYSTEM, MANUAL }

/** Parsed proxy settings. A missing scheme means an HTTP proxy for compatibility with v1. */
data class ParsedProxy(
    val mode: ProxyMode,
    val type: Proxy.Type? = null,
    val host: String? = null,
    val port: Int? = null,
    val username: String? = null,
    val password: String? = null,
) {
    val proxy: Proxy?
        get() = if (mode == ProxyMode.MANUAL && host != null && port != null) {
            Proxy(type ?: Proxy.Type.HTTP, java.net.InetSocketAddress.createUnresolved(host, port))
        } else {
            null
        }
}

object ProxySpecParser {
    fun parse(raw: String?): ParsedProxy {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.equals("direct", ignoreCase = true)) {
            return ParsedProxy(ProxyMode.DIRECT)
        }
        if (value.equals("system", ignoreCase = true)) {
            return ParsedProxy(ProxyMode.SYSTEM)
        }

        val scheme = when {
            value.startsWith("socks5h://", ignoreCase = true) -> "socks5h"
            value.startsWith("socks5://", ignoreCase = true) -> "socks5"
            value.startsWith("socks4://", ignoreCase = true) -> "socks4"
            value.startsWith("socks://", ignoreCase = true) -> "socks"
            value.startsWith("https://", ignoreCase = true) -> "https"
            value.startsWith("http://", ignoreCase = true) -> "http"
            else -> "http"
        }
        val uri = try {
            URI(if (value.contains("://")) value else "http://$value")
        } catch (_: java.net.URISyntaxException) {
            throw IllegalArgumentException("代理地址格式不正确")
        }
        val host = uri.host?.trim()?.trim('[', ']')
            ?: throw IllegalArgumentException("请填写代理主机地址")
        val port = uri.port.takeIf { it > 0 }
            ?: throw IllegalArgumentException("请填写代理端口")
        require(port in 1..65535) { "代理端口必须在 1 到 65535 之间" }

        val credentials = uri.rawUserInfo?.split(":", limit = 2).orEmpty()
        val username = credentials.getOrNull(0)?.decodeUriComponent()
        val password = credentials.getOrNull(1)?.decodeUriComponent().orEmpty().takeIf {
            credentials.size > 1
        }
        val type = if (scheme.startsWith("socks")) Proxy.Type.SOCKS else Proxy.Type.HTTP
        return ParsedProxy(
            mode = ProxyMode.MANUAL,
            type = type,
            host = host,
            port = port,
            username = username,
            password = password,
        )
    }

    private fun String.decodeUriComponent(): String =
        java.net.URLDecoder.decode(this, StandardCharsets.UTF_8.name())
}

/** ProxySelector that never recursively delegates to itself for `system`. */
class ReVeneraProxySelector(
    private val proxy: ParsedProxy,
    private val systemSelector: ProxySelector? = ProxySelector.getDefault(),
) : ProxySelector() {
    override fun select(uri: URI): List<Proxy> = when (proxy.mode) {
        ProxyMode.DIRECT -> listOf(Proxy.NO_PROXY)
        ProxyMode.MANUAL -> listOf(proxy.proxy ?: Proxy.NO_PROXY)
        ProxyMode.SYSTEM -> {
            val delegate = systemSelector
            if (delegate == null || delegate === this) listOf(Proxy.NO_PROXY) else {
                runCatching { delegate.select(uri) }
                    .getOrDefault(listOf(Proxy.NO_PROXY))
                    .ifEmpty { listOf(Proxy.NO_PROXY) }
            }
        }
    }

    override fun connectFailed(uri: URI, sa: java.net.SocketAddress, ioe: java.io.IOException) {
        if (proxy.mode == ProxyMode.SYSTEM && systemSelector !== this) {
            systemSelector?.connectFailed(uri, sa, ioe)
        }
    }
}

/** Injects HTTP Basic proxy credentials after a 407 challenge. */
class ReVeneraProxyAuthenticator(private val proxy: ParsedProxy) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.code != 407 || proxy.mode != ProxyMode.MANUAL) return null
        val username = proxy.username ?: return null
        val password = proxy.password ?: ""
        if (response.request.header("Proxy-Authorization") != null) return null
        return response.request.newBuilder()
            .header("Proxy-Authorization", Credentials.basic(username, password))
            .build()
    }
}
