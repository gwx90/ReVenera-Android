package com.github.gwx90.revenera.feature.sources

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.model.FollowSourceRegistration
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import com.github.gwx90.revenera.feature.sources.data.SourceCatalogRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient

/** Wires the real QuickJS runtime, Room cookie jar and settings store for offline tests. */
class SourcesTestEnvironment(
    context: Context,
    client: OkHttpClient = OkHttpClient(),
    registration: FollowSourceRegistration = FollowSourceRegistration.None,
) : AutoCloseable {
    private val database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    val cookieJar = RoomCookieJar(database.cookieDao())

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { File(context.cacheDir, "sources-settings.preferences_pb") },
    )

    val settings = AppSettingsStore(dataStore)
    val implicitPreferences = PreferenceDataStoreFactory.create(scope = scope) {
        File(context.cacheDir, "sources-implicit.preferences_pb")
    }
    val implicit = ImplicitDataStore(implicitPreferences)

    val http = ReVeneraHttpClient(
        clientProvider = object : OkHttpClientProvider {
            override suspend fun currentClient(): OkHttpClient = client
        },
        cache = MemoryResponseCache(),
        cloudflare = CloudflareChallengeCoordinator(),
    )

    val runtime = QuickJsRuntime(context, JsMessageDispatcher(context, http, cookieJar))

    val manager = ComicSourceManager(context, ComicSourceParser(context, runtime), runtime)

    val repository = SourceCatalogRepository(context, manager, http, settings, implicit, registration)

    override fun close() {
        scope.cancel()
        runtime.close()
        database.close()
    }
}
