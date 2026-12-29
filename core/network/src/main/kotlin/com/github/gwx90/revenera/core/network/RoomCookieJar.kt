package com.github.gwx90.revenera.core.network

import android.webkit.CookieManager
import com.github.gwx90.revenera.core.database.dao.CookieDao
import com.github.gwx90.revenera.core.database.entity.CookieEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** OkHttp CookieJar backed by the Room `cookies` table. */
class RoomCookieJar(
    private val dao: CookieDao,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) : CookieJar {
    override fun loadForRequest(url: HttpUrl): List<Cookie> = runBlocking(dispatcher) {
        val rows = dao.cookiesForRequest(url.host, url.encodedPath, clock())
        // Older WebView imports may have persisted a public suffix such as .github.io.
        val root = if (rows.any { it.domain.startsWith('.') }) url.topPrivateDomain() else null
        rows.filter { row ->
            (url.isHttps || !row.secure) &&
                (!row.domain.startsWith('.') || (root != null && row.domain.endsWith(".$root")))
        }.map { it.toOkHttpCookie() }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        runBlocking(dispatcher) {
            val now = clock()
            cookies.forEach { cookie -> saveCookie(cookie, now) }
        }
    }

    fun setCookies(url: String, cookies: List<Cookie>) = setCookies(url.toHttpUrl(), cookies)

    fun setCookies(url: HttpUrl, cookies: List<Cookie>) = saveFromResponse(url, cookies)

    fun getCookies(url: String): List<Cookie> = loadForRequest(url.toHttpUrl())

    fun getCookies(url: HttpUrl): List<Cookie> = loadForRequest(url)

    fun deleteCookies(url: String, name: String? = null): Int = deleteCookies(url.toHttpUrl(), name)

    fun deleteCookies(url: HttpUrl, name: String? = null): Int = runBlocking(dispatcher) {
        val now = clock()
        dao.deleteExpired(now)
        val rows = dao.byDomains(CookieDao.acceptedDomains(url.host))
            .filter { row ->
                val expires = row.expires
                (name == null || row.name == name) &&
                    CookieDao.pathMatches(row.path, url.encodedPath) &&
                    (expires == null || expires > now)
            }
        rows.sumOf { dao.deleteExact(it.name, it.domain, it.path) }
    }

    /** Imports `CookieManager.getCookie(url)` and stores it under the registrable root domain. */
    fun importWebViewCookies(url: String, cookieHeader: String? = CookieManager.getInstance().getCookie(url)): Int {
        val httpUrl = url.toHttpUrl()
        val rootDomain = normalizeCookieDomain(httpUrl)
        val pairs = cookieHeader.orEmpty().split(';')
            .mapNotNull { part ->
                val separator = part.indexOf('=')
                if (separator <= 0) return@mapNotNull null
                val name = part.substring(0, separator).trim()
                val value = part.substring(separator + 1).trim()
                name.takeIf { it.isNotEmpty() }?.let { it to value }
            }
        return runBlocking(dispatcher) {
            pairs.forEach { (name, value) ->
                dao.upsert(
                    CookieEntity(
                        name = name,
                        value = value,
                        domain = rootDomain,
                        path = "/",
                        // CookieManager omits attributes. Never downgrade a credential read over HTTPS.
                        secure = httpUrl.isHttps,
                    ),
                )
            }
            pairs.size
        }
    }

    private suspend fun saveCookie(cookie: Cookie, now: Long) {
        val storageDomain = if (cookie.hostOnly) cookie.domain else ".${cookie.domain.removePrefix(".")}"
        if (cookie.expiresAt <= now) {
            dao.deleteExact(cookie.name, storageDomain, cookie.path)
            // A server can delete a domain cookie after an older build stored it without a dot.
            if (!cookie.hostOnly) dao.deleteExact(cookie.name, cookie.domain.removePrefix("."), cookie.path)
            return
        }
        dao.upsert(
            CookieEntity(
                name = cookie.name,
                value = cookie.value,
                domain = storageDomain,
                path = cookie.path,
                expires = cookie.expiresAt.takeUnless { it == Long.MAX_VALUE },
                secure = cookie.secure,
                httpOnly = cookie.httpOnly,
            ),
        )
    }

    private fun CookieEntity.toOkHttpCookie(): Cookie {
        val builder = Cookie.Builder().name(name).value(value)
        if (domain.startsWith('.')) builder.domain(domain.removePrefix(".")) else builder.hostOnlyDomain(domain)
        builder.path(path)
        val expiration = expires
        if (expiration != null) builder.expiresAt(expiration)
        if (secure) builder.secure()
        if (httpOnly) builder.httpOnly()
        return builder.build()
    }
}

/** Converts a URL or explicit cookie domain to the root domain used for WebView imports. */
fun normalizeCookieDomain(url: String, domain: String? = null): String =
    normalizeCookieDomain(url.toHttpUrl(), domain)

fun normalizeCookieDomain(url: HttpUrl, domain: String? = null): String {
    val host = domain?.trim()?.trimStart('.')?.lowercase() ?: url.host
    if (host.isEmpty()) return host
    val target = if (host == url.host) url else url.newBuilder().host(host).build()
    val root = target.topPrivateDomain()
    return if (root == null || root == target.host) target.host else ".$root"
}
