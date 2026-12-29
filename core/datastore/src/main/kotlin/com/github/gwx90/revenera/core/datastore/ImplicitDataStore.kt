package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.github.gwx90.revenera.core.datastore.di.ImplicitPreferences
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowPreferences
import com.github.gwx90.revenera.core.model.FollowSource
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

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
    val data: Flow<ImplicitData> = dataStore.data.map { it.toImplicitData() }

    suspend fun current(): ImplicitData = data.first()

    suspend fun update(transform: (ImplicitData) -> ImplicitData) {
        dataStore.edit { prefs -> prefs.write(transform(prefs.toImplicitData())) }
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

    suspend fun pendingFollowRevocation(installation: String): String? = dataStore.data.first()[revocationKey(installation)]

    suspend fun confirmFollowRevocation(installation: String, revision: String) {
        val key = revocationKey(installation)
        dataStore.edit { if (it[key] == revision) it.remove(key) }
    }

    suspend fun resetFollowPairing(installation: String, mode: FollowMode) {
        require(installation.isNotBlank())
        dataStore.edit { prefs ->
            val data = prefs.toImplicitData()
            prefs.write(data.copy(
                follow = data.follow.copy(mode = mode, unifiedPush = false),
                privateFollowSources = data.privateFollowSources - installation,
                privateFollowCopySession = data.privateFollowCopySession - installation,
            ))
            prefs.remove(revocationKey(installation))
        }
    }

    private suspend fun updateGrants(installation: String, change: (ImplicitData) -> ImplicitData) {
        dataStore.edit { prefs ->
            val before = prefs.toImplicitData()
            val after = change(before)
            if (!after.enabledFollowSources(installation).containsAll(before.enabledFollowSources(installation)) ||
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
            privateFollowCopySession = if (FollowSource.COPY.key in sources) privateFollowCopySession
                else privateFollowCopySession - installation,
        )
    }

    suspend fun setPrivateFollowCopySession(installation: String, allowed: Boolean) =
        updateGrants(installation) { data ->
            require(!allowed || FollowSource.COPY.key in data.enabledFollowSources(installation))
            data.copy(privateFollowCopySession = data.privateFollowCopySession + (installation to allowed))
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
                JsonPrimitive(sources.sorted().joinToString(","))
            },
        ).toString()
        this[Keys.PRIVATE_FOLLOW_COPY_SESSION] = JsonObject(
            data.privateFollowCopySession.mapValues { (_, allowed) -> JsonPrimitive(allowed) },
        ).toString()
    }

    private fun decodeFavoriteFolder(raw: String): FavoriteFolderMemory? = runCatching {
        val obj = Json.parseToJsonElement(raw).jsonObject
        val name = obj["name"]?.jsonPrimitive?.content ?: return null
        FavoriteFolderMemory(name, obj["isNetwork"]?.jsonPrimitive?.booleanOrNull ?: false)
    }.getOrNull()

    private fun decodeSourceMap(raw: String?): Map<String, Set<String>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            Json.parseToJsonElement(raw).jsonObject.mapValues { (_, value) ->
                value.jsonPrimitive.content.split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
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
        val PRIVATE_FOLLOW_SOURCES = stringPreferencesKey("privateFollowSources")
        val PRIVATE_FOLLOW_COPY_SESSION = stringPreferencesKey("privateFollowCopySession")
    }
}
