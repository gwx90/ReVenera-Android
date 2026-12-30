package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.github.gwx90.revenera.core.datastore.di.ImplicitPreferences
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowPreferences
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.model.SourceKeys
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val MAX_LAYOUT_BYTES = 16 * 1024
private const val MAX_MODULES = 64
private const val MAX_MODULE_ID_BYTES = 96
private const val MAX_DISABLED_SOURCES = 512
private const val MAX_SOURCE_KEY_BYTES = 128

private val localFollowKey = Regex("[A-Za-z0-9_]+")
private fun validLocalFollowKey(key: String) = key.length in 1..MAX_SOURCE_KEY_BYTES &&
    key != SourceKeys.LOCAL && key != "__proto__" && localFollowKey.matches(key)

private fun String.fitsUtf8(limit: Int) = length <= limit && encodeToByteArray().size <= limit

private fun HomeLayoutConfig.normalized(): HomeLayoutConfig {
    require(schemaVersion == HomeLayoutConfig.SCHEMA_VERSION)
    require(orderedIds.size <= MAX_MODULES && hiddenIds.size <= MAX_MODULES)
    val ids = orderedIds.toMutableSet()
    val order = ids.toList()
    ids.addAll(hiddenIds)
    require(ids.size <= MAX_MODULES && ids.all { it.fitsUtf8(MAX_MODULE_ID_BYTES) && it.isNotBlank() })
    return copy(orderedIds = order, hiddenIds = hiddenIds.toSet())
}

private fun HomeLayoutConfig.encodeLayout(): String {
    val layout = normalized()
    return JsonObject(mapOf(
        "schemaVersion" to JsonPrimitive(layout.schemaVersion),
        "orderedIds" to JsonArray(layout.orderedIds.map { JsonPrimitive(it) }),
        "hiddenIds" to JsonArray(layout.hiddenIds.map { JsonPrimitive(it) }),
        "isCustomized" to JsonPrimitive(layout.isCustomized),
    )).toString().also { require(it.fitsUtf8(MAX_LAYOUT_BYTES)) }
}

