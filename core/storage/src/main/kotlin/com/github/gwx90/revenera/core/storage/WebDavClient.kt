package com.github.gwx90.revenera.core.storage

import android.security.NetworkSecurityPolicy
import android.util.Xml
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.network.OverrideDns
import com.github.gwx90.revenera.core.network.ProxySpecParser
import com.github.gwx90.revenera.core.network.ReVeneraProxyAuthenticator
import com.github.gwx90.revenera.core.network.ReVeneraProxySelector
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser

enum class SyncAction { TEST, DOWNLOAD, UPLOAD, STARTUP, AUTO }
enum class SyncResult { CONNECTED, DOWNLOADED, UPLOADED, NEWER_REMOTE, CURRENT }
class BackupProblem(message: String) : IOException(message)

internal data class RemoteFile(val day: Long, val version: Int) {
    val name get() = "$day-$version.venera"
}

private val backupName = Regex("""([0-9]+)-([0-9]+)\.venera""")

/** Only DAV transport. Do not inherit the comic client's cookies, interceptors or TLS overrides. */
class WebDavClient(
    settings: AppSettings,
    debug: Boolean,
    permitted: (String) -> Boolean = { NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(it) },
) {
    private val folder: HttpUrl
    private val auth: String
    val local: Boolean
    private val client: OkHttpClient

    init {
        val config = settings.webdav
        val url = config.firstOrNull()?.trim()?.toHttpUrlOrNull()
        if (config.size != 3 || url == null || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query != null || url.fragment != null) throw BackupProblem("请填写有效的 WebDAV 目录地址，账号和密码请分开输入")
        val host = url.host
        val localName = host == "localhost" || listOf(".local", ".lan", ".home.arpa").any(host::endsWith)
        val numeric = ':' in host || host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))
        val address = if (numeric) InetAddress.getByName(host) else null
        val privateIp = address != null && (address.isSiteLocalAddress || address.isLinkLocalAddress ||
            address.isLoopbackAddress || (address.address[0].toInt() and 0xfe == 0xfc && address.address.size == 16))
        local = localName || privateIp || !numeric && '.' !in host
        if (!url.isHttps) {
            if (!localName && (!privateIp || host == "10.0.2.2" && !debug)) {
                throw BackupProblem("公网 WebDAV 请使用 HTTPS，以保护账号和密码")
            }
            if (!permitted(host)) throw BackupProblem("系统禁止此地址使用 HTTP。请使用 HTTPS，或将 NAS 配置为 .local、.lan 或 .home.arpa 主机名")
        }
        folder = if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()
        auth = Credentials.basic(config[1], config[2], Charsets.UTF_8)
        val proxy = ProxySpecParser.parse(settings.proxy)
        client = OkHttpClient.Builder()
            .proxySelector(ReVeneraProxySelector(proxy))
            .proxyAuthenticator(ReVeneraProxyAuthenticator(proxy))
            .dns(OverrideDns(settings.enableDnsOverrides, settings.dnsOverrides))
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false)
            .callTimeout(10, TimeUnit.MINUTES)
            .build()
    }

    private fun url(file: RemoteFile) = folder.newBuilder().addPathSegment(file.name).build()

    private suspend fun <T> request(builder: Request.Builder, consume: (ResponseBody) -> T): T =
        exchange(builder) { consume(it.body) }

    private suspend fun <T> exchange(builder: Request.Builder, consume: (Response) -> T): T =
        withContext(Dispatchers.IO) {
            val call = client.newCall(builder.header("Authorization", auth).build())
            val signal = Job(coroutineContext.job)
            signal.invokeOnCompletion { if (it != null) call.cancel() }
            try {
                call.execute().use { response ->
                    if (response.code == 412) throw BackupProblem("远端文件已变化，请先下载核对")
                    if (!response.isSuccessful) throw BackupProblem("WebDAV 请求失败（HTTP ${response.code}）")
                    consume(response)
                }
            } finally {
                signal.complete()
                coroutineContext.ensureActive()
            }
        }

    private fun exchangeRequest(): Request.Builder {
        if (!folder.isHttps) throw BackupProblem("跨平台书库需要 HTTPS 连接")
        return Request.Builder().url(folder.newBuilder().addPathSegment("ReVenera.json").build())
    }

    internal suspend fun pullLibrary(): Pair<ByteArray, String> {
        val job = currentCoroutineContext().job
        return exchange(exchangeRequest()) { response ->
            val bytes = ByteArrayOutputStream()
            response.body.byteStream().transfer(bytes, TEXT_LIMIT, checkActive = job::ensureActive)
            bytes.toByteArray() to response.header("ETag").orEmpty().takeIf(::strongTag).orEmpty()
        }
    }

    private fun strongTag(value: String) = value.length in 2..512 && value.first() == '"' && value.last() == '"' &&
        value.drop(1).dropLast(1).all { it.code in 33..126 && it != '"' }

    internal fun libraryWrite(bytes: ByteArray, etag: String): Request.Builder {
        require(bytes.size <= TEXT_LIMIT && (etag.isEmpty() || strongTag(etag)))
        val builder = exchangeRequest()
        if (etag.isEmpty()) builder.header("If-None-Match", "*") else builder.header("If-Match", etag)
        return builder.put(bytes.toRequestBody("application/json".toMediaType()))
    }

    internal suspend fun pushLibrary(bytes: ByteArray, etag: String): String {
        return exchange(libraryWrite(bytes, etag)) {
            it.header("ETag").orEmpty().takeIf(::strongTag).orEmpty()
        }
    }

    internal suspend fun list(): List<RemoteFile> {
        val xml = """<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""
        val req = Request.Builder().url(folder).header("Depth", "1")
            .method("PROPFIND", xml.toRequestBody("application/xml; charset=utf-8".toMediaType()))
        return request(req) { body ->
            val bytes = ByteArrayOutputStream()
            body.byteStream().transfer(bytes, META_LIMIT)
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(bytes.toByteArray().inputStream(), null)
            val files = linkedSetOf<RemoteFile>()
            var response = false
            while (parser.nextToken() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.DOCDECL) throw BackupProblem("WebDAV 返回的目录含不支持的声明")
                if (parser.eventType == XmlPullParser.END_TAG && parser.depth == 2) response = false
                if (parser.eventType != XmlPullParser.START_TAG) continue
                if (parser.depth == 1 && parser.name != "multistatus") throw BackupProblem("服务器没有返回 WebDAV 目录")
                if (parser.depth == 2) response = parser.name == "response"
                if (!response || parser.depth != 3 || parser.name != "href") continue
                val href = folder.resolve(parser.nextText().trim()) ?: continue
                val match = backupName.matchEntire(href.pathSegments.last()) ?: continue
                val day = match.groupValues[1].toLongOrNull() ?: continue
                val version = match.groupValues[2].toIntOrNull() ?: continue
                val file = RemoteFile(day, version)
                // Only canonical children may be used. Never send credentials or DELETE to a returned URL.
                if (url(file) == href) files.add(file)
            }
            files.sortedWith(compareByDescending<RemoteFile> { it.version }.thenByDescending { it.day })
        }
    }

    internal suspend fun download(file: RemoteFile, dest: File) {
        val job = currentCoroutineContext().job
        request(Request.Builder().url(url(file))) { body ->
            dest.outputStream().use { body.byteStream().transfer(it, BACKUP_ZIP_LIMIT, checkActive = job::ensureActive) }
        }
    }

    internal suspend fun upload(version: Int, file: File): RemoteFile {
        val remote = RemoteFile(LocalDate.now(ZoneOffset.UTC).toEpochDay(), version)
        request(Request.Builder().url(url(remote)).header("If-None-Match", "*")
            .put(file.asRequestBody("application/zip".toMediaType()))) {}
        return remote
    }

    internal suspend fun prune(list: List<RemoteFile>, uploaded: RemoteFile) {
        val days = mutableSetOf(uploaded.day)
        for (file in list) {
            if (file.version >= uploaded.version || days.size < 10 && days.add(file.day)) continue
            request(Request.Builder().url(url(file)).delete()) {}
        }
    }
}
