package com.github.gwx90.revenera.testing.source

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

/** One Room database, settings directory and QuickJS runtime per test. */
class SourceTestEnvironment(context: Context) : AutoCloseable {
    private val directory = Files.createTempDirectory("source-test").toFile()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val client = OkHttpClient()
    private val http = ReVeneraHttpClient(
        clientProvider = object : OkHttpClientProvider {
            override suspend fun currentClient(): OkHttpClient = client
        },
        cache = MemoryResponseCache(),
        cloudflare = CloudflareChallengeCoordinator(),
    )

    private fun preferences(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        File(directory, "$name.preferences_pb")
    }

    val settings = AppSettingsStore(preferences("settings"))
    private val dispatcher = JsMessageDispatcher(
        context, http, RoomCookieJar(database.cookieDao()), configuredLanguage = settings::sourceLanguage,
    )
    val runtime = QuickJsRuntime(context, dispatcher)
    val manager = ComicSourceManager(context, ComicSourceParser(context, runtime), runtime)

    // Only open additional stores and DAOs for the features that exercise them.
    val implicitData by lazy { preferences("implicit") }
    val implicit by lazy { ImplicitDataStore(implicitData) }
    val packages by lazy { HomePackageStore(preferences("packages")) }
    val local by lazy { database.localComicDao() }
    val images by lazy { database.imageFavoriteDao() }
    val history by lazy { HistoryRepository(database.historyDao()) }
    val favorites by lazy { LocalFavoritesRepository(database.favoriteDao()) }

    override fun close() {
        try {
            dispatcher.use { runtime.close() }
        } finally {
            try {
                client.dispatcher.cancelAll()
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
                runBlocking { scope.coroutineContext.job.cancelAndJoin() }
                database.close()
            } finally {
                directory.deleteRecursively()
            }
        }
    }
}
