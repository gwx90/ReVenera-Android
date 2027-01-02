package com.github.gwx90.revenera.core.jsengine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.github.gwx90.revenera.core.network.CloudflareException
import com.github.gwx90.revenera.core.network.HttpResponse
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import com.github.gwx90.revenera.core.rustbridge.mediaScopeKey
import com.github.gwx90.revenera.core.rustbridge.sourceLanguage
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttp

private const val LOG_TAG = "ReVeneraJS"

/** Ignore nested option objects without guessing from the contents of legitimate string headers. */
fun sourceHeaders(raw: Any?): MutableMap<String, String> {
    val headers = mutableMapOf<String, String>()
    (raw as? Map<*, *>)?.forEach { (name, value) ->
        if (name is String && (value is String || value is Number || value is Boolean)) headers[name] = value.toString()
    }
    return headers
}

interface JsUiBridge {
    fun showMessage(message: String?) {}
    suspend fun showDialog(title: String?, content: String?, actions: List<*>?): Any? = null
    fun launchUrl(url: String?) {}
    /** A nonzero id transfers onCancel to the UI until dismissal or detach. */
    fun showLoading(owner: QuickJsRuntime, onCancel: JsCallbackRef?): Long = 0L
    fun cancelLoading(id: Long) {}
    fun detach(owner: QuickJsRuntime) {}
    suspend fun showInputDialog(title: String?, validator: JsCallbackRef?, image: Any?): Any? = null
    suspend fun showSelectDialog(title: String?, options: List<*>?, initialIndex: Int?): Any? = null
}

object NoOpJsUiBridge : JsUiBridge

