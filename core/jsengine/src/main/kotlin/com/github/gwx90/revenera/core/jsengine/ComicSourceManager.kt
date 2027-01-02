package com.github.gwx90.revenera.core.jsengine

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.file.Files
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class InstalledScript(val version: String, val scriptDigest: String)

enum class InstalledScriptsStatus { UNINITIALIZED, INCOMPLETE, COMPLETE }

/** Only complete snapshots can authorize removal of missing subscriptions. */
data class InstalledScriptsSnapshot(
    val status: InstalledScriptsStatus = InstalledScriptsStatus.UNINITIALIZED,
    val scripts: Map<String, InstalledScript> = emptyMap(),
) {
    val isComplete: Boolean get() = status == InstalledScriptsStatus.COMPLETE
}

/** Owns installed source files and keeps their QuickJS-NG instances discoverable. */
@Singleton
class ComicSourceManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val parser: ComicSourceParser,
    private val runtime: QuickJsRuntime,
) {
    private val mutex = Mutex()
    @Volatile private var sources = emptyMap<String, ComicSource>()
    private val names = MutableStateFlow<Map<String, String>>(emptyMap())
    val sourceNames: StateFlow<Map<String, String>> = names.asStateFlow()

    private var scriptStatus = InstalledScriptsStatus.UNINITIALIZED
    private val scripts = MutableStateFlow(InstalledScriptsSnapshot())
    val installedScripts: StateFlow<InstalledScriptsSnapshot> = scripts.asStateFlow()

    // Publish once per mutation, including partial reloads interrupted by cancellation.
    private suspend inline fun <T> updateSources(block: () -> T): T = mutex.withLock {
        val before = sources
        val statusBefore = scriptStatus
        try {
            block()
        } finally {
            if (sources !== before || statusBefore != scriptStatus) {
                val snapshot = sources.mapValues { (_, source) ->
                    InstalledScript(source.version, source.scriptDigest)
                }
                scripts.value = InstalledScriptsSnapshot(scriptStatus, Collections.unmodifiableMap(snapshot))
                names.value = Collections.unmodifiableMap(sources.mapValues { it.value.name })
            }
        }
    }

    private var initialized = false
    private var builtInCatalog: List<SourceCatalogEntry> = emptyList()
    private var communityCatalog: List<SourceCatalogEntry> = emptyList()

    fun all(): List<ComicSource> = sources.values.toList()

    fun find(key: String): ComicSource? = sources[key]

    val isEmpty: Boolean
        get() = sources.isEmpty()

    fun catalogs(): List<SourceCatalogEntry> = builtInCatalog + communityCatalog

    fun availableUpdates(): Map<String, SourceCatalogEntry> = catalogs()
        .groupBy { it.key }
        .mapNotNull { (key, entries) ->
            val installed = sources[key] ?: return@mapNotNull null
            val entry = entries.reduce { best, candidate ->
                if (ComicSourceParser.compareSemVer(candidate.version, best.version)) candidate else best
            }
            if (ComicSourceParser.compareSemVer(entry.version, installed.version)) key to entry else null
        }
        .toMap()

    suspend fun initialize(): List<ComicSource> = updateSources {
        if (initialized) all() else reloadLocked()
    }

    suspend fun reload(): List<ComicSource> = updateSources { reloadLocked() }

    private suspend fun reloadLocked(): List<ComicSource> {
        // Fail closed if enumeration, parsing or cancellation interrupts the scan.
        scriptStatus = InstalledScriptsStatus.INCOMPLETE
        var hadErrors = false
        loadBuiltInCatalogsLocked()
        val files = checkNotNull(parser.sourceDirectory().listFiles()) { "无法读取漫画源目录" }
            .filter { it.isFile && parser.isSourceFile(it) }
            .sortedBy { it.name }
        val previous = sources.values.associateBy { it.filePath }
        for ((path, source) in previous) {
            if (path !in files) unmount(source, deleteFile = false)
        }
        for (file in files) {
            val old = previous[file]
            val text = try {
                file.readText()
            } catch (_: java.io.IOException) {
                hadErrors = true
                continue
            }
            try {
                val source = parser.parse(text, file, replacing = old)
                sources = sources + (source.key to source)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                hadErrors = true
                // A broken script must not prevent the remaining sources from loading.
                if (old != null && text != old.sourceText && file.isFile && file.readText() == text) {
                    parser.writeAtomically(file, old.sourceText)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (!hadErrors) scriptStatus = InstalledScriptsStatus.COMPLETE
        initialized = true
        return all()
    }

    suspend fun install(
        js: String,
        fileName: String,
        entry: SourceCatalogEntry? = null,
    ): ComicSource = updateSources {
        if (!initialized) reloadLocked()
        val source = parser.createAndParse(js, fileName, entry, sources)
        sources = sources + (source.key to source)
        source
    }

    suspend fun replace(
        previous: ComicSource,
        js: String,
        entry: SourceCatalogEntry? = null,
    ): ComicSource = updateSources {
        check(sources[previous.key] === previous) { "更新期间漫画源已变更，请重试" }
        check(parser.isSourceFile(previous.filePath) && previous.filePath.isFile &&
            previous.filePath.readText() == previous.sourceText
        ) { "更新期间漫画源文件已变更，请重试" }
        val replacement = parser.parse(js, previous.filePath, replacing = previous, entry = entry)
        sources = sources + (replacement.key to replacement)
        replacement
    }

    suspend fun remove(key: String): Boolean = updateSources {
        val source = sources[key] ?: return@updateSources false
        unmount(source, deleteFile = true)
        true
    }

    private suspend fun unmount(source: ComicSource, deleteFile: Boolean) = withContext(NonCancellable) {
        val key = source.key
        val file = source.filePath
        if (deleteFile) {
            require(parser.isSourceFile(file)) { "漫画源路径无效" }
            check(!file.exists() || file.readText() == source.sourceText) { "漫画源文件已变更，请重新加载" }
        }
        val target = "ComicSource.sources[${JsValueCodec.encode(key)}]"
        check(runtime.eval("this.__revenera_removed = $target; delete $target") == true) { "无法卸载漫画源" }
        try {
            if (deleteFile) Files.deleteIfExists(file.toPath())
        } catch (error: Throwable) {
            runtime.eval("$target = this.__revenera_removed; void 0")
            throw error
        } finally {
            runtime.eval("delete this.__revenera_removed")
        }
        runtime.dispatcherBridge.detach(source.mount)
        sources = sources - key
        runtime.registerSourceSettings(key, emptyMap())
        runtime.releaseCallbacks(source.metadata)
    }

    suspend fun evaluateDebugJs(script: String): Any? = parser.evaluateDebugJs(script)

    suspend fun parseCustomCatalog(json: String): List<SourceCatalogEntry> = parser.parseCatalog(json)

    suspend fun parseCustomCatalog(json: String, baseUrl: String): List<SourceCatalogEntry> =
        parser.parseCatalog(json, baseUrl)

    suspend fun loadBuiltInCatalogs(): List<SourceCatalogEntry> = mutex.withLock {
        loadBuiltInCatalogsLocked()
        catalogs()
    }

    private suspend fun loadBuiltInCatalogsLocked() {
        builtInCatalog = readCatalog("catalogs/venera.json", ComicSourceParser.OFFICIAL)
        communityCatalog = readCatalog("catalogs/community.json", ComicSourceParser.COMMUNITY)
    }

    private suspend fun readCatalog(asset: String, baseUrl: String): List<SourceCatalogEntry> {
        val text = context.assets.open(asset).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return parser.parseCatalog(text, baseUrl)
    }
}
