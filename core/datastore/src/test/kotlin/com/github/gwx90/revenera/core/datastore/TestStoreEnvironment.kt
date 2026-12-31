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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job

/** Separate files for settings, layout and installed packages, as in production. */
class TestStoreEnvironment private constructor(val directory: File) {
    constructor() : this(Files.createTempDirectory("revenera-datastore").toFile())

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    val settingsFile: File = File(directory, DataStoreFilesNames.SETTINGS)

    val implicitFile: File = File(directory, DataStoreFilesNames.IMPLICIT)

    val homePackagesFile: File = File(directory, DataStoreFilesNames.HOME_PACKAGES)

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

    val homePackagesDataStore by lazy {
        PreferenceDataStoreFactory.create(scope = scope) { homePackagesFile }
    }

    val homePackages by lazy { HomePackageStore(homePackagesDataStore) }

    /** Release DataStore's file handles and caches before reading back the same files. */
    suspend fun reopen(): TestStoreEnvironment {
        scope.coroutineContext.job.cancelAndJoin()
        return TestStoreEnvironment(directory)
    }

    fun close() {
        scope.cancel()
        directory.deleteRecursively()
    }

    /** Mirrors the production file names without touching the Hilt module. */
    object DataStoreFilesNames {
        const val SETTINGS = "settings.preferences_pb"
        const val IMPLICIT = "implicit.preferences_pb"
        const val HOME_PACKAGES = "home-packages.preferences_pb"
    }
}
