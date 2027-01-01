package com.github.gwx90.revenera.core.jsengine

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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

    /** Translate labels only. Protocol keys and script arguments keep their original values. */
    fun translate(text: String, language: String = "system"): String {
        val translations = metadata["translation"] as? Map<*, *> ?: return text
        val locale = if (language == "system" || language.isBlank()) Locale.getDefault()
            else Locale.forLanguageTag(language.replace('_', '-'))
        val code = locale.language
        val variant = when {
            code != "zh" -> if (locale.country.isEmpty()) code else "${code}_${locale.country}"
            locale.script == "Hant" || (locale.script != "Hans" && locale.country in setOf("HK", "TW", "MO")) -> "zh_TW"
            else -> "zh_CN"
        }
        fun lookup(key: String) = ((translations[key] as? Map<*, *>)?.get(text) as? String)?.takeIf { it.isNotBlank() }
        return lookup(variant) ?: lookup(code) ?: text
    }

    val capabilities: Map<String, Boolean>
        get() = (metadata["capabilities"] as? Map<*, *>)
            ?.mapKeys { it.key.toString() }
            ?.mapValues { it.value == true }
            .orEmpty()

    override suspend fun sourceRequest(operation: String, args: List<Any?>): Any? = try {
        invokeSourceData(operation, args)
    } catch (error: JavaScriptRuntimeException) {
        val text = error.message.orEmpty()
        val code = when {
            text.contains("Login required", true) || text.contains("Login expired", true) -> SourceError.LOGIN_REQUIRED
            text.contains("Unsupported source operation") -> SourceError.UNSUPPORTED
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

    // The richer Android API below still supports callbacks. Portable calls expose only data.
    private fun Any?.sourceData(): Any? = when (this) {
        is JsCallbackRef, is ByteArray -> null
        is List<*> -> map { it.sourceData() }
        is Map<*, *> -> buildMap {
            for ((field, member) in this@sourceData) {
                if (member !is JsCallbackRef && member !is ByteArray) put(field, member.sourceData())
            }
        }
        else -> this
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
        return try {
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
        } catch (error: JavaScriptRuntimeException) {
            if (!retryLogin || path.first() in setOf("account", "loadData", "saveData", "deleteData") ||
                !error.message.orEmpty().contains("Login expired", ignoreCase = true) || !reLogin()
            ) throw error
            invokePath(path, args, false, requireFunction)
        }
    }

    suspend fun loadData(dataKey: String): Any? = invoke("loadData", listOf(dataKey))

    suspend fun saveData(dataKey: String, data: Any?): Any? = invoke("saveData", listOf(dataKey, data))

    suspend fun deleteData(dataKey: String): Any? = invoke("deleteData", listOf(dataKey))

    suspend fun loadSetting(settingKey: String): Any? = invoke("loadSetting", listOf(settingKey))

    suspend fun login(account: String, password: String): Any? {
        if (capabilities["account.login"] != true) return false
        val credentials = listOf(account, password)
        return updateAccount(invoke("account.login", credentials), credentials)
    }

    private suspend fun updateAccount(result: Any?, data: Any?): Any? {
        try {
            if (data == null) JsValues.releaseAll(deleteData("account"))
            else if (result != false) JsValues.releaseAll(saveData("account", data))
            return result
        } catch (failure: Throwable) {
            JsValues.releaseAll(result)
            throw failure
        }
    }

    suspend fun logout() {
        var result: Any? = null
        try {
            result = invoke("account.logout")
        } catch (_: JavaScriptRuntimeException) {
            // Local sign-out still applies when the source rejects remote logout.
        } finally {
            withContext(NonCancellable) {
                try {
                    updateAccount(result = null, data = null)
                } finally {
                    JsValues.releaseAll(result)
                }
            }
        }
    }

    private suspend fun booleanResult(path: String, args: List<Any?> = emptyList()): Boolean? {
        val result = invoke(path, args)
        if (result is Boolean) return result
        JsValues.releaseAll(result)
        return null
    }

    suspend fun checkWebViewLoginStatus(url: String, title: String): Boolean? =
        booleanResult("account.loginWithWebview.checkStatus", listOf(url, title))

    suspend fun onWebViewLoginSuccess(): Any? {
        if (capabilities["account.loginWithWebview"] != true) return false
        return updateAccount(invoke("account.loginWithWebview.onLoginSuccess"), "ok")
    }

    suspend fun validateCookies(cookies: List<String>): Boolean {
        val valid = booleanResult("account.loginWithCookies.validate", listOf(cookies)) == true
        if (valid) updateAccount(valid, "ok")
        return valid
    }

    suspend fun isLogged(): Boolean = booleanResult("isLogged") == true

    private suspend fun reLogin(): Boolean {
        if (capabilities["account.login"] != true) return false
        val account = loadData("account")
        if (account !is List<*> || account.size != 2 || account.any { it !is String }) {
            JsValues.releaseAll(account)
            return false
        }
        return try {
            val result = invokeWithRelogin("account.login", account, retryLogin = false)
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
    private val json = Json { ignoreUnknownKeys = true }
    private val sourceClassPattern = Regex(
        "(?m)^\\s*class\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s+extends\\s+ComicSource\\b",
    )
    private val scriptName = Regex("""[A-Za-z0-9_.-]+(?:\(\d+\))?\.js""")
    private val versionPattern = Regex("""\d+\.\d+\.\d+(?:[-.][\w.-]+)?""")
    private val keyPattern = Regex("^[A-Za-z0-9_]+$")

    suspend fun createAndParse(
        js: String,
        fileName: String,
        entry: SourceCatalogEntry? = null,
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
        parseLocked(js, destination, null, entry)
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

    suspend fun parseCatalog(jsonText: String, baseUrl: String?): List<SourceCatalogEntry> {
        val base = baseUrl?.let {
            runCatching { URI(it) }.getOrNull()?.takeIf { uri -> uri.isWebUrl() }
                ?: throw ComicSourceParseException("漫画源目录地址无效")
        }
        val keys = mutableSetOf<String>()
        val root = try {
            json.parseToJsonElement(jsonText)
        } catch (_: IllegalArgumentException) {
            throw ComicSourceParseException("无法解析漫画源目录，请检查文件格式")
        }
        val entries = when (root) {
            is JsonArray -> root
            is JsonObject -> sequenceOf("sources", "items", "catalog")
                .mapNotNull { root[it] as? JsonArray }
                .firstOrNull() ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return entries.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val key = item.string("key")?.takeIf { keyPattern.matches(it) && it != "__proto__" }
                ?: return@mapNotNull null
            val name = item.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val version = item.string("version")?.takeIf(versionPattern::matches) ?: return@mapNotNull null
            val explicit = item.string("url")?.trim()?.takeIf { it.isNotEmpty() }
            val file = item.string("fileName") ?: item.string("filename")
            val address = explicit ?: file ?: return@mapNotNull null
            val relative = runCatching { URI(address) }.getOrNull()
                ?: return@mapNotNull null
            val script = base?.resolve(relative) ?: relative
            if (relative.rawAuthority != null && (!relative.isAbsolute || explicit == null)) return@mapNotNull null
            if ((base != null || script.isAbsolute) && !script.isWebUrl()) return@mapNotNull null
            val fileName = script.path?.substringAfterLast('/') ?: return@mapNotNull null
            if (!scriptName.matches(fileName)) return@mapNotNull null
            require(keys.add(key)) { "漫画源标识重复：$key" }
            // Only the official index has these three stale script versions.
            val corrected = if (baseUrl == OFFICIAL && file == "$key.js" && script == base?.resolve(file)) {
                when (key to version) {
                    "ehentai" to "1.1.8", "lanraragi" to "1.1.0" -> "1.2.0"
                    "manwaba" to "1.0.2" -> "1.0.3"
                    else -> version
                }
            } else version
            SourceCatalogEntry(name, key, corrected, fileName, script.toString())
        }
    }

    private fun URI.isWebUrl() = scheme in setOf("https", "http") && host != null && userInfo == null

    suspend fun evaluateDebugJs(script: String): Any? = runtime.eval(script, "<debug-js>")

    fun sourceDirectory(): File = context.filesDir.resolve("comic_source").also {
        check(!Files.isSymbolicLink(it.toPath()) && (it.isDirectory || it.mkdirs())) { "无法打开漫画源目录" }
    }

    private suspend fun parseLocked(
        sourceText: String,
        filePath: File,
        replacing: ComicSource?,
        entry: SourceCatalogEntry?,
    ): ComicSource {
        val normalized = sourceText.replace("\r\n", "\n")
        val className = sourceClassPattern.find(normalized)?.groupValues?.get(1)
            ?: throw ComicSourceParseException("未找到有效的漫画源脚本")
        val metadata = linkedMapOf<String, Any?>()
        var mounting: String? = null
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
                filePath.name,
            ) as? Map<*, *> ?: throw ComicSourceParseException("漫画源基本信息无效")
            metadata.putAll(header.mapKeys { it.key.toString() })
            fun required(field: String) = (metadata[field] as? String)?.takeIf { it.isNotBlank() }
                ?: throw ComicSourceParseException("漫画源缺少必填字段：$field")
            val name = required("name")
            val key = required("key")
            val version = required("version")
            val minimum = metadata["minAppVersion"] as? String ?: ""
            val url = metadata["url"] as? String ?: ""
            if (!keyPattern.matches(key) || key == "__proto__" ||
                (replacing != null && replacing.key != key) || (entry != null && entry.key != key)
            ) throw ComicSourceParseException("漫画源标识无效或不匹配：$key")
            if (metadata["hadExisting"] == true && replacing == null) {
                throw ComicSourceParseException("已安装相同标识的漫画源：$key")
            }
            if (((entry != null || replacing != null) && !versionPattern.matches(version)) ||
                (entry != null && compareSemVer(entry.version, version)) ||
                (replacing != null && compareSemVer(replacing.version, version))
            ) throw ComicSourceParseException("漫画源版本无效或低于要求：$version")
            if (compareSemVer(minimum, DEFAULT_APP_VERSION)) {
                throw ComicSourceParseException("请将应用升级到 $minimum 或更高版本")
            }

            val literal = JsValueCodec.encode(key)
            metadata["settings"] = runtime.eval(
                "this.temp.settings ?? {}",
                "<source-settings:$key>",
            )
            mounting = key
            runtime.registerSourceSettings(key, metadata.settings())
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
            val features = runtime.eval(
                """
                (() => {
                    const source = ComicSource.sources[$literal];
                    const capabilities = {init: typeof source.init === 'function', settings: source.settings != null};
                    const result = {capabilities};
                    for (const field of ['explore','category','categoryComics','search','favorites',
                        'comic','account','translation','link','idMatch']) {
                        const value = field === 'link' || field === 'idMatch'
                            ? source.comic?.[field] ?? source[field] : source[field];
                        capabilities[field] = value != null;
                        // The bridge binds nested methods to their original receivers.
                        result[field] = typeof value === 'function' ? value.bind(source) : value;
                    }
                    capabilities['account.login'] = typeof source.account?.login === 'function';
                    capabilities['account.loginWithWebview'] = source.account?.loginWithWebview != null;
                    capabilities['account.loginWithCookies'] = source.account?.loginWithCookies != null;
                    capabilities['comic.link'] = capabilities.link;
                    capabilities['comic.idMatch'] = capabilities.idMatch;
                    return result;
                })()
                """.trimIndent(),
                "<source-features:$key>",
            ) as? Map<*, *> ?: throw ComicSourceParseException("漫画源功能配置无效")
            metadata.putAll(features.mapKeys { it.key.toString() })
            val source = ComicSource(name, key, version, minimum, url, filePath, metadata, runtime, sourceText)
            require(isSourceFile(filePath)) { "漫画源路径无效" }
            if (!filePath.exists() || filePath.readText() != sourceText) writeAtomically(filePath, sourceText)
            committed = true
            return source
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                mounting?.let { key ->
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
                if (committed && replacing != null) runtime.releaseCallbacks(replacing.metadata)
            }
        }
    }

    private fun Map<String, Any?>.settings(): Map<String, Any?> =
        (get("settings") as? Map<*, *>)?.mapKeys { it.key.toString() }.orEmpty()

    internal fun writeAtomically(destination: File, text: String) {
        require(isSourceFile(destination)) { "漫画源路径无效" }
        writeSourceFile(destination, text)
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    companion object {
        internal const val OFFICIAL = "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json"
        internal const val COMMUNITY = "https://raw.githubusercontent.com/Souitou-iop/venerax-configs-enhanced/main/index.json"
        const val DEFAULT_APP_VERSION = "1.6.5"

        /** Return true when [newer] is strictly newer than [older]. */
        fun compareSemVer(newer: String, older: String): Boolean {
            val left = parseSemVer(newer) ?: return false
            val right = parseSemVer(older) ?: return false
            if (left.major != right.major) return left.major > right.major
            if (left.minor != right.minor) return left.minor > right.minor
            if (left.patch != right.patch) return left.patch > right.patch
            if (left.suffix == right.suffix) return false
            if (left.suffix == null) return right.suffix != "hotfix"
            if (right.suffix == null) return left.suffix == "hotfix"
            return left.suffix > right.suffix
        }

        private data class SemVersion(
            val major: Int,
            val minor: Int,
            val patch: Int,
            val suffix: String?,
        )

        private fun parseSemVer(value: String): SemVersion? {
            val parts = value.substringBefore('+').replace('-', '.').split('.')
            if (parts.size < 3) return null
            return SemVersion(
                major = parts[0].toIntOrNull() ?: return null,
                minor = parts[1].toIntOrNull() ?: return null,
                patch = parts[2].toIntOrNull() ?: return null,
                suffix = parts.getOrNull(3),
            )
        }
    }
}
