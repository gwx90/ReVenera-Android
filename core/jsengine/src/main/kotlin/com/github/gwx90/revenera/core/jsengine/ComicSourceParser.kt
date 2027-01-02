package com.github.gwx90.revenera.core.jsengine

import android.content.Context
import com.github.gwx90.revenera.core.network.RoomCookieJar
import com.github.gwx90.revenera.core.rustbridge.SourceCatalogException
import com.github.gwx90.revenera.core.rustbridge.sourceCapabilities
import com.github.gwx90.revenera.core.rustbridge.sourceCatalog
import com.github.gwx90.revenera.core.rustbridge.sourceErrorCode
import com.github.gwx90.revenera.core.rustbridge.sourceLanguage
import com.github.gwx90.revenera.core.rustbridge.sourceInstall
import com.github.gwx90.revenera.core.rustbridge.sourceNewer
import com.github.gwx90.revenera.core.rustbridge.sourceRelogin
import com.github.gwx90.revenera.core.rustbridge.sourceWebAllowed
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.file.Files
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8

/** A catalog item shared by the built-in and user-provided source catalogs. */
data class SourceCatalogEntry(
    val name: String,
    val key: String,
    val version: String,
    val fileName: String,
    val url: String = "",
)

class ComicSourceParseException(message: String) : IllegalArgumentException(message)

