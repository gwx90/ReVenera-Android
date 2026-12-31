package com.github.gwx90.revenera.feature.home

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.HomePackageStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient

/** In-memory Room, real settings store and the real QuickJS engine for Home tests. */
class HomeTestEnvironment(context: Context) : AutoCloseable {
    private val directory: File = Files.createTempDirectory("Home-test").toFile()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { File(directory, "settings.preferences_pb") },
    )
    private val cookieJar = RoomCookieJar(database.cookieDao())
    private val http = ReVeneraHttpClient(
        clientProvider = object : OkHttpClientProvider {
            private val client = OkHttpClient()
            override suspend fun currentClient(): OkHttpClient = client
        },
        cache = MemoryResponseCache(),
        cloudflare = CloudflareChallengeCoordinator(),
    )

    val local = database.localComicDao()
    val images = database.imageFavoriteDao()
    val settings = AppSettingsStore(dataStore)
    val implicitData = PreferenceDataStoreFactory.create(scope = scope) {
        File(directory, "implicit.preferences_pb")
    }
    val implicit = ImplicitDataStore(implicitData)
    val packages = HomePackageStore(PreferenceDataStoreFactory.create(scope = scope) {
        File(directory, "packages.preferences_pb")
    })
    val history = com.github.gwx90.revenera.core.database.repository.HistoryRepository(database.historyDao())
    val favorites = com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository(database.favoriteDao())
    val runtime = QuickJsRuntime(context, JsMessageDispatcher(context, http, cookieJar))
    val manager = ComicSourceManager(context, ComicSourceParser(context, runtime), runtime)

    override fun close() {
        runtime.close()
        scope.cancel()
        database.close()
        directory.deleteRecursively()
    }
}
