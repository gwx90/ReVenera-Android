package com.github.gwx90.revenera.feature.favorites

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking

/** In-memory Room + real settings store so the ViewModel sees production wiring. */
class FavoritesTestEnvironment(context: Context) : AutoCloseable {

    private val directory: File = Files.createTempDirectory("favorites-test").toFile()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { File(directory, "settings.preferences_pb") },
    )

    val implicit = ImplicitDataStore(dataStore)
    val settings = AppSettingsStore(dataStore)

    val favorites = LocalFavoritesRepository(database.favoriteDao())

    val history = HistoryRepository(database.historyDao())

    override fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        database.close()
        directory.deleteRecursively()
    }
}
