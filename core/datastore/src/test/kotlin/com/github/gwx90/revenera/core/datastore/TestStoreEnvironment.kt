package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Two independent preference files in a temporary directory, exactly like the
 * production `filesDir/datastore` layout.
 */
class TestStoreEnvironment {

    val directory: File = Files.createTempDirectory("revenera-datastore").toFile()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    val settingsFile: File = File(directory, DataStoreFilesNames.SETTINGS)

    val implicitFile: File = File(directory, DataStoreFilesNames.IMPLICIT)

    val settingsDataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { settingsFile },
    )

    val implicitDataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { implicitFile },
    )

    val settings = AppSettingsStore(settingsDataStore)

    val implicit = ImplicitDataStore(implicitDataStore)

    fun close() {
        scope.cancel()
        directory.deleteRecursively()
    }

    /** Mirrors the production file names without touching the Hilt module. */
    object DataStoreFilesNames {
        const val SETTINGS = "settings.preferences_pb"
        const val IMPLICIT = "implicit.preferences_pb"
    }
}