class JsMessageDispatcher(
    private val context: Context,
    private val httpClient: ReVeneraHttpClient,
    private val cookieJar: RoomCookieJar,
    workerPoolProvider: (() -> QuickJsWorkerPool)? = null,
    uiBridge: JsUiBridge = NoOpJsUiBridge,
    imageBridge: JsImageCanvasBridge = MemoryImageCanvasBridge,
    internal val configuredLanguage: suspend () -> String = { "system" },
) : AutoCloseable {
    @Volatile var uiBridge: JsUiBridge = uiBridge
    @Volatile var imageBridge: JsImageCanvasBridge = imageBridge
    private val ownsPool = workerPoolProvider == null
    private val pool = lazy { workerPoolProvider?.invoke() ?: QuickJsWorkerPool(context, this) }
    private val sharedHtml = HtmlDocumentStore()

    override fun close() {
        if (ownsPool && pool.isInitialized()) pool.value.close()
    }

    private val mounts = mutableMapOf<String, SourceMount>()
    private val sourceData = mutableMapOf<String, Map<String, Any?>>()
    private val settingDefaults = mutableMapOf<String, Map<String, Any?>>()
    private val dataDirectory = context.filesDir.resolve("comic_source")
    private val clipboard: ClipboardManager? = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val dataLock = Any()
    private val sourceKeyPattern = Regex("^[A-Za-z0-9_]+$")

    init {
        // Script hosts can run without AndroidX Startup. Cookie domain checks need OkHttp's PSL asset.
        OkHttp.initialize(context)
        check(!Files.isSymbolicLink(dataDirectory.toPath()) && (dataDirectory.isDirectory || dataDirectory.mkdirs()))
    }

    fun dispatchSync(encoded: String, owner: QuickJsRuntime? = null, allowLoading: Boolean = true): String =
        dispatchScoped(encoded, owner, allowLoading, null)

    internal fun dispatchScoped(
        encoded: String, owner: QuickJsRuntime?, active: Boolean, access: SourceAccess?,
        language: String = "system",
    ): String {
        return runCatching {
            val message = JsValueCodec.decode(encoded, owner) as? Map<*, *> ?: error("脚本桥接消息无效")
            var retained: JsCallbackRef? = null
            try {
                val loading = message["method"] == "UI" && message["function"] == "showLoading"
                if (!active) {
                    if (loading) return@runCatching "0"
                    // QuickJS retains the original invocation ID on a promise
                    // even if cancellation already released its Kotlin owner.
                    when (message["method"]) {
                        "save_data", "delete_data", "cookie" -> error("请求已取消")
                    }
                }
                val result = dispatchSyncMessage(message, owner, access, language)
                if (loading && result != 0L) {
                    retained = message["onCancel"] as? JsCallbackRef
                }
                JsValueCodec.encode(result)
            } finally {
                owner?.releaseOnOwner(message, retained)
            }
        }.getOrElse { JsValueCodec.plainJson(mapOf("__reveneraBridgeError" to (it.message ?: it.toString()))) }
    }

    suspend fun dispatchAsync(encoded: String, owner: QuickJsRuntime? = null): String {
        val message = JsValueCodec.decode(encoded, owner) as? Map<*, *> ?: emptyMap<String, Any?>()
        try {
            currentCoroutineContext().ensureActive()
            val value = dispatchAsyncMessage(message)
            try {
                return JsValueCodec.encode(value)
            } catch (failure: Throwable) {
                // Worker and UI callback results cannot transfer functions between VMs.
                JsValues.releaseAll(value)
                throw failure
            }
        } finally {
            if ("__reveneraCallback" in encoded) owner?.releaseCallbacks(message)
        }
    }

    fun registerSourceSettings(key: String, settings: Map<String, Any?>) {
        requireValidSourceKey(key)
        synchronized(dataLock) {
            if (settings.isEmpty()) settingDefaults.remove(key)
            else settingDefaults[key] = settings.mapValues { (_, spec) -> (spec as? Map<*, *>)?.get("default") }
        }
    }

    fun sourceData(key: String): Map<String, Any?> = synchronized(dataLock) { loadData(key).toMap() }

    fun registerSourceData(key: String, data: Map<String, Any?>) {
        synchronized(dataLock) {
            requireValidSourceKey(key)
            persistData(key, data.toMap())
            mounts[key]?.invalidate()
        }
    }

    // Called with the script, data and callback handles still owned by one VM.
    internal fun mount(next: SourceMount, prior: SourceMount?) = synchronized(dataLock) {
        check(mounts[next.key] === prior) { "漫画源已变更，请重试" }
        val data = loadData(next.key)
        if (data["account"] != null || data["settings"] != null || data["_localStorage"] != null) {
            next.invalidate()
        }
        mounts[next.key] = next
    }

    internal fun detach(runtime: QuickJsRuntime) = synchronized(dataLock) {
        mounts.entries.removeAll { (_, mount) ->
            (mount.runtime === runtime).also { if (it) mount.invalidate() }
        }
    }

    internal fun detach(mount: SourceMount, restore: SourceMount? = null) = synchronized(dataLock) {
        if (mounts[mount.key] === mount) {
            mount.invalidate()
            if (restore == null) mounts.remove(mount.key) else mounts[mount.key] = restore
        }
    }

    internal fun checkAccess(access: SourceAccess) = synchronized(dataLock) {
        check(!access.closed && access.isCurrent() && mounts[access.mount.key] === access.mount) { "漫画源已变更，请重试" }
    }

    internal fun begin(
        mount: SourceMount, action: String, webCookies: RoomCookieJar? = null, expectedSession: String? = null,
    ): SourceAccess = synchronized(dataLock) {
        val access = SourceAccess(mount)
        checkAccess(access)
        check(expectedSession == null || mount.media == expectedSession) { "漫画源会话已变更，请重试" }
        // A later login or logout supersedes an already running form.
        mount.revision = UUID.randomUUID().toString()
        SourceAccess(mount, action, cookies = SourceCookies(webCookies ?: cookieJar),
            automaticLogin = action == "login" && expectedSession != null)
    }

    internal fun finish(access: SourceAccess, accepted: Boolean) = synchronized(dataLock) {
        checkAccess(access)
        access.closed = true
        val plan = access.plan(accepted)
        if (!accepted) return@synchronized
        checkNotNull(plan) { "漫画源会话已变更，请重试" }
        val key = access.mount.key
        val data = loadData(key)
        val updated = access.snapshot(data, plan.clearSession)
        if (updated != data) persistData(key, updated)
        try {
            access.cookies?.publish()
        } catch (failure: Throwable) {
            if (updated != data) runCatching { persistData(key, data) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
        if (plan.rotateMedia && (plan.clearSession || updated != data)) {
            access.mount.invalidate(preserveBrowsing = access.automaticLogin && updated["settings"] == data["settings"])
        }
    }

    internal fun discard(access: SourceAccess) = synchronized(dataLock) { access.closed = true }

    private fun dispatchSyncMessage(
        message: Map<*, *>, owner: QuickJsRuntime?, access: SourceAccess?, language: String,
    ): Any? {
        return when (message["method"]?.toString()) {
            "convert" -> JsConvert.run(message)
            "UI" -> when (message["function"]) {
                "showLoading" -> uiBridge.showLoading(checkNotNull(owner), message["onCancel"] as? JsCallbackRef)
                "cancelLoading" -> uiBridge.cancelLoading((message["id"] as Number).toLong())
                else -> null
            }
            "html" -> htmlMessage(message, owner)
            "cookie" -> {
                if (access != null) checkAccess(access)
                cookieMessage(message, access?.cookies)
            }
            "load_data", "save_data", "delete_data", "load_setting", "isLogged" -> dataMessage(message, access)
            "uuid" -> nextUuid()
            "random" -> random(message)
            "log" -> {
                if (Log.isLoggable(LOG_TAG, Log.DEBUG)) {
                    Log.d(LOG_TAG, "[${message["level"]}] ${message["title"]}: ${message["content"]}")
                }
                null
            }
            "getLocale" -> sourceLanguage(language, Locale.getDefault().toLanguageTag()).locale
            "getPlatform" -> "android"
            "image" -> imageMessage(message, checkNotNull(owner?.imageFrame) { "图片操作仅可在 modifyImage 中使用" })
            else -> null
        }
    }

    private suspend fun dispatchAsyncMessage(message: Map<*, *>): Any? {
        return when (message["method"]?.toString()) {
            "http" -> http(message)
            "delay" -> {
                delay((message["time"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L)
                null
            }
            "compute" -> {
                val function = message["function"]?.toString() ?: error("函数必须是字符串")
                val args = (message["args"] as? List<*>)?.toList().orEmpty()
                pool.value.compute(function, args)
            }
            "setClipboard" -> {
                val text = message["text"]?.toString().orEmpty()
                clipboard?.setPrimaryClip(ClipData.newPlainText("ReVenera", text))
                null
            }
            "getClipboard" -> clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            "UI" -> uiMessage(message)
            else -> error("未知的异步脚本方法")
        }
    }

    private suspend fun http(message: Map<*, *>): Map<String, Any?> {
        val access = currentCoroutineContext()[SourceAccess]
        if (access != null) checkAccess(access)
        val headers = sourceHeaders(message["headers"])
        val method = message["http_method"]?.toString()?.uppercase() ?: "GET"
        val rawData = message["data"]
        val rawExtra = message["extra"] as? Map<*, *>
        // init.js historically forwards GET/DELETE extra options in the data slot.
        val extra = rawExtra ?: if (method == "GET" || method == "DELETE") rawData as? Map<*, *> else null
        val data = if (rawExtra == null && (method == "GET" || method == "DELETE") && rawData is Map<*, *>) null else rawData
        val body = when (data) {
            is ByteArray -> data
            is String -> data.toByteArray(Charsets.UTF_8)
            null -> null
            else -> JsValueCodec.plainJson(data).toByteArray(Charsets.UTF_8)
        }
        val cacheValue = extra?.entries?.firstOrNull { it.key.toString().equals("cache-time", true) }?.value
            ?.toString()?.trim()?.lowercase()
        val cacheTime = when (cacheValue) {
            null, "" -> null
            "no", "none" -> 0L
            "long" -> 6L * 60L * 60L
            else -> cacheValue.toLongOrNull()?.coerceAtLeast(0L)
        }
        val followRedirects = extra?.entries?.firstOrNull {
            it.key.toString().equals("followRedirects", true) || it.key.toString().equals("follow-redirects", true)
        }?.value as? Boolean ?: true
        return runCatching {
            httpClient.request(
                method = method,
                url = message["url"]?.toString() ?: error("请提供请求地址"),
                headers = headers,
                body = body,
                cacheTimeSeconds = cacheTime,
                followRedirects = followRedirects,
                pendingCookies = access?.cookies,
                sourceScope = access?.mount?.let {
                    mediaScopeKey(it.key, it.script, it.media)
                },
            ).toJsResponse(message["bytes"] == true)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            mapOf(
                "status" to 0,
                "headers" to emptyMap<String, String>(),
                "body" to if (message["bytes"] == true) ByteArray(0) else "",
                // SearchViewModel uses this JS protocol marker for a single-source retry.
                "error" to if (error is CloudflareException) "CloudflareException: ${error.url}"
                    else (error.message ?: "网络请求失败"),
            )
        }
    }

    private fun HttpResponse.toJsResponse(bytes: Boolean): Map<String, Any?> = mapOf(
        "status" to statusCode,
        "headers" to headers.mapValues { it.value.joinToString(",") },
        "body" to if (bytes) bodyBytes else bodyBytes.toString(Charsets.UTF_8),
        "error" to null,
        "url" to finalUrl,
    )

    private fun htmlMessage(message: Map<*, *>, owner: QuickJsRuntime?): Any? {
        val html = owner?.html ?: sharedHtml
        val function = message["function"]?.toString().orEmpty()
        if (function == "parse") {
            html.parse((message["key"] as Number).toLong(), message["data"]?.toString().orEmpty())
            return null
        }
        if (function == "dispose") {
            html.dispose((message["key"] as Number).toLong())
            return null
        }
        return html.call(function, message)
    }

    private fun cookieMessage(message: Map<*, *>, pending: SourceCookies?): Any? {
        val url = message["url"]?.toString()?.toHttpUrl() ?: return null
        val jar = pending ?: cookieJar
        return when (message["function"]?.toString()) {
            "set" -> {
                val cookies = (message["cookies"] as? List<*>)?.mapNotNull { item ->
                    val map = item as? Map<*, *> ?: return@mapNotNull null
                    val builder = okhttp3.Cookie.Builder().name(map["name"].toString()).value(map["value"].toString())
                    val domain = map["domain"]?.toString()
                    val host = url.host
                    if (!domain.isNullOrBlank()) {
                        val normalized = domain.removePrefix(".").lowercase()
                        require(host == normalized || host.endsWith(".$normalized")) { "Cookie 域名与当前站点不符" }
                    }
                    if (domain.isNullOrBlank()) builder.hostOnlyDomain(host)
                    else if (domain.startsWith('.')) builder.domain(domain.removePrefix("."))
                    else builder.hostOnlyDomain(domain)
                    builder.path(map["path"]?.toString() ?: "/")
                    (map["expires"] as? Number)?.toLong()?.let { builder.expiresAt(it) }
                    if (map["secure"] == true) builder.secure()
                    if (map["httpOnly"] == true) builder.httpOnly()
                    builder.build()
                }.orEmpty()
                jar.saveFromResponse(url, cookies)
                null
            }
            "get" -> jar.loadForRequest(url).map { cookie ->
                mapOf(
                    "name" to cookie.name,
                    "value" to cookie.value,
                    "domain" to cookie.domain,
                    "path" to cookie.path,
                    "expires" to cookie.expiresAt.takeIf { cookie.persistent },
                    "max-age" to null,
                    "secure" to cookie.secure,
                    "httpOnly" to cookie.httpOnly,
                    "session" to !cookie.persistent,
                )
            }
            "delete" -> {
                if (pending != null) pending.clear(url) else cookieJar.deleteCookies(url)
                null
            }
            else -> null
        }
    }

    // The reference API returns a version-1 UUID. Use a random multicast node,
    // never a device MAC address, and advance the clock within one millisecond.
    private val lastTick = AtomicLong()
    private val clockAndNode = UUID.randomUUID().leastSignificantBits or 0x0000010000000000L

    private fun nextUuid(): String {
        val now = System.currentTimeMillis() * 10_000L + 0x01b21dd213814000L
        val time = lastTick.updateAndGet { maxOf(it + 1, now) }
        val high = (time shl 32) or ((time ushr 16) and 0xffff0000L) or
            ((time ushr 48) and 0xfffL) or 0x1000L
        return UUID(high, clockAndNode).toString()
    }

    private fun random(message: Map<*, *>): Any {
        val min = (message["min"] as? Number)?.toDouble() ?: 0.0
        val max = (message["max"] as? Number)?.toDouble() ?: 1.0
        val result = min + Math.random() * (max - min)
        return if (message["type"] == "double") result else result.toInt()
    }

    private fun loadData(key: String): Map<String, Any?> = synchronized(dataLock) {
        requireValidSourceKey(key)
        sourceData.getOrPut(key) {
            val file = dataDirectory.resolve("$key.data")
            check(!Files.isSymbolicLink(file.toPath()))
            if (!file.isFile) emptyMap()
            else (JsValueCodec.decode(file.readText()) as? Map<*, *>)
                ?.mapKeys { it.key.toString() }
                ?: error("漫画源数据文件无效")
        }
    }

    // Hold dataLock across read, replace and publication so all four workers
    // observe the last successful write even if serialization or I/O fails.
    private fun persistData(key: String, data: Map<String, Any?>) {
        writeSourceFile(dataDirectory.resolve("$key.data"), JsValueCodec.encode(data))
        sourceData[key] = data
    }

    private fun dataMessage(message: Map<*, *>, access: SourceAccess?): Any? = synchronized(dataLock) {
        val key = message["key"].toString()
        if (access != null) {
            checkAccess(access)
            check(access.mount.key == key) { "漫画源标识不匹配" }
        }
        val data = loadData(key)
        val staged = access?.takeIf { it.staged }
        val visible = staged?.snapshot(data) ?: data
        val field = message["data_key"].toString()
        check(field != SourceAccess.SESSION_FIELDS) { "漫画源数据键无效" }
        when (message["method"]) {
            "load_data" -> visible[field]
            "load_setting" -> {
                val setting = message["setting_key"].toString()
                (visible["settings"] as? Map<*, *>)?.get(setting)
                    ?: settingDefaults[key]?.get(setting)
                    ?: error("找不到设置项：$setting")
            }
            "isLogged" -> visible["account"] != null
            else -> {
                val remove = message["method"] == "delete_data"
                check(remove || field != "setting") { "不能直接写入漫画源设置" }
                // Never keep VM handles in a draft after this message is released.
                if (!remove) message["data"].forEachCallback { error("不能保存脚本回调") }
                if (staged != null) {
                    staged.change(field, message["data"], remove)
                } else {
                    val mount = mounts[key] ?: SourceMount(key)
                    val write = SourceAccess(mount)
                    write.change(field, message["data"], remove)
                    val plan = checkNotNull(write.plan(true))
                    val updated = write.snapshot(data)
                    if (updated != data) {
                        persistData(key, updated)
                        if (plan.rotateMedia) {
                            mount.invalidate()
                            access?.adoptMediaChange()
                        }
                    }
                }
                null
            }
        }
    }

    private fun requireValidSourceKey(key: String) {
        require(sourceKeyPattern.matches(key)) { "漫画源标识无效" }
    }

    private fun imageMessage(message: Map<*, *>, imageBridge: ImageFrame): Any? {
        val function = message["function"]?.toString().orEmpty()
        val key = (message["key"] as? Number)?.toLong() ?: 0L
        return when (function) {
            "copyRange" -> imageBridge.copyRange(key, (message["x"] as Number).toInt(), (message["y"] as Number).toInt(), (message["width"] as Number).toInt(), (message["height"] as Number).toInt())
            "copyAndRotate90" -> imageBridge.copyAndRotate90(key)
            "fillImageAt" -> imageBridge.fillImageAt(key, (message["x"] as Number).toInt(), (message["y"] as Number).toInt(), (message["image"] as Number).toLong())
            "fillImageRangeAt" -> imageBridge.fillImageRangeAt(key, (message["x"] as Number).toInt(), (message["y"] as Number).toInt(), (message["image"] as Number).toLong(), (message["srcX"] as Number).toInt(), (message["srcY"] as Number).toInt(), (message["width"] as Number).toInt(), (message["height"] as Number).toInt())
            "getWidth" -> imageBridge.width(key)
            "getHeight" -> imageBridge.height(key)
            "emptyImage" -> imageBridge.empty((message["width"] as Number).toInt(), (message["height"] as Number).toInt())
            else -> null
        }
    }

    private suspend fun uiMessage(message: Map<*, *>): Any? {
        return when (message["function"]?.toString()) {
            "showMessage" -> uiBridge.showMessage(message["message"]?.toString())
            "showDialog" -> uiBridge.showDialog(message["title"]?.toString(), message["content"]?.toString(), message["actions"] as? List<*>)
            "launchUrl" -> uiBridge.launchUrl(message["url"]?.toString())
            "showInputDialog" -> uiBridge.showInputDialog(message["title"]?.toString(), message["validator"] as? JsCallbackRef, message["image"])
            "showSelectDialog" -> uiBridge.showSelectDialog(message["title"]?.toString(), message["options"] as? List<*>, (message["initialIndex"] as? Number)?.toInt())
            else -> null
        }
    }
}
