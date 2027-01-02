package com.github.gwx90.revenera.feature.settings

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.disk.DiskCache
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.ThemeColorKey
import com.github.gwx90.revenera.core.storage.*
import com.github.gwx90.revenera.feature.details.data.exploreEntries
import com.github.gwx90.revenera.feature.details.data.rankingSpec
import com.github.gwx90.revenera.feature.home.ui.HomeModuleSettings
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*

private const val LOG_LIMIT = 256 * 1024

internal data class SourceOptions(
    val names: Map<String, String> = emptyMap(),
    val pages: Map<String, String> = emptyMap(),
)

@HiltViewModel
internal class SettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: AppSettingsStore,
    private val implicit: ImplicitDataStore,
    private val db: ReVeneraDatabase,
    private val sources: Lazy<ComicSourceManager>,
    private val disk: Lazy<DiskCache>,
    private val startup: WebDavStartup,
    val platform: SettingsPlatform,
    val reader: ReaderConfigResolver,
    savedState: SavedStateHandle,
    private val homeModules: Lazy<HomeModuleSettings>,
    private val packageStore: Lazy<HomePackageStore>,
) : ViewModel() {
    val selectedSectionId = savedState.getMutableStateFlow<String?>("settings.section", null)
    private val started = SharingStarted.WhileSubscribed(5000)
    val settings = store.settings.stateIn(viewModelScope, started, null)
    val folders = db.favoriteDao().observeFolders().map { rows -> rows.map { it.folderName } }
        .stateIn(viewModelScope, started, emptyList())
    val recent = db.historyDao().observeRecent(100).stateIn(viewModelScope, started, emptyList())
    val automatic = implicit.data.map { it.webdavAutoSync }.stateIn(viewModelScope, started, false)
    val hasPendingUpload = implicit.webdavPendingUpload.map { it != null }
    val status = startup.state
    val choices = MutableStateFlow(SourceOptions())
    val logs = MutableStateFlow<String?>(null)
    val cacheMiB = MutableStateFlow<Long?>(null)
    val message = MutableStateFlow<String?>(null)
    val operation = MutableStateFlow<String?>(null)
    private val platformChange = Mutex()
    val icons = platform.icons.map { options ->
        if (platform.dragonIconSupported) options else options.filter { it.id == "write" || it.id == "classic" }
    }
    private var job: Job? = null
    val skipUpdates get() = platform.edition == "foss" || platform.skipUpdateCheck
    val storagePath get() = context.filesDir.path

    // Both destinations use this parent owner, including predictive back previews.
    private var entered = false
    fun entered() {
        if (entered) return
        entered = true
        viewModelScope.launch {
            val actual = context.actualLanguage()
            store.update { it.copy(language = actual, checkUpdateOnStart = !skipUpdates && it.checkUpdateOnStart) }
        }
    }

    val moduleOptions by lazy {
        homeModules.get().options.map { Result.success(it) }.catch { emit(Result.failure(it)) }
    }

    val packages by lazy {
        packageStore.get().installed.map { Result.success(it) }.catch { emit(Result.failure(it)) }
    }
    val pendingPackage = MutableStateFlow<HomePackageReview?>(null)

    // Only the source chooser needs to initialize scripts. Reviewing a local package never does.
    val packageSources = flow {
        val manager = sources.get()
        manager.initialize()
        emitAll(manager.installedScripts.map {
            manager.all().filter { it.rankingSpec() != null }.associate { it.key to it.name }
        })
    }.combine(implicit.disabledComicSources) { names, disabled ->
        names - disabled
    }.flowOn(Dispatchers.IO).catch { emit(emptyMap()) }

    fun inspectPackage(uri: Uri, target: String?) = runTask("校验模块包") {
        require(uri.scheme == "content")
        val packages = packageStore.get()
        val replacing = target?.let { id -> packages.installed.first().single { it.manifest.pluginId == id } }
        val review = checkNotNull(context.contentResolver.openInputStream(uri)).use { packages.review(it, replacing) }
        currentCoroutineContext().ensureActive()
        pendingPackage.value = review
        null
    }

    private suspend fun availableSources(grants: Map<String, String?>): Set<String> =
        if (grants.values.none { it != null }) emptySet() else packageSources.first().keys

    fun installPackage(review: HomePackageReview, trusted: Boolean, grants: Map<String, String?>) {
        if (!pendingPackage.compareAndSet(review, null)) return
        runTask(if (review.previous == null) "安装模块" else "更新模块") {
            packageStore.get().install(review, trusted, grants, availableSources(grants))
            if (review.previous == null) "模块已安装" else "模块已更新"
        }
    }

    fun savePackage(pkg: InstalledHomePackage, enabled: Boolean, grants: Map<String, String?>) =
        runTask("保存模块设置") {
            packageStore.get().configure(pkg, enabled, grants, availableSources(grants))
            if (enabled) "已保存模块设置" else "模块已停用"
        }

    fun uninstallPackage(pkg: InstalledHomePackage, forget: Boolean) = runTask("卸载模块") {
        packageStore.get().uninstall(pkg)
        if (forget) {
            try {
                implicit.forgetHomePackage(pkg.manifest.pluginId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@runTask "模块已卸载，首页位置清除失败"
            }
        }
        "模块已卸载"
    }

    fun setModuleEnabled(id: String, enabled: Boolean) {
        viewModelScope.launch {
            try {
                homeModules.get().setEnabled(id, enabled)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: IllegalStateException) {
                message.value = rejected.message ?: "首页布局已更改，请重试"
            } catch (_: Exception) {
                message.value = "保存首页布局失败，请重试"
            }
        }
    }

    suspend fun selectIcon(id: String) = changePlatformSetting("切换应用图标失败，请重试") {
        if (icons.first().any { it.id == id && !it.selected }) platform.selectIcon(id)
    }

    // The screen owns this coroutine so leaving it cancels the prompt along with the Activity reference.
    suspend fun setAuthorization(activity: Activity?, enabled: Boolean) = changePlatformSetting("无法更改生物识别锁，请重试") {
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            message.value = "无法启动身份验证，请重新打开设置"
            return@changePlatformSetting
        }
        val result = platform.authenticate(activity)
        currentCoroutineContext().ensureActive()
        if (activity.isFinishing || activity.isDestroyed) return@changePlatformSetting
        when (result) {
            AuthResult.SUCCESS -> store.update { it.copy(authorizationRequired = enabled) }
            AuthResult.CANCELLED -> Unit
            AuthResult.UNAVAILABLE -> message.value = "暂时无法验证身份。请检查生物识别设备，或在系统设置中设置锁屏密码后重试"
            AuthResult.FAILED -> message.value = "身份验证失败，生物识别锁设置未更改"
        }
    }

    private suspend fun changePlatformSetting(failure: String, change: suspend () -> Unit) {
        if (!platformChange.tryLock()) return
        try {
            change()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            message.value = failure
        } finally {
            platformChange.unlock()
        }
    }

    fun set(key: String, value: JsonElement, layer: ReaderLayer? = null) {
        if (key == AppSettingsKeys.AUTHORIZATION_REQUIRED) return
        viewModelScope.launch {
            when {
                layer != null && key in AppSettingsKeys.READER_OVERRIDABLE -> {
                    if (layer.comicId == null) store.setDeviceReaderSetting(key, value)
                    else store.setComicReaderSetting(layer.comicId, checkNotNull(layer.source), key, value)
                }
                key == "color" -> store.selectThemeColor(ThemeColorKey.fromKey(value.jsonPrimitive.content))
                key == "checkUpdateOnStart" && skipUpdates -> return@launch
                else -> store.update { it.patch(mapOf(key to value)) }
            }
            if (key == "language") context.applyLanguage(value.jsonPrimitive.content)
        }
    }

    fun changeLayer(layer: ReaderLayer, enabled: Boolean?) = viewModelScope.launch {
        if (layer.comicId == null) {
            if (enabled == null) store.resetDeviceReaderSettings()
            else store.setEnabledDeviceSpecificSettings(enabled)
        } else {
            val key = checkNotNull(layer.source)
            if (enabled == null) store.resetComicReaderSettings(layer.comicId, key)
            else store.setEnabledComicSpecificSettings(layer.comicId, key, enabled)
        }
    }

    fun setAuto(enabled: Boolean) = viewModelScope.launch { implicit.setWebdavAutoSync(enabled) }

    private fun runTask(title: String, action: suspend () -> String?) {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            operation.value = title
            try {
                message.value = withContext(Dispatchers.IO) { action() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Never surface arbitrary exception text. It may include credentials, file contents or URLs.
                message.value = when (error) {
                    is BackupProblem, is SourceMappingProblem, is HomePackageProblem -> error.message
                    else -> "${title}失败，请检查配置、网络或存储空间"
                }
            } finally {
                operation.value = null
            }
        }
    }

    fun cancel() = job?.cancel()

    fun refreshSources(reload: Boolean = false) = viewModelScope.launch(Dispatchers.IO) {
        try {
            val loaded = if (reload) sources.get().reload() else sources.get().initialize()
            val language = store.current().language
            choices.value = SourceOptions(loaded.associate { it.key to it.name }, loaded.flatMap { source ->
                source.exploreEntries().map { "${source.key}#${it.index}" to "${source.name} · ${source.translate(it.title, language)}" }
            }.toMap())
            if (reload) message.value = "已载入 ${loaded.size} 个漫画源"
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            message.value = "漫画源载入失败"
        }
    }

    fun readCache(clear: Boolean = false) = viewModelScope.launch(Dispatchers.IO) {
        if (clear) disk.get().clear()
        cacheMiB.value = disk.get().size / (1024 * 1024)
    }

    fun backup() = runTask("导出备份") {
        startup.backup.export()
        "备份已保存到下载目录"
    }

    val portable = MutableStateFlow<PortablePreview?>(null)
    private var reviewed: PortableReplacement? = null
    private var reviewedConfig = emptyList<String>()
    private var pendingConfig = emptyList<String>()

    val transferExclusions = store.portableExclusions

    fun saveTransferScope(exclude: Set<String>) = runTask("保存传输范围") {
        clearReview()
        store.setPortableExclusions(exclude)
        null
    }

    private fun clearReview() {
        reviewed = null
        reviewedConfig = emptyList()
        pendingConfig = emptyList()
        portable.value = null
    }

    fun dismissPreview() = clearReview()

    fun savePortable() = runTask("导出跨平台书库") {
        startup.backup.exportPortable()
        "跨平台书库已保存到下载目录"
    }

    fun previewPortable(uri: Uri) = runTask("检查跨平台书库") {
        clearReview()
        portable.value = checkNotNull(context.contentResolver.openInputStream(uri)).use {
            startup.backup.inspectPortable(it)
        }
        null
    }

    fun applyPortable(plan: PortablePreview) = runTask("合并跨平台书库") {
        if (!portable.compareAndSet(plan, null)) return@runTask null
        reviewed = null
        val replacement = startup.backup.applyPortable(plan)
        val remote = pendingConfig.isNotEmpty() && pendingConfig == store.current().webdav
        if (remote) {
            reviewedConfig = pendingConfig
            reviewed = replacement
        }
        pendingConfig = emptyList()
        if (remote && plan.skipped > 0) "已合并可用记录，有跳过的项目，无法覆盖远端书库"
        else if (plan.online > 0) "已合并书库，未匹配的在线进度将在打开详情时核对"
        else "已合并所选内容"
    }

    fun downloadPortable(config: List<String>) = runTask("下载跨平台书库") {
        clearReview()
        val client = startup.client(store.current().copy(webdav = config))
        val preview = startup.backup.pullPortable(client)
        pendingConfig = config
        portable.value = preview
        null
    }

    fun uploadPortable(config: List<String>) = runTask("上传跨平台书库") {
        val current = store.current()
        check(config == current.webdav)
        val client = startup.client(current)
        val replacement = reviewed.takeIf { config == reviewedConfig }
        reviewed = null
        reviewedConfig = emptyList()
        startup.backup.pushPortable(client, replacement)
        "已上传 ReVenera.json"
    }

    fun restore(uri: Uri) = runTask("导入备份") {
        reviewed = null
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
        checkNotNull(resolver.openInputStream(uri)).use {
            startup.backup.import(it, name.endsWith(".picadata", ignoreCase = true))
        }
        refreshSources()
        "已导入备份"
    }

    /** Return true only when the Activity needs to request LAN permission before the actual operation. */
    fun needsPermission(config: List<String>): Boolean = try {
        context.needsLan(startup.client(checkNotNull(settings.value).copy(webdav = config)))
    } catch (_: Exception) {
        false // The operation reports malformed configuration separately from permission denial.
    }

    fun saveDav(config: List<String>) = runTask("保存 WebDAV") {
        val current = store.current()
        if (config.isNotEmpty()) startup.client(current.copy(webdav = config))
        if (config != current.webdav) {
            reviewed = null
            reviewedConfig = emptyList()
            pendingConfig = emptyList()
            implicit.setWebdavAutoSync(false)
            store.update { it.copy(webdav = config) }
        }
        if (config.isEmpty()) "已移除 WebDAV 配置" else "已保存 WebDAV 配置"
    }

    fun sync(config: List<String>, action: SyncAction) = runTask("WebDAV 同步") {
        if (action == SyncAction.DOWNLOAD) reviewed = null
        val result = startup.sync(startup.client(store.current().copy(webdav = config)), action)
        if (action == SyncAction.DOWNLOAD) refreshSources()
        result
    }

    fun readLogs() = runTask("读取日志") {
        val text = platform.redactedLogs(LOG_LIMIT)
        check(text.toByteArray().size <= LOG_LIMIT)
        logs.value = text
        "已读取脱敏日志"
    }

    fun exportLogs() = runTask("导出日志") {
        val bytes = checkNotNull(logs.value).toByteArray()
        check(bytes.size <= LOG_LIMIT)
        val current = currentCoroutineContext().job
        publish(context.contentResolver, "revenera.log", "text/plain", false, current::ensureActive) { it.write(bytes) }
        "脱敏日志已保存到下载目录"
    }
}