/** Parsed source metadata backed by a live ComicSource instance in QuickJS-NG. */
class ComicSource internal constructor(
    val name: String,
    override val key: String,
    val version: String,
    val minAppVersion: String,
    val url: String,
    val filePath: File,
    val metadata: Map<String, Any?>,
    private val runtime: QuickJsRuntime,
    internal val sourceText: String,
) : SourceHost {
    // Locally edited and reinstalled scripts can keep the same key and version.
    val scriptDigest = sourceText.encodeUtf8().sha256().hex()
    internal val mount = SourceMount(key, scriptDigest, runtime)
    val mediaSession: String get() = mount.media

    /** A cursor belongs to one installation and account, even for same-version source edits. */
    val browseRevision: String get() = mount.browsing

    /** Translate labels only. Protocol keys and script arguments keep their original values. */
    fun translate(text: String, language: String = "system"): String = labels(language)(text)

    /** Look up the locale once for a page of tags. Never change the source keys. */
    fun labels(language: String): (String) -> String {
        val translations = metadata["translation"] as? Map<*, *> ?: return { it }
        val tables = sourceLanguage(language, Locale.getDefault().toLanguageTag()).keys
            .mapNotNull { translations[it] as? Map<*, *> }
        return { text ->
            tables.firstNotNullOfOrNull { (it[text] as? String)?.takeIf(String::isNotBlank) } ?: text
        }
    }

    suspend fun configuredLanguage(): String = runtime.dispatcherBridge.configuredLanguage()

    val capabilities: Map<String, Boolean>
        get() = (metadata["capabilities"] as? Map<*, *>)
            ?.mapKeys { it.key.toString() }
            ?.mapValues { it.value == true }
            .orEmpty()

    override suspend fun sourceRequest(operation: String, args: List<Any?>): Any? = try {
        invokeSourceData(operation, args)
    } catch (error: JavaScriptRuntimeException) {
        val code = when (sourceErrorCode(error.message.orEmpty())) {
            "login_required", "login_expired" -> SourceError.LOGIN_REQUIRED
            "unsupported" -> SourceError.UNSUPPORTED
            else -> SourceError.SOURCE_ERROR
        }
        throw SourceRequestException(code)
    }

    /** Android's search UI needs the original JS exception to handle a Cloudflare challenge. */
    suspend fun invokeSourceData(operation: String, args: List<Any?>): Any? {
        checkSourceRequest(operation, args)
        return when (operation) {
            "isLogged" -> isLogged()
            "account.logout" -> {
                logout()
                null
            }
            "account.login" -> {
                if (capabilities["account.login"] != true) throw SourceRequestException(SourceError.UNSUPPORTED)
                val result = login(args[0] as String, args[1] as String)
                try { result != false } finally { JsValues.releaseAll(result) }
            }
            else -> {
                val result = invokePath(operation.split('.'), args, retryLogin = true, requireFunction = true)
                try { result.sourceData() } finally { JsValues.releaseAll(result) }
            }
        }
    }

    suspend fun invoke(functionPath: String, args: List<Any?> = emptyList()): Any? =
        invokeWithRelogin(functionPath, args, retryLogin = true)

    suspend fun invoke(functionPath: List<Any>, args: List<Any?> = emptyList()): Any? {
        require(functionPath.all { it is String || it is Int }) { "漫画源函数路径无效" }
        return invokePath(functionPath.map { it.toString() }, args, true)
    }

    private suspend fun invokeWithRelogin(
        functionPath: String,
        args: List<Any?>,
        retryLogin: Boolean,
    ): Any? = invokePath(
        functionPath.replace(Regex("""\[(\d+)]"""), ".$1").split('.'),
        args,
        retryLogin,
    )

    private suspend fun invokePath(
        path: List<String>, args: List<Any?>, retryLogin: Boolean, requireFunction: Boolean = false,
    ): Any? {
        require(path.isNotEmpty() && path.all {
            it.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*|[0-9]+")) &&
                it !in setOf("__proto__", "prototype", "constructor")
        }) { "漫画源函数路径无效" }
        val access = currentCoroutineContext()[SourceAccess] ?: SourceAccess(mount)
        val session = mediaSession
        val browsing = browseRevision
        return try {
            withContext(access) {
                runtime.call(
                    """
                    (...args) => {
                        let receiver, value = ComicSource.sources[${JsValueCodec.encode(key)}];
                        for (const field of ${JsValueCodec.encode(path)}) {
                            receiver = value;
                            value = value?.[field];
                        }
                        if ($requireFunction && typeof value !== 'function') throw Error('Unsupported source operation');
                        return typeof value === 'function' ? value.apply(receiver, args) : value;
                    }
                    """.trimIndent(),
                    args,
                )
            }.also { result ->
                try {
                    runtime.dispatcherBridge.checkAccess(access)
                } catch (error: Throwable) {
                    JsValues.releaseAll(result)
                    throw error
                }
            }
        } catch (error: JavaScriptRuntimeException) {
            if (sourceErrorCode(error.message.orEmpty()) != "login_expired" ||
                session != mediaSession || access.staged || path.first() in setOf("loadData", "saveData", "deleteData", "account")
            ) throw error
            if (sourceRelogin(path.first(), true, capabilities["account.login"] == true, !retryLogin) && reLogin(session)) {
                if (browsing != browseRevision) throw error
                return invokePath(path, args, false, requireFunction)
            }
            if (session == mediaSession && isLoggedWithoutRetry()) {
                changeAccount("expired", expectedSession = session) { null }
            }
            throw error
        }
    }

    suspend fun loadData(dataKey: String): Any? = invoke("loadData", listOf(dataKey))

    suspend fun saveData(dataKey: String, data: Any?): Any? = invoke("saveData", listOf(dataKey, data))

    suspend fun deleteData(dataKey: String): Any? = invoke("deleteData", listOf(dataKey))

    suspend fun loadSetting(settingKey: String): Any? = invoke("loadSetting", listOf(settingKey))

    suspend fun login(account: String, password: String): Any? {
        if (capabilities["account.login"] != true) return false
        val credentials = listOf(account, password)
        return changeAccount("login", credentials) { invoke("account.login", credentials) }
    }

    /** Credentials never enter the Rust decision. Keep the script hooks for
     * compatibility, but publish their data only after a successful callback. */
    private suspend fun changeAccount(
        action: String, credentials: List<String>? = null,
        webCookies: RoomCookieJar? = null, expectedSession: String? = null,
        run: suspend () -> Any?,
    ): Any? {
        val store = runtime.dispatcherBridge
        val draft = store.begin(mount, action, webCookies, expectedSession)
        var result: Any? = null
        try {
            withContext(Dispatchers.IO + draft) {
                result = run()
                currentCoroutineContext().ensureActive()
                val accepted = result != false
                val plan = draft.plan(accepted)
                if (accepted) {
                    when (checkNotNull(plan) { "漫画源会话已变更，请重试" }.account) {
                        "delete" -> JsValues.releaseAll(deleteData("account"))
                        "marker" -> JsValues.releaseAll(saveData("account", "ok"))
                        "credentials" -> JsValues.releaseAll(saveData("account", checkNotNull(credentials)))
                    }
                }
                currentCoroutineContext().ensureActive()
                store.finish(draft, accepted)
            }
            return result
        } catch (failure: Throwable) {
            JsValues.releaseAll(result)
            throw failure
        } finally {
            store.discard(draft)
        }
    }

    suspend fun logout() {
        val store = runtime.dispatcherBridge
        val draft = store.begin(mount, "logout")
        try {
            withContext(draft) { JsValues.releaseAll(invoke("account.logout")) }
        } catch (_: JavaScriptRuntimeException) {
            // Remote sign-out is best effort.
        } finally {
            try {
                withContext(Dispatchers.IO + NonCancellable + draft) {
                    JsValues.releaseAll(deleteData("account"))
                    store.finish(draft, true)
                }
            } finally {
                store.discard(draft)
            }
        }
    }

    private suspend fun booleanResult(path: String, args: List<Any?> = emptyList()): Boolean? {
        val result = invoke(path, args)
        if (result is Boolean) return result
        JsValues.releaseAll(result)
        return null
    }

    fun acceptsWebPage(url: String, captured: String? = null): Boolean {
        val account = metadata["account"] as? Map<*, *> ?: return false
        val login = account["loginWithWebview"] as? Map<*, *> ?: return false
        val start = login["url"] as? String ?: return false
        return sourceWebAllowed(start, url, captured)
    }

    suspend fun checkWebViewLoginStatus(url: String, title: String): Boolean? =
        if (acceptsWebPage(url)) booleanResult("account.loginWithWebview.checkStatus", listOf(url, title)) else false

    suspend fun onWebViewLoginSuccess(
        storage: Map<String, String>? = null, url: String? = null, cookieHeader: String? = null,
        cookieJar: RoomCookieJar? = null,
    ): Any? {
        if (capabilities["account.loginWithWebview"] != true || (url != null && !acceptsWebPage(url))) return false
        return changeAccount("web", webCookies = cookieJar) {
            if (url != null && !cookieHeader.isNullOrBlank()) {
                checkNotNull(currentCoroutineContext()[SourceAccess]?.cookies).capture(url, cookieHeader)
            }
            if (storage != null) JsValues.releaseAll(saveData("_localStorage", storage))
            invoke("account.loginWithWebview.onLoginSuccess")
        }
    }

    suspend fun validateCookies(cookies: List<String>): Boolean =
        changeAccount("cookies") {
            booleanResult("account.loginWithCookies.validate", listOf(cookies)) == true
        } == true

    private suspend fun isLoggedWithoutRetry(): Boolean {
        val result = invokeWithRelogin("loadData", listOf("account"), retryLogin = false)
        try {
            return result != null
        } finally {
            JsValues.releaseAll(result)
        }
    }

    suspend fun isLogged(): Boolean = booleanResult("isLogged") == true

    private suspend fun reLogin(session: String): Boolean {
        if (capabilities["account.login"] != true) return false
        val account = loadData("account")
        if (account !is List<*> || account.size != 2 || account.any { it !is String }) {
            JsValues.releaseAll(account)
            return false
        }
        return try {
            val credentials = listOf(account[0] as String, account[1] as String)
            val result = changeAccount("login", credentials, expectedSession = session) {
                invoke("account.login", credentials)
            }
            runtime.releaseCallbacks(result)
            result != false
        } catch (_: JavaScriptRuntimeException) {
            false
        }
    }
}

