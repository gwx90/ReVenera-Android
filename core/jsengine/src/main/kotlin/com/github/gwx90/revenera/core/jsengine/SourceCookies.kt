package com.github.gwx90.revenera.core.jsengine

import com.github.gwx90.revenera.core.network.RoomCookieJar
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** A login hook may read its own cookies, including via HTTP, before deciding
 * whether to accept the account. A failed or superseded hook drops this jar. */
internal class SourceCookies(private val saved: RoomCookieJar) : CookieJar {
    private val changes = mutableListOf<Pair<HttpUrl, List<Cookie>?>>()

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (changes.isEmpty()) return saved.loadForRequest(url)
        val result = saved.loadForRequest(url).toMutableList()
        for ((origin, cookies) in changes) {
            if (cookies == null) {
                if (origin.host == url.host) result.removeAll { it.matches(origin) }
                continue
            }
            for (cookie in cookies) {
                if (!cookie.matches(url)) continue
                result.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                if (cookie.expiresAt > System.currentTimeMillis()) result.add(cookie)
            }
        }
        return result.sortedByDescending { it.path.length }
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isNotEmpty()) changes.add(url to cookies.toList())
    }

    @Synchronized
    fun clear(url: HttpUrl) {
        changes.add(url to null)
    }

    fun capture(url: String, header: String) {
        val origin = url.toHttpUrl()
        require(origin.isHttps && header.length <= 65536 && '\n' !in header && '\r' !in header)
        val cookies = header.split(';').mapNotNull { field ->
            if (field.isBlank()) null else Cookie.parse(origin, field.trim() + "; Path=/; Secure")
        }
        saveFromResponse(origin, cookies)
    }

    @Synchronized
    fun publish() {
        for ((url, cookies) in changes) {
            if (cookies == null) saved.deleteCookies(url) else saved.saveFromResponse(url, cookies)
        }
        changes.clear()
    }
}
