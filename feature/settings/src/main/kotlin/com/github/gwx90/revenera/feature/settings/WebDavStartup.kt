package com.github.gwx90.revenera.feature.settings

import android.app.LocaleManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.LocaleList
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.storage.*
import com.github.gwx90.revenera.feature.details.data.exploreEntries
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

internal const val LAN_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
internal const val NEED_LAN = "请在系统权限设置中允许访问本地网络，再连接家庭 WebDAV"
internal fun Context.needsLan(client: WebDavClient): Boolean = client.local && Build.VERSION.SDK_INT >= 37 &&
    checkSelfPermission(LAN_PERMISSION) != PackageManager.PERMISSION_GRANTED

internal fun Context.applyLanguage(language: String) {
    val manager = getSystemService(LocaleManager::class.java) ?: return
    val locales = if (language == "system") LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(language)
    if (manager.applicationLocales != locales) manager.applicationLocales = locales
}

internal fun Context.actualLanguage(): String =
    getSystemService(LocaleManager::class.java)?.applicationLocales?.toLanguageTags()?.ifBlank { "system" } ?: "system"

internal fun normalizeExplore(ids: List<String>, titles: Map<String, String>) = ids.map { name ->
    if (name == "#none" || name in titles) name
    else titles.entries.singleOrNull { it.value == name }?.key ?: name
}.distinct()

private fun JsonElement.sourceValue(): Any? = when (this) {
    JsonNull -> null
    is JsonArray -> map { it.sourceValue() }
    is JsonObject -> when {
        size == 1 && "__reveneraBytes" in this -> Base64.getDecoder().decode(getValue("__reveneraBytes").jsonPrimitive.content)
        size == 1 && "__reveneraObject" in this -> getValue("__reveneraObject").jsonObject.mapValues { it.value.sourceValue() }
        else -> mapValues { it.value.sourceValue() }
    }
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: longOrNull ?: double
}

@Singleton
class WebDavStartup @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: AppSettingsStore,
    private val implicit: ImplicitDataStore,
    private val database: Lazy<ReVeneraDatabase>,
    private val manager: Lazy<ComicSourceManager>,
    private val dispatcher: Lazy<JsMessageDispatcher>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val status = MutableStateFlow("")
    internal val state = status.asStateFlow()
    internal val backup by lazy {
        LibraryBackup(context, database.get(), store, implicit, {
            val sources = manager.get()
            sources.loadBuiltInCatalogs().map { it.key } + sources.initialize().map { it.key }
        }, ::afterRestore) { changes ->
            changes.forEach { (key, value) ->
                dispatcher.get().registerSourceData(key, value.orEmpty().mapValues { it.value.sourceValue() })
            }
            manager.get().reload().associate { it.filePath.name to it.scriptDigest }
        }
    }

    private val watcher = scope.launch(start = CoroutineStart.LAZY) { watch() }

    internal suspend fun watch() {
        if (context.noBackupFilesDir.resolve("library-restore").exists()) {
            try {
                backup.recover()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                status.value = "上次导入未恢复，请检查剩余空间后重试"
                return
            }
        }
        store.settings.map { it.webdav }.distinctUntilChanged().collectLatest { config ->
            if (config.size == 3) watchChanges()
            else if (config.isEmpty()) implicit.confirmWebdavUpload(implicit.webdavPendingUpload.first())
        }
    }

    /** Called once from Application.onCreate. No database or JS initialization on an unconfigured install. */
    fun start() { watcher.start() }

    internal fun client(settings: AppSettings) =
        WebDavClient(settings, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)

    @OptIn(FlowPreview::class)
    private suspend fun watchChanges() = coroutineScope {
        val ready = CompletableDeferred<Unit>()
        launch { backup.trackChanges { ready.complete(Unit) } }
        ready.await()
        implicit.data.map { it.webdavAutoSync }.distinctUntilChanged().collectLatest { enabled ->
            if (!enabled) return@collectLatest
            val initial = implicit.webdavPendingUpload.first()
            automatic(SyncAction.STARTUP)
            // STARTUP handled the opening revision. Observe edits made during the transfer too.
            implicit.webdavPendingUpload.dropWhile { it == initial }.debounce(5000L).collect { revision ->
                if (revision != null) automatic(SyncAction.AUTO)
            }
        }
    }

    private suspend fun automatic(action: SyncAction) {
        try {
            sync(client(store.current()), action)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            status.value = (error as? BackupProblem)?.message ?: "自动同步失败，请检查网络与 WebDAV 配置"
        }
    }

    internal suspend fun sync(client: WebDavClient, action: SyncAction): String {
        if (context.needsLan(client)) throw BackupProblem(NEED_LAN)
        val result = backup.sync(client, action)
        val message = when (result) {
            SyncResult.DOWNLOADED -> "已恢复云端新版备份"
            SyncResult.CONNECTED -> "WebDAV 连接成功"
            SyncResult.CURRENT -> "云端没有更新的备份"
            SyncResult.UPLOADED -> "已上传备份"
            SyncResult.NEWER_REMOTE -> "云端版本较新，已保留本机修改。下载新版会覆盖本机数据，请先导出备份"
        }
        status.value = message
        return message
    }

    private suspend fun afterRestore() {
        val ids = store.current().explorePages
        if (ids.any { '#' !in it }) {
            val titles = manager.get().initialize().flatMap { source ->
                source.exploreEntries().map { "${source.key}#${it.index}" to it.title }
            }.toMap()
            store.update { it.copy(explorePages = normalizeExplore(it.explorePages, titles)) }
        }
        context.applyLanguage(store.current().language)
    }
}
