package com.github.gwx90.revenera.feature.library

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** In-memory Room + real settings store so the ViewModel sees production wiring. */
class LibraryTestEnvironment(context: Context) : AutoCloseable {

    private val directory: File = Files.createTempDirectory("library-test").toFile()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    val database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { File(directory, "settings.preferences_pb") },
    )

    val settings = AppSettingsStore(dataStore)

    val history = HistoryRepository(database.historyDao())

    override fun close() {
        scope.cancel()
        database.close()
        directory.deleteRecursively()
    }
}
