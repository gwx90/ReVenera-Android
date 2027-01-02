package com.github.gwx90.revenera.core.storage

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.NewFavoritePosition
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FavoriteBackupTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val implicit = ImplicitDataStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("implicit.preferences_pb")
    })
    private val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("test.preferences_pb")
    })
    private val backup = LibraryBackup(app, db, settings, implicit, { emptyList() }) { emptyMap() }
    private val target = app.cacheDir.resolve("favorites.venera")

    @After fun finish() {
        scope.cancel()
        db.close()
    }

    @Test fun restoringReusedChapterIdsRetainsVolumePageAndReplacesOldFollowMembership() = runBlocking {
        val favorites = LocalFavoritesRepository(db.favoriteDao(), settings)
        settings.update { it.copy(newFavoriteAddTo = NewFavoritePosition.START) }
        for (id in listOf("a", "b")) favorites.addToFolder("F", Comic(id, "book", "jm"))
        assertEquals(listOf("b", "a"), favorites.folderItems("F").map { it.comicId })
        val stale = favorites.followPage("F", null).first()

        val images = db.imageFavoriteDao()
        val book = ImageFavoriteComic("a", "book", "jm").toEntity()
        val page = ImageFavoriteItem("a", "jm", "1", 1, "one", 7, "url")
        val main = page.forGroup("Main")
        val extra = page.copy(ep = 2).forGroup("Extras")
        for (entry in listOf(main, extra)) images.addPage(book, entry.toEntity(), null)
        backup.exportTo { it.copyTo(target) }
        images.deleteComic("a", "jm")
        favorites.deleteFolder("F")
        target.inputStream().use { backup.import(it, false) }

        assertFalse(favorites.recordCheck(stale, null, 1_800_000_000L))
        assertEquals(listOf("b", "a"), favorites.folderItems("F").map { it.comicId })
        val restored = images.allItems().map { it.toModel() }
        assertEquals(listOf(main, extra), restored)
        val chapters = ComicChapters.Grouped(linkedMapOf(
            "Extras" to linkedMapOf("1" to "one"), "Main" to linkedMapOf("1" to "one"),
        ))
        assertEquals(listOf(2, 1), restored.map { it.positionIn(chapters)?.group })
        assertEquals(listOf(7, 7), restored.map { it.page })
        images.removePages(listOf(main.toEntity()))
        assertEquals(extra, images.allItems().single().toModel())
    }
}
