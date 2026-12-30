package com.github.gwx90.revenera.feature.sources.data

import android.content.Context
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.datastore.OFFICIAL_CATALOG_URL
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.SourceCatalogEntry
import com.github.gwx90.revenera.core.model.FollowSourceRegistration
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The two catalogs bundled with the APK. Both stay offline until a source is installed. */
enum class BuiltInCatalog(
    val address: String,
    val asset: String,
    val owner: String,
    val label: String,
) {
    ORIGINAL(OFFICIAL_CATALOG_URL, "catalogs/venera.json", "venera-app", "Venera 原版"),
    COMMUNITY(
        "https://raw.githubusercontent.com/Souitou-iop/venerax-configs-enhanced/main/index.json",
        "catalogs/community.json",
        "Souitou-iop",
        "社区增强",
    ),
    ;

    companion object {
        fun forAddress(address: String): BuiltInCatalog? =
            entries.firstOrNull { it.address == address.trim() }
    }
}

const val OFFICIAL_CATALOG_MIRROR: String =
    "https://raw.githubusercontent.com/venera-app/venera-configs/main/index.json"

private val SCRIPT_NAME = Regex("[A-Za-z0-9_.-]+\\.js")

/** GitHub Raw mirror for a script stored in the official repository, null for anything else. */
fun officialScriptMirror(url: String): String? {
    val base = URI(OFFICIAL_CATALOG_URL).resolve(".").toString()
    if (!url.startsWith(base)) return null
    val file = url.removePrefix(base)
    if (!SCRIPT_NAME.matches(file)) return null
    return URI(OFFICIAL_CATALOG_MIRROR).resolve(file).toString()
}

fun scriptFileName(url: String): String {
    val name = runCatching { URI(url.trim()).path }.getOrNull()
        ?.substringAfterLast('/')
        .orEmpty()
    require(SCRIPT_NAME.matches(name)) { "源脚本文件名无效，请使用 .js 文件" }
    return name
}

/** Case-insensitive search over the entry name, key and URL. */
fun List<SourceCatalogEntry>.filterBy(query: String, names: Map<String, String> = emptyMap()): List<SourceCatalogEntry> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return this
    return filter {
        it.name.lowercase().contains(needle) ||
            names[it.key]?.lowercase()?.contains(needle) == true ||
            it.key.lowercase().contains(needle) ||
            it.url.lowercase().contains(needle)
    }
}

/** The remembered catalog address plus the custom one the user typed, when it is active. */
data class CatalogSelection(val address: String, val customAddress: String)

/** The file change is final even if a later preference write needs attention. */
data class SourceChange<T>(val value: T, val warning: String? = null)

internal suspend fun reportFollowEvent(event: suspend () -> Unit): Boolean = try {
    event()
    true
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    currentCoroutineContext().ensureActive()
    false
}

