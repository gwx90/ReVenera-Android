package com.github.gwx90.revenera.feature.library.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.core.model.LocalComic
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.storage.BookFormat
import com.github.gwx90.revenera.core.storage.ShelfEntry
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.ShelfImport
import com.github.gwx90.revenera.core.storage.exportBooks
import com.github.gwx90.revenera.core.storage.savePage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val shelfMutations = Mutex()

internal suspend fun importBooks(
    context: Context, db: ReVeneraDatabase, mode: ShelfImport, uri: Uri?, database: Uri?,
    copy: Boolean, favorite: String, skipped: MutableList<String> = mutableListOf(),
): Int = withContext(Dispatchers.IO) {
    val chosen = favorite.trim().ifEmpty { null }
    require(chosen == null || LocalFavoritesRepository.validFolderName(chosen)) { "收藏夹名称无效或过长" }
    shelfMutations.withLock {
        val batch = ShelfFiles(context)
        try {
            val books = runInterruptible { batch.prepare(mode, uri, database, copy) }
            skipped.addAll(batch.skipped)
            var imported = 0
            // Never delete committed files if cancellation races Room's return dispatch.
            val caller = currentCoroutineContext()
            withContext(NonCancellable) {
                db.withTransaction {
                    val dao = db.localComicDao()
                    val previous = dao.bySource(SourceKeys.LOCAL).associateBy { it.directory }
                    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                    val titles = previous.values.mapTo(mutableSetOf()) { it.title.lowercase() }
                    val ids = previous.values.mapTo(mutableSetOf()) { it.comicId }
                    for (book in books) {
                        caller.ensureActive()
                        val old = previous[book.directory.path]
                        val id = old?.comicId ?: book.directory.name
                        val title = book.title.lowercase()
                        val prior = old?.title?.lowercase()
                        val folders = setOfNotNull(book.folder, chosen)
                        if (folders.any { !LocalFavoritesRepository.validFolderName(it) }) {
                            skipped.add("收藏夹名称无效：${book.title}")
                            batch.discard(book.directory)
                            continue
                        }
                        if ((title != prior && title in titles) || (old == null && id in ids)) {
                            skipped.add("漫画重名或编号重复：${book.title}")
                            batch.discard(book.directory)
                            continue
                        }
                        dao.upsert(book.row(id))
                        for (folder in folders) {
                            val item = FavoriteComic(
                                folderName = folder, comicId = id, sourceKey = SourceKeys.LOCAL, name = book.title,
                                author = book.author, coverPath = book.directory.resolve(book.cover).path,
                                addedTime = stamp, tags = book.tags,
                            ).toEntity()
                            db.favoriteDao().addItemAtomic(item)
                        }
                        if (prior != null) titles.remove(prior)
                        titles.add(title)
                        ids.add(id)
                        imported++
                    }
                    check(imported > 0) { skipped.joinToString("\n") }
                    caller.ensureActive()
                }
                batch.commit()
            }
            imported
        } finally { batch.close() }
    }
}

private fun ShelfEntry.row(id: String): LocalComicEntity {
    val names = linkedMapOf<String, String>()
    chapters.forEachIndexed { index, chapter -> names[chapterIds?.get(index) ?: (index + 1).toString()] = chapter.title }
    return LocalComic(id, title, directory.path, cover, created, subtitle = author, tags = tags,
        chapters = if (names.isEmpty()) null else ComicChapters.Flat(names), downloadedChapters = names.keys).toEntity()
}

@HiltViewModel
class ShelfViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: ReVeneraDatabase,
    private val progress: HistoryRepository = HistoryRepository(db.historyDao()),
) : ViewModel() {
    val removals = ShelfCleanup.removals
    val books = db.localComicDao().observeAll()
    val message = MutableStateFlow("")
    val busy = MutableStateFlow(false)
    private var job: Job? = null

    fun cancel() { job?.cancel() }

    private fun work(block: suspend () -> String) {
        if (busy.value) return
        busy.value = true
        job = viewModelScope.launch {
            try {
                message.value = block()
            } catch (cancel: CancellationException) {
                message.value = "已取消"
                throw cancel
            } catch (error: Exception) {
                message.value = if (!isActive || error is android.os.OperationCanceledException) "已取消" else error.message ?: "文件操作失败，请检查格式、权限和可用空间"
            } finally { busy.value = false }
        }
    }

    fun load(mode: ShelfImport, uri: Uri?, database: Uri?, copy: Boolean, folder: String) = work {
        val skipped = mutableListOf<String>()
        val count = importBooks(context, db, mode, uri, database, copy, folder, skipped)
        "已登记 $count 本漫画" + if (skipped.isEmpty()) "" else "\n跳过 ${skipped.size} 本：\n" + skipped.joinToString("\n")
    }

    fun remove(
        rows: List<LocalComicEntity>, chapters: Set<String>, favorites: Boolean, history: Boolean,
        disk: Boolean, timeout: Long,
    ) = work {
        val keys = rows.mapTo(mutableSetOf()) { it.shelfKey }
        withContext(NonCancellable) {
            if (keys.any { it in removals.hidden.value }) return@withContext
            val journal = ShelfCleanup.prepare(context, db, rows, chapters, favorites, history, disk, timeout)
            ShelfCleanup.schedule(context, db, journal, keys, timeout, progress)
        }
        ""
    }

    fun export(rows: List<LocalComicEntity>, format: BookFormat) = work {
        runInterruptible(Dispatchers.IO) { exportBooks(context, rows.map { File(it.directory) }, format) }
        "已保存到下载目录"
    }

    fun saveFirstPage(row: LocalComicEntity) = work {
        runInterruptible(Dispatchers.IO) {
            ShelfFiles(context).open(File(row.directory)).use { it.savePage(context.contentResolver, 1) }
        }
        "已保存首张原图到相册"
    }
}