private fun decodeLayout(raw: String?, forWrite: Boolean = false): HomeLayoutConfig {
    if (raw == null) return HomeLayoutConfig.DEFAULT_B
    // An oversized record cannot be safely inspected for a newer schema.
    if (!raw.fitsUtf8(MAX_LAYOUT_BYTES)) {
        check(!forWrite) { "已存首页布局超出读取上限" }
        return HomeLayoutConfig.DEFAULT_B
    }
    return try {
        val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return HomeLayoutConfig.DEFAULT_B
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?: return HomeLayoutConfig.DEFAULT_B
        // Never interpret or replace a future payload, even if its other fields have changed.
        check(!forWrite || version <= HomeLayoutConfig.SCHEMA_VERSION) { "首页布局来自更高版本，无法覆盖" }
        if (version != HomeLayoutConfig.SCHEMA_VERSION) return HomeLayoutConfig.DEFAULT_B
        fun ids(name: String): List<String> {
            val array = requireNotNull(obj[name] as? JsonArray)
            require(array.size <= MAX_MODULES)
            return array.map { item ->
                require(item is JsonPrimitive && item.isString)
                item.content
            }
        }
        val customized = (obj["isCustomized"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            ?: return HomeLayoutConfig.DEFAULT_B
        HomeLayoutConfig(version, ids("orderedIds"), ids("hiddenIds").toSet(), customized).normalized()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalArgumentException) {
        HomeLayoutConfig.DEFAULT_B
    }
}

/** Last opened favorite folder memory. */
data class FavoriteFolderMemory(
    val name: String,
    val isNetwork: Boolean = false,
)

/**
 * Device local state that is never synced and never exported
 * (`implicit.preferences_pb`, formerly `implicitData.json`).
 */
data class ImplicitData(
    val webdavAutoSync: Boolean = true,
    val lastCheckUpdate: Long = 0L,
    /** Cloudflare cleared WebView user agent. */
    val ua: String = "",
    val favoriteFolder: FavoriteFolderMemory? = null,
    val localFavoritesReadFilter: String = "All",
    val localFavoritesUpdatePageNum: Int = 9_999_999,
    val imageFavoritesSort: String = "Title",
    val imageFavoritesTimeFilter: String = "",
    val imageFavoritesNumberFilter: Int = 0,
    val localSort: String = "name",
    val follow: FollowPreferences = FollowPreferences(),
    /** Permissions belong only to the individual pairing. */
    val privateFollowSources: Map<String, Set<String>> = emptyMap(),
    val privateFollowCopySession: Map<String, Boolean> = emptyMap(),
    val dynamicFollowSources: Map<String, Set<String>> = emptyMap(),
    val folderlessFollowSources: Map<String, Set<String>> = emptyMap(),
    val disabledDynamicSources: Map<String, Set<String>> = emptyMap(),
    val followCredentials: Map<String, Set<String>> = emptyMap(),
) {
    fun enabledFollowSources(installation: String?): Set<String> =
        if (installation.isNullOrBlank()) emptySet() else privateFollowSources[installation].orEmpty()

    fun allowCopySession(installation: String?): Boolean =
        FollowSource.COPY.key in enabledFollowSources(installation) && privateFollowCopySession[installation] == true
}

@Singleton
class ImplicitDataStore @Inject constructor(
    @ImplicitPreferences private val dataStore: DataStore<Preferences>,
) {
    val data: Flow<ImplicitData> = dataStore.data.map { prefs ->
        if (prefs[Keys.EXPLICIT_CREDENTIALS] != true) dataStore.edit { it.migrateCredentials() }
        prefs.toImplicitData()
    }

    // A legacy Pica grant authorized IDs, not an independent decision to disclose the token.
    // Keep the explicit Copy switch as the single source of truth for that adapter.
    private fun MutablePreferences.migrateCredentials() {
        if (this[Keys.EXPLICIT_CREDENTIALS] == true) return
        for ((id, sources) in decodeSourceMap(this[Keys.PRIVATE_FOLLOW_SOURCES])) {
            if (FollowSource.PICACG.key in sources) this[revocationKey(id)] = UUID.randomUUID().toString()
        }
        this[Keys.EXPLICIT_CREDENTIALS] = true
    }

    suspend fun current(): ImplicitData = data.first()

    suspend fun update(transform: (ImplicitData) -> ImplicitData) {
        dataStore.edit { prefs -> prefs.write(transform(prefs.toImplicitData())) }
    }

    val homeLayout: Flow<HomeLayoutConfig> = dataStore.data.map { decodeLayout(it[Keys.HOME_LAYOUT]) }
        .distinctUntilChanged()

    val disabledComicSources: Flow<Set<String>> = dataStore.data.map { it[Keys.DISABLED_COMIC_SOURCES].orEmpty() }
        .distinctUntilChanged()

    val disabledLocalFollowSources: Flow<Set<String>> = dataStore.data.map {
        it[Keys.DISABLED_LOCAL_FOLLOW_SOURCES].orEmpty()
    }.distinctUntilChanged()

    suspend fun setLocalFollowSourceEnabled(key: String, enabled: Boolean) {
        require(validLocalFollowKey(key))
        dataStore.edit { prefs ->
            val before = prefs[Keys.DISABLED_LOCAL_FOLLOW_SOURCES].orEmpty()
            val next = if (enabled) before - key else before + key
            require(next.size <= MAX_DISABLED_SOURCES && next.all(::validLocalFollowKey))
            if (next != before) prefs[Keys.DISABLED_LOCAL_FOLLOW_SOURCES] = next
            currentCoroutineContext().ensureActive()
        }
    }

    suspend fun saveHomeLayout(expected: HomeLayoutConfig, next: HomeLayoutConfig) {
        dataStore.edit { prefs ->
            val current = decodeLayout(prefs[Keys.HOME_LAYOUT], forWrite = true)
            check(current == expected) { "首页布局已更改，请重新编辑" }
            prefs[Keys.HOME_LAYOUT] = next.encodeLayout()
            currentCoroutineContext().ensureActive()
        }
    }

    suspend fun setComicSourceEnabled(key: String, enabled: Boolean) {
        require(key.fitsUtf8(MAX_SOURCE_KEY_BYTES) && key.isNotBlank())
        updateDisabledSources { if (enabled) it - key else it + key }
    }

    /** Only call with a complete snapshot of installed sources, never a filtered or loading list. */
    suspend fun pruneDisabledComicSources(installedKeys: Set<String>) {
        updateDisabledSources { it intersect installedKeys }
    }

    private suspend fun updateDisabledSources(change: (Set<String>) -> Set<String>) {
        dataStore.edit { prefs ->
            val next = change(prefs[Keys.DISABLED_COMIC_SOURCES].orEmpty())
            require(next.size <= MAX_DISABLED_SOURCES && next.all { it.fitsUtf8(MAX_SOURCE_KEY_BYTES) })
            prefs[Keys.DISABLED_COMIC_SOURCES] = next
            currentCoroutineContext().ensureActive()
        }
    }

    suspend fun setWebdavAutoSync(enabled: Boolean) = update { it.copy(webdavAutoSync = enabled) }

    // A token belongs to one local snapshot, never to the exported settings or the DAV credentials.
    val webdavPendingUpload: Flow<String?> = dataStore.data.map { it[Keys.WEBDAV_PENDING_UPLOAD] }
        .distinctUntilChanged()

    suspend fun markWebdavUpload() {
        dataStore.edit { it[Keys.WEBDAV_PENDING_UPLOAD] = UUID.randomUUID().toString() }
    }

    suspend fun confirmWebdavUpload(revision: String?) {
        if (revision == null) return
        dataStore.edit { prefs ->
            if (prefs[Keys.WEBDAV_PENDING_UPLOAD] == revision) prefs.remove(Keys.WEBDAV_PENDING_UPLOAD)
        }
    }

    suspend fun setLastCheckUpdate(epochMs: Long) = update { it.copy(lastCheckUpdate = epochMs) }

    suspend fun setUserAgent(ua: String) = update { it.copy(ua = ua) }

    suspend fun setFavoriteFolder(name: String?, isNetwork: Boolean = false) = update {
        it.copy(favoriteFolder = name?.let { folder -> FavoriteFolderMemory(folder, isNetwork) })
    }

    suspend fun setLocalFavoritesReadFilter(filter: String) =
        update { it.copy(localFavoritesReadFilter = filter) }

    suspend fun setLocalFavoritesUpdatePageNum(pageNum: Int) =
        update { it.copy(localFavoritesUpdatePageNum = pageNum) }

    suspend fun setImageFavoritesSort(sort: String) = update { it.copy(imageFavoritesSort = sort) }

    suspend fun setImageFavoritesTimeFilter(filter: String) =
        update { it.copy(imageFavoritesTimeFilter = filter) }

    suspend fun setImageFavoritesNumberFilter(filter: Int) =
        update { it.copy(imageFavoritesNumberFilter = filter) }

    suspend fun setLocalSort(sort: String) = update { it.copy(localSort = sort) }

    suspend fun updateFollow(transform: (FollowPreferences) -> FollowPreferences) =
        update { it.copy(follow = transform(it.follow)) }

    // Acknowledgement must not change FollowPreferences and restart the active subscription sync.
    private fun revocationKey(installation: String) = stringPreferencesKey("followRevocation.$installation")

    private fun wasSubscribed(id: String) = booleanPreferencesKey("followSubscribed.$id")
    private fun stopPending(id: String) = stringPreferencesKey("followStopPending.$id")

    // Persist the previous state too, so a restart between a settings write and scheduling can recover the stop.
    suspend fun trackFollowSubscription(id: String, subscribed: Boolean) {
        dataStore.edit { prefs ->
            if (subscribed) prefs[wasSubscribed(id)] = true
            else if (prefs[wasSubscribed(id)] == true) {
                prefs.remove(wasSubscribed(id))
                prefs[stopPending(id)] = UUID.randomUUID().toString()
            }
        }
    }

    suspend fun pendingFollowStop(id: String): String? = dataStore.data.first()[stopPending(id)]

    suspend fun confirmFollowStop(id: String, revision: String) {
        dataStore.edit { if (it[stopPending(id)] == revision) it.remove(stopPending(id)) }
    }

    suspend fun discardUnsupportedDynamicState(id: String) {
        dataStore.edit {
            it.remove(dynamicPending(id))
            it.remove(dynamicActive(id))
        }
    }

    private fun dynamicPending(id: String) = stringPreferencesKey("dynamicPending.$id")
    private fun dynamicRevision(id: String) = longPreferencesKey("dynamicRevision.$id")
    private fun dynamicActive(id: String) = booleanPreferencesKey("dynamicActive.$id")

    suspend fun pendingDynamicRevocation(id: String): String? = dataStore.data.first()[dynamicPending(id)]

    suspend fun hasDynamicSnapshot(id: String): Boolean = dataStore.data.first()[dynamicActive(id)] == true

    // Reserve before I/O. A lost response must not allow reusing a revision with different bytes.
    suspend fun reserveDynamicRevision(id: String, nonEmpty: Boolean): Long {
        require(id.isNotBlank())
        val key = dynamicRevision(id)
        return requireNotNull(dataStore.edit { prefs ->
            // A relay can retain the previous pairing's revision until its secret rotates.
            prefs[key] = maxOf(System.currentTimeMillis(), Math.addExact(prefs[key] ?: 0L, 1L))
            if (nonEmpty) prefs[dynamicActive(id)] = true
        }[key])
    }

    suspend fun confirmDynamicSnapshot(id: String, revision: Long, pending: String?, active: Boolean) {
        dataStore.edit { prefs ->
            if (prefs[dynamicRevision(id)] != revision || prefs[dynamicPending(id)] != pending) return@edit
            prefs.remove(dynamicPending(id))
            prefs[dynamicActive(id)] = active
        }
    }

    suspend fun pendingFollowRevocation(installation: String): String? = dataStore.data.first()[revocationKey(installation)]

    suspend fun confirmFollowRevocation(installation: String, revision: String) {
        val key = revocationKey(installation)
        dataStore.edit { if (it[key] == revision) it.remove(key) }
    }

    suspend fun resetFollowPairing(installation: String, mode: FollowMode) {
        require(installation.isNotBlank())
        dataStore.edit { prefs ->
            prefs.migrateCredentials()
            val data = prefs.toImplicitData()
            prefs.write(data.copy(
                follow = data.follow.copy(mode = mode, unifiedPush = false),
                dynamicFollowSources = data.dynamicFollowSources - installation,
                folderlessFollowSources = data.folderlessFollowSources - installation,
                disabledDynamicSources = data.disabledDynamicSources - installation,
                followCredentials = data.followCredentials - installation,
                privateFollowSources = data.privateFollowSources - installation,
                privateFollowCopySession = data.privateFollowCopySession - installation,
            ))
            prefs.remove(revocationKey(installation))
            prefs.remove(dynamicPending(installation))
            prefs.remove(dynamicActive(installation))
            prefs.remove(dynamicRevision(installation))
            prefs.remove(wasSubscribed(installation))
            prefs.remove(stopPending(installation))
        }
    }

    private suspend fun updateGrants(
        installation: String,
        removed: String? = null,
        change: (ImplicitData) -> ImplicitData,
    ) {
        dataStore.edit { prefs ->
            prefs.migrateCredentials()
            val before = prefs.toImplicitData()
            val changed = change(before)
            val after = if (removed == null) changed else changed.copy(
                folderlessFollowSources = changed.folderlessFollowSources.changed(installation, removed, false),
            )
            if (removed != null) {
                prefs[Keys.DISABLED_LOCAL_FOLLOW_SOURCES] = prefs[Keys.DISABLED_LOCAL_FOLLOW_SOURCES].orEmpty() - removed
            }
            val revoked = before.followCredentials[installation].orEmpty() - after.followCredentials[installation].orEmpty()
            val removedDynamic = before.dynamicFollowSources[installation].orEmpty() -
                after.dynamicFollowSources[installation].orEmpty()
            if (prefs[dynamicActive(installation)] == true &&
                (removedDynamic.isNotEmpty() || revoked.any { FollowSource.fromKey(it) == null })
            ) {
                prefs[dynamicPending(installation)] = UUID.randomUUID().toString()
            }
            if (!after.enabledFollowSources(installation).containsAll(before.enabledFollowSources(installation)) ||
                FollowSource.PICACG.key in revoked ||
                before.allowCopySession(installation) && !after.allowCopySession(installation)
            ) {
                prefs[revocationKey(installation)] = UUID.randomUUID().toString()
            }
            prefs.write(after)
        }
    }

    suspend fun setFollowSource(installation: String, source: FollowSource, enabled: Boolean) =
        updateGrants(installation) { data ->
            val before = data.enabledFollowSources(installation)
            data.withSources(installation, if (enabled) before + source.key else before - source.key)
        }

    suspend fun setPrivateFollowSources(installation: String, sources: Set<String>) =
        updateGrants(installation) { it.withSources(installation, sources) }

    private fun ImplicitData.withSources(installation: String, sources: Set<String>): ImplicitData {
        require(installation.isNotBlank() && sources.all { FollowSource.fromKey(it) != null })
        return copy(
            privateFollowSources = privateFollowSources + (installation to sources.toSet()),
            followCredentials = if (FollowSource.PICACG.key in sources) followCredentials
                else followCredentials.changed(installation, FollowSource.PICACG.key, false),
            privateFollowCopySession = if (FollowSource.COPY.key in sources) privateFollowCopySession
                else privateFollowCopySession - installation,
        )
    }

    suspend fun setPrivateFollowCopySession(installation: String, allowed: Boolean) =
        updateGrants(installation) { data ->
            require(!allowed || FollowSource.COPY.key in data.enabledFollowSources(installation))
            data.copy(privateFollowCopySession = data.privateFollowCopySession + (installation to allowed))
        }

    private fun Map<String, Set<String>>.changed(id: String, key: String, enabled: Boolean): Map<String, Set<String>> {
        require(id.isNotBlank() && validLocalFollowKey(key))
        val next = if (enabled) this[id].orEmpty() + key else this[id].orEmpty() - key
        require(next.size <= MAX_DISABLED_SOURCES)
        return if (next.isEmpty()) this - id else this + (id to next)
    }

    suspend fun noteFolderlessInstall(id: String, key: String) = update {
        it.copy(folderlessFollowSources = it.folderlessFollowSources.changed(id, key, true))
    }

    suspend fun clearFolderlessInstalls(id: String) = update {
        it.copy(folderlessFollowSources = it.folderlessFollowSources - id)
    }

    suspend fun setDynamicFollowSource(id: String, key: String, enabled: Boolean) = updateGrants(id) { data ->
        require(FollowSource.fromKey(key) == null)
        data.copy(
            dynamicFollowSources = data.dynamicFollowSources.changed(id, key, enabled),
            disabledDynamicSources = data.disabledDynamicSources.changed(id, key, !enabled),
            followCredentials = if (enabled) data.followCredentials else data.followCredentials.changed(id, key, false),
        )
    }

    suspend fun setFollowCredential(id: String, key: String, allowed: Boolean) {
        if (key == FollowSource.COPY.key) return setPrivateFollowCopySession(id, allowed)
        updateGrants(id) { data ->
            require(!allowed || if (key == FollowSource.PICACG.key) key in data.enabledFollowSources(id)
                else key in data.dynamicFollowSources[id].orEmpty())
            data.copy(followCredentials = data.followCredentials.changed(id, key, allowed))
        }
    }

    suspend fun removeFollowSource(id: String, key: String) = updateGrants(id, removed = key) { data ->
        if (FollowSource.fromKey(key) != null) {
            if (key in data.enabledFollowSources(id)) data.withSources(id, data.enabledFollowSources(id) - key) else data
        } else data.copy(
            dynamicFollowSources = data.dynamicFollowSources.changed(id, key, false),
            disabledDynamicSources = data.disabledDynamicSources.changed(id, key, false),
            followCredentials = data.followCredentials.changed(id, key, false),
        )
    }

    private fun Preferences.toImplicitData(): ImplicitData = ImplicitData(
        webdavAutoSync = this[Keys.WEBDAV_AUTO_SYNC] ?: true,
        lastCheckUpdate = this[Keys.LAST_CHECK_UPDATE] ?: 0L,
        ua = this[Keys.UA] ?: "",
        favoriteFolder = this[Keys.FAVORITE_FOLDER]?.let { decodeFavoriteFolder(it) },
        localFavoritesReadFilter = this[Keys.LOCAL_FAVORITES_READ_FILTER] ?: "All",
        localFavoritesUpdatePageNum = this[Keys.LOCAL_FAVORITES_UPDATE_PAGE_NUM] ?: 9_999_999,
        imageFavoritesSort = this[Keys.IMAGE_FAVORITES_SORT] ?: "Title",
        imageFavoritesTimeFilter = this[Keys.IMAGE_FAVORITES_TIME_FILTER] ?: "",
        imageFavoritesNumberFilter = this[Keys.IMAGE_FAVORITES_NUMBER_FILTER] ?: 0,
        localSort = this[Keys.LOCAL_SORT] ?: "name",
        follow = FollowPreferences(
            mode = FollowMode.entries.find { it.name == this[Keys.FOLLOW_MODE] } ?: FollowMode.LOCAL,
            localEnabled = this[Keys.FOLLOW_LOCAL] ?: false,
            intervalHours = this[Keys.FOLLOW_HOURS]?.takeIf { it in 1..24 } ?: 6,
            wifiOnly = this[Keys.FOLLOW_WIFI] ?: true,
            unifiedPush = this[Keys.FOLLOW_UP] ?: false,
        ),
        privateFollowSources = decodeSourceMap(this[Keys.PRIVATE_FOLLOW_SOURCES]),
        dynamicFollowSources = decodeSourceMap(this[Keys.DYNAMIC_SOURCES], dynamic = true),
        folderlessFollowSources = decodeSourceMap(this[Keys.FOLDERLESS_SOURCES], dynamic = true),
        disabledDynamicSources = decodeSourceMap(this[Keys.DISABLED_DYNAMIC], dynamic = true),
        followCredentials = decodeSourceMap(this[Keys.FOLLOW_CREDENTIALS], dynamic = true),
        privateFollowCopySession = decodeBoolMap(this[Keys.PRIVATE_FOLLOW_COPY_SESSION]),
    )

    private fun MutablePreferences.write(data: ImplicitData) {
        this[Keys.WEBDAV_AUTO_SYNC] = data.webdavAutoSync
        this[Keys.LAST_CHECK_UPDATE] = data.lastCheckUpdate
        this[Keys.UA] = data.ua
        if (data.favoriteFolder == null) {
            remove(Keys.FAVORITE_FOLDER)
        } else {
            this[Keys.FAVORITE_FOLDER] = JsonObject(
                mapOf(
                    "name" to JsonPrimitive(data.favoriteFolder.name),
                    "isNetwork" to JsonPrimitive(data.favoriteFolder.isNetwork),
                ),
            ).toString()
        }
        this[Keys.LOCAL_FAVORITES_READ_FILTER] = data.localFavoritesReadFilter
        this[Keys.LOCAL_FAVORITES_UPDATE_PAGE_NUM] = data.localFavoritesUpdatePageNum
        this[Keys.IMAGE_FAVORITES_SORT] = data.imageFavoritesSort
        this[Keys.IMAGE_FAVORITES_TIME_FILTER] = data.imageFavoritesTimeFilter
        this[Keys.IMAGE_FAVORITES_NUMBER_FILTER] = data.imageFavoritesNumberFilter
        this[Keys.LOCAL_SORT] = data.localSort
        this[Keys.FOLLOW_MODE] = data.follow.mode.name
        this[Keys.FOLLOW_LOCAL] = data.follow.localEnabled
        this[Keys.FOLLOW_HOURS] = data.follow.intervalHours
        this[Keys.FOLLOW_WIFI] = data.follow.wifiOnly
        this[Keys.FOLLOW_UP] = data.follow.unifiedPush
        this[Keys.PRIVATE_FOLLOW_SOURCES] = JsonObject(
            data.privateFollowSources.mapValues { (_, sources) ->
                require(sources.all { FollowSource.fromKey(it) != null })
                JsonPrimitive(sources.sorted().joinToString(","))
            },
        ).toString()
        this[Keys.DYNAMIC_SOURCES] = encodeKeys(data.dynamicFollowSources)
        this[Keys.FOLDERLESS_SOURCES] = encodeKeys(data.folderlessFollowSources)
        this[Keys.DISABLED_DYNAMIC] = encodeKeys(data.disabledDynamicSources)
        this[Keys.FOLLOW_CREDENTIALS] = encodeKeys(data.followCredentials)
        this[Keys.PRIVATE_FOLLOW_COPY_SESSION] = JsonObject(
            data.privateFollowCopySession.mapValues { (_, allowed) -> JsonPrimitive(allowed) },
        ).toString()
    }

    private fun decodeFavoriteFolder(raw: String): FavoriteFolderMemory? = runCatching {
        val obj = Json.parseToJsonElement(raw).jsonObject
        val name = obj["name"]?.jsonPrimitive?.content ?: return null
        FavoriteFolderMemory(name, obj["isNetwork"]?.jsonPrimitive?.booleanOrNull ?: false)
    }.getOrNull()

    private fun encodeKeys(groups: Map<String, Set<String>>) = JsonObject(groups.mapValues { (id, keys) ->
        require(id.isNotBlank() && keys.size <= MAX_DISABLED_SOURCES && keys.all(::validLocalFollowKey))
        JsonPrimitive(keys.sorted().joinToString(","))
    }).toString()

    private fun decodeSourceMap(raw: String?, dynamic: Boolean = false): Map<String, Set<String>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            Json.parseToJsonElement(raw).jsonObject.mapValues { (_, value) ->
                value.jsonPrimitive.content.split(',')
                    .map { it.trim() }
                    .filter { if (dynamic) validLocalFollowKey(it) else FollowSource.fromKey(it) != null }
                    .take(MAX_DISABLED_SOURCES)
                    .toSet()
            }
        }.getOrDefault(emptyMap())
    }

    private fun decodeBoolMap(raw: String?): Map<String, Boolean> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            Json.parseToJsonElement(raw).jsonObject.mapValues { (_, value) ->
                value.jsonPrimitive.booleanOrNull ?: false
            }
        }.getOrDefault(emptyMap())
    }

    private object Keys {
        val HOME_LAYOUT = stringPreferencesKey("homeLayout")
        val DISABLED_LOCAL_FOLLOW_SOURCES = stringSetPreferencesKey("disabledLocalFollowSources")
        val DISABLED_COMIC_SOURCES = stringSetPreferencesKey("disabledComicSources")
        val WEBDAV_PENDING_UPLOAD = stringPreferencesKey("webdavPendingUpload")
        val WEBDAV_AUTO_SYNC = booleanPreferencesKey("webdavAutoSync")
        val LAST_CHECK_UPDATE = longPreferencesKey("lastCheckUpdate")
        val UA = stringPreferencesKey("ua")
        val FAVORITE_FOLDER = stringPreferencesKey("favoriteFolder")
        val LOCAL_FAVORITES_READ_FILTER = stringPreferencesKey("local_favorites_read_filter")
        val LOCAL_FAVORITES_UPDATE_PAGE_NUM = intPreferencesKey("local_favorites_update_page_num")
        val IMAGE_FAVORITES_SORT = stringPreferencesKey("image_favorites_sort")
        val IMAGE_FAVORITES_TIME_FILTER = stringPreferencesKey("image_favorites_time_filter")
        val IMAGE_FAVORITES_NUMBER_FILTER = intPreferencesKey("image_favorites_number_filter")
        val LOCAL_SORT = stringPreferencesKey("local_sort")
        val FOLLOW_MODE = stringPreferencesKey("followMode")
        val FOLLOW_LOCAL = booleanPreferencesKey("followLocalEnabled")
        val FOLLOW_HOURS = intPreferencesKey("followIntervalHours")
        val FOLLOW_WIFI = booleanPreferencesKey("followWifiOnly")
        val FOLLOW_UP = booleanPreferencesKey("followUnifiedPush")
        val EXPLICIT_CREDENTIALS = booleanPreferencesKey("explicitFollowCredentialsV1")
        val DYNAMIC_SOURCES = stringPreferencesKey("dynamicFollowSources")
        val FOLDERLESS_SOURCES = stringPreferencesKey("folderlessFollowSources")
        val DISABLED_DYNAMIC = stringPreferencesKey("disabledDynamicSources")
        val FOLLOW_CREDENTIALS = stringPreferencesKey("followCredentials")
        val PRIVATE_FOLLOW_SOURCES = stringPreferencesKey("privateFollowSources")
        val PRIVATE_FOLLOW_COPY_SESSION = stringPreferencesKey("privateFollowCopySession")
    }
}