@Singleton
class ComicSourceParser @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val runtime: QuickJsRuntime,
) {
    private val parseMutex = Mutex()
    private val sourceClassPattern = Regex(
        "(?m)^\\s*class\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s+extends\\s+ComicSource\\b",
    )
    private val scriptName = Regex("""[A-Za-z0-9_.-]+(?:\(\d+\))?\.js""")

    suspend fun createAndParse(
        js: String,
        fileName: String,
        entry: SourceCatalogEntry? = null,
        installed: Map<String, ComicSource> = emptyMap(),
    ): ComicSource = parseMutex.withLock {
        val directory = sourceDirectory()
        val normalizedName = if (fileName.endsWith(".js")) fileName else "$fileName.js"
        val stem = normalizedName.removeSuffix(".js").replace(Regex("""\(\d+\)$"""), "")
        require(scriptName.matches(normalizedName)) { "漫画源文件名无效" }
        var destination = directory.resolve(normalizedName)
        var index = 0
        while (destination.exists() || Files.isSymbolicLink(destination.toPath())) {
            destination = directory.resolve("$stem(${index++}).js")
        }
        parseLocked(js, destination, null, entry, installed)
    }

    internal fun isSourceFile(file: File): Boolean =
        scriptName.matches(file.name) && file.parentFile?.canonicalFile == sourceDirectory().canonicalFile &&
            !Files.isSymbolicLink(file.toPath()) && (!file.exists() || file.isFile)

    suspend fun parse(
        js: String,
        filePath: File,
        replacing: ComicSource? = null,
        entry: SourceCatalogEntry? = null,
    ): ComicSource = parseMutex.withLock {
        require(isSourceFile(filePath)) { "漫画源路径无效" }
        require(replacing == null || replacing.filePath.canonicalFile == filePath.canonicalFile) { "待替换的漫画源路径不一致" }
        parseLocked(js, filePath, replacing, entry)
    }

    suspend fun parseCatalog(jsonText: String): List<SourceCatalogEntry> = parseCatalog(jsonText, null)

    suspend fun parseCatalog(jsonText: String, baseUrl: String?): List<SourceCatalogEntry> =
        try {
            sourceCatalog(jsonText, baseUrl, true).map {
                SourceCatalogEntry(it.name, it.key, it.version, it.fileName, it.url)
            }
        } catch (error: SourceCatalogException) {
            throw ComicSourceParseException(when (error) {
                is SourceCatalogException.InvalidOrigin -> "漫画源目录地址无效"
                is SourceCatalogException.DuplicateKey -> "漫画源标识重复"
                else -> "无法解析漫画源目录，请检查文件格式"
            })
        }

    suspend fun evaluateDebugJs(script: String): Any? = runtime.eval(script, "<debug-js>")

    fun sourceDirectory(): File = context.filesDir.resolve("comic_source").also {
        check(!Files.isSymbolicLink(it.toPath()) && (it.isDirectory || it.mkdirs())) { "无法打开漫画源目录" }
    }

    private suspend fun parseLocked(
        sourceText: String,
        destination: File,
        previousSource: ComicSource?,
        entry: SourceCatalogEntry?,
        installed: Map<String, ComicSource> = emptyMap(),
    ): ComicSource {
        var replacing = previousSource
        val normalized = sourceText.replace("\r\n", "\n")
        val className = sourceClassPattern.find(normalized)?.groupValues?.get(1)
            ?: throw ComicSourceParseException("未找到有效的漫画源脚本")
        val metadata = linkedMapOf<String, Any?>()
        var mounting: SourceAccess? = null
        var committed = false
        try {
            // Keep the script in its own non-strict scope, just as in the Dart loader.
            val header = runtime.eval(
                """
                (() => {
                    $normalized
                    this['temp'] = new $className()
                }).call();
                (() => {
                    const source = this['temp'];
                    const {name, key, version, minAppVersion, url} = source;
                    return {name, key, version, minAppVersion, url,
                        hadExisting: Object.prototype.hasOwnProperty.call(ComicSource.sources, key)};
                })()
                """.trimIndent(),
                destination.name,
            ) as? Map<*, *> ?: throw ComicSourceParseException("漫画源基本信息无效")
            metadata.putAll(header.mapKeys { it.key.toString() })
            fun required(field: String) = (metadata[field] as? String)?.takeIf { it.isNotBlank() }
                ?: throw ComicSourceParseException("漫画源缺少必填字段：$field")
            val name = required("name")
            val key = required("key")
            val version = required("version")
            val minimum = metadata["minAppVersion"] as? String ?: ""
            val url = metadata["url"] as? String ?: ""
            // A script can disappear from the JS registry while the manager
            // still owns it. Repair that file in place under the manager lock.
            val missing = installed[key]?.takeIf { metadata["hadExisting"] != true }
            if (missing != null) {
                check(isSourceFile(missing.filePath) && missing.filePath.isFile &&
                    missing.filePath.readText() == missing.sourceText
                ) { "更新期间漫画源文件已变更，请重新加载" }
                replacing = missing
            }
            val filePath = missing?.filePath ?: destination
            when (sourceInstall(key, version, minimum, replacing?.key, replacing?.version, entry?.key, entry?.version)) {
                null -> Unit
                "wrong_source" -> throw ComicSourceParseException("漫画源标识无效或不匹配：$key")
                "app_version" -> throw ComicSourceParseException("请将应用升级到 $minimum 或更高版本")
                else -> throw ComicSourceParseException("漫画源版本无效或低于要求：$version")
            }
            if (metadata["hadExisting"] == true && replacing == null) {
                throw ComicSourceParseException("已安装相同标识的漫画源：$key")
            }

            val literal = JsValueCodec.encode(key)
            metadata["settings"] = runtime.eval(
                "this.temp.settings ?? {}",
                "<source-settings:$key>",
            )
            val source = ComicSource(name, key, version, minimum, url, filePath, metadata, runtime, sourceText)
            runtime.dispatcherBridge.mount(source.mount, replacing?.mount)
            val draft = runtime.dispatcherBridge.begin(source.mount, "init")
            mounting = draft
            runtime.registerSourceSettings(key, metadata.settings())
            val features = withContext(draft) {
                runtime.eval(
                    """
                    (async () => {
                        const source = this.temp;
                        this.__revenera_previous = ComicSource.sources[$literal];
                        ComicSource.sources[$literal] = source;
                        delete this.temp;
                        if (typeof source.init === 'function') await source.init();
                    })()
                    """.trimIndent(),
                    "<source-init:$key>",
                )
                runtime.eval(
                    """
                    (() => {
                        const source = ComicSource.sources[$literal];
                        const capabilities = {init: typeof source.init === 'function', settings: source.settings != null};
                        const result = {capabilities, methods: __reveneraMethods(source)};
                        for (const field of ['explore','category','categoryComics','search','favorites',
                            'comic','account','translation','link','idMatch']) {
                            const value = field === 'link' || field === 'idMatch'
                                ? source.comic?.[field] ?? source[field] : source[field];
                            capabilities[field] = value != null;
                            // The bridge binds nested methods to their original receivers.
                            result[field] = typeof value === 'function' ? value.bind(source) : value;
                        }
                        capabilities['comic.idMatch'] = capabilities.idMatch;
                        return result;
                    })()
                    """.trimIndent(),
                    "<source-features:$key>",
                ) as? Map<*, *> ?: throw ComicSourceParseException("漫画源功能配置无效")
            }
            metadata.putAll(features.mapKeys { it.key.toString() })
            // Keep the public metadata aliases while advertising only callable loaders.
            val methods = (metadata.remove("methods") as? List<*>).orEmpty().filterIsInstance<String>()
            val multi = (metadata["favorites"] as? Map<*, *>)?.get("multiFolder") == true
            val callable = sourceCapabilities(methods, multi).toSet()
            metadata["capabilities"] = source.capabilities + callable.associateWith { true } + mapOf(
                "search" to ("search" in callable || "searchNext" in callable),
                "categoryComics" to ("category" in callable),
                "account.login" to ("login" in callable),
                "account.loginWithCookies" to ("cookies" in callable),
                "account.loginWithWebview" to ("web" in callable),
                "link" to ("link" in callable),
                "comic.link" to ("link" in callable),
            )
            require(isSourceFile(filePath)) { "漫画源路径无效" }
            val previous = if (filePath.isFile) filePath.readText() else null
            if (previous != sourceText) writeAtomically(filePath, sourceText)
            try {
                runtime.dispatcherBridge.finish(draft, true)
            } catch (failure: Throwable) {
                runCatching {
                    if (previous == null) Files.deleteIfExists(filePath.toPath()) else writeAtomically(filePath, previous)
                }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            committed = true
            return source
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                mounting?.let { draft ->
                    val key = draft.mount.key
                    runtime.dispatcherBridge.discard(draft)
                    runtime.dispatcherBridge.detach(draft.mount, replacing?.mount)
                    runtime.registerSourceSettings(key, replacing?.metadata?.settings().orEmpty())
                    val target = "ComicSource.sources[${JsValueCodec.encode(key)}]"
                    val restore = if (metadata["hadExisting"] == true) "$target = this.__revenera_previous"
                        else "delete $target"
                    runCatching {
                        runtime.eval("if ('__revenera_previous' in this) { $restore; } void 0")
                    }.exceptionOrNull()?.let(error::addSuppressed)
                }
                runtime.releaseCallbacks(metadata)
            }
            throw error
        } finally {
            withContext(NonCancellable) {
                runCatching { runtime.eval("delete this.temp; delete this.__revenera_previous", "<source-cleanup>") }
                if (committed) replacing?.let { runtime.releaseCallbacks(it.metadata) }
            }
        }
    }

    private fun Map<String, Any?>.settings(): Map<String, Any?> =
        (get("settings") as? Map<*, *>)?.mapKeys { it.key.toString() }.orEmpty()

    internal fun writeAtomically(destination: File, text: String) {
        require(isSourceFile(destination)) { "漫画源路径无效" }
        writeSourceFile(destination, text)
    }

    companion object {
        internal const val OFFICIAL = "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json"
        internal const val COMMUNITY = "https://raw.githubusercontent.com/Souitou-iop/venerax-configs-enhanced/main/index.json"
        const val DEFAULT_APP_VERSION = "1.6.5"

        /** Return true when [newer] is strictly newer than [older]. */
        fun compareSemVer(newer: String, older: String): Boolean = sourceNewer(newer, older)
    }
}