@Singleton
class SourceCatalogRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val manager: ComicSourceManager,
    private val http: ReVeneraHttpClient,
    private val settings: AppSettingsStore,
    private val implicit: ImplicitDataStore,
    private val registration: FollowSourceRegistration = FollowSourceRegistration.None,
) {
    // Keep installs and removals ordered through both cleanup and follow registration.
    private val installations = Mutex()

    val selection: Flow<CatalogSelection> = settings.settings.map {
        CatalogSelection(it.comicSourceListUrl, it.customComicSourceListUrl)
    }

    suspend fun initialize(): List<ComicSource> = manager.initialize()

    fun sources(): List<ComicSource> = manager.all()

    fun find(key: String): ComicSource? = manager.find(key)

    suspend fun selectCatalog(address: String) {
        val trimmed = address.trim()
        require(trimmed.isNotEmpty()) { "请输入源目录地址" }
        settings.update { current ->
            if (BuiltInCatalog.forAddress(trimmed) == null) {
                current.copy(comicSourceListUrl = trimmed, customComicSourceListUrl = trimmed)
            } else {
                current.copy(comicSourceListUrl = trimmed)
            }
        }
    }

    /** The bundled list is optional while the online catalog loads. */
    suspend fun builtIn(catalog: BuiltInCatalog): List<SourceCatalogEntry> = try {
        manager.parseCustomCatalog(readAsset(catalog.asset), catalog.address)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Fetches a catalog over the network. The official jsDelivr address falls back to
     * the GitHub Raw mirror, which is parsed against the official base so the relative
     * script addresses keep pointing at the canonical repository.
     */
    suspend fun refresh(
        address: String,
        fetch: suspend (String) -> String = ::getText,
    ): List<SourceCatalogEntry> {
        val trimmed = address.trim()
        require(trimmed.isNotEmpty()) { "请输入源目录地址" }
        return try {
            manager.parseCustomCatalog(fetch(trimmed), trimmed)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (BuiltInCatalog.forAddress(trimmed) != BuiltInCatalog.ORIGINAL) throw error
            manager.parseCustomCatalog(fetch(OFFICIAL_CATALOG_MIRROR), OFFICIAL_CATALOG_URL)
        }
    }

    suspend fun install(
        entry: SourceCatalogEntry,
        fetch: suspend (String) -> String = ::getText,
    ): SourceChange<ComicSource> = installScript(entry.fileName, scriptText(entry.url, fetch), entry)

    suspend fun installScript(fileName: String, text: String): SourceChange<ComicSource> = installScript(fileName, text, null)

    private suspend fun installScript(fileName: String, text: String, entry: SourceCatalogEntry?): SourceChange<ComicSource> =
        installations.withLock {
            val beforeKeys = manager.initialize().mapTo(mutableSetOf()) { it.key }
            currentCoroutineContext().ensureActive()
            val source = manager.install(text, fileName, entry)
            val fresh = source.key !in beforeKeys
            val warning = finishChange(source.key, reset = fresh) { registration.onSourceInstalled(source.key, fresh) }
            SourceChange(source, warning)
        }

    suspend fun update(
        source: ComicSource,
        entry: SourceCatalogEntry,
        fetch: suspend (String) -> String = ::getText,
    ): ComicSource = manager.replace(source, scriptText(entry.url, fetch), entry)

    suspend fun remove(key: String): SourceChange<Boolean> = installations.withLock {
        currentCoroutineContext().ensureActive()
        if (!manager.remove(key)) return@withLock SourceChange(false)
        SourceChange(true, finishChange(key, reset = true) { registration.onSourceRemoved(key) })
    }

    private suspend fun finishChange(key: String, reset: Boolean, event: suspend () -> Unit): String? {
        val warning = withContext(NonCancellable) {
            // A fresh install repairs a disabled key left by a crash after deletion. Keep updates untouched.
            val cleared = !reset || reportFollowEvent { implicit.setComicSourceEnabled(key, true) }
            val synced = reportFollowEvent(event)
            when {
                !synced && !cleared -> "停用状态和追更未同步，请检查设置"
                !synced -> "追更未同步，请在追更设置中重试"
                !cleared -> "停用状态未重置，请检查漫画源设置"
                else -> null
            }
        }
        currentCoroutineContext().ensureActive()
        return warning
    }

    /** Newer catalog entries for installed sources, newest version per key. */
    fun availableUpdates(entries: List<SourceCatalogEntry>): Map<String, SourceCatalogEntry> =
        entries.groupBy { it.key }.mapNotNull { (key, candidates) ->
            val installed = manager.find(key) ?: return@mapNotNull null
            val newest = candidates.reduce { best, next ->
                if (ComicSourceParser.compareSemVer(next.version, best.version)) next else best
            }
            if (ComicSourceParser.compareSemVer(newest.version, installed.version)) key to newest else null
        }.toMap()

    /** Downloads a script, retrying once through the GitHub Raw mirror of the official repo. */
    suspend fun scriptText(url: String, fetch: suspend (String) -> String = ::getText): String {
        scriptFileName(url)
        return try {
            fetch(url)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val mirror = officialScriptMirror(url) ?: throw error
            fetch(mirror)
        }
    }

    private fun readAsset(path: String): String =
        context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private suspend fun getText(url: String): String {
        val response = http.request(
            method = "GET",
            url = url,
            headers = mapOf("cache-time" to "no"),
            cacheTimeSeconds = 0,
        )
        require(response.statusCode == 200) { "请求失败（HTTP ${response.statusCode}）" }
        return response.bodyBytes.toString(Charsets.UTF_8)
    }

    suspend fun installFromAddress(
        url: String,
        fetch: suspend (String) -> String = ::getText,
    ): SourceChange<ComicSource> {
        val trimmed = url.trim()
        require(trimmed.isNotEmpty()) { "请输入源地址" }
        return installScript(scriptFileName(trimmed), scriptText(trimmed, fetch))
    }

    fun builtInUpdates(): Map<String, SourceCatalogEntry> = manager.availableUpdates()
}
