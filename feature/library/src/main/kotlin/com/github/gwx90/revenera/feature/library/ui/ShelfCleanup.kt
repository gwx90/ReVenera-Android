package com.github.gwx90.revenera.feature.library.ui

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.ownsShelfDirectory
import com.github.gwx90.revenera.core.storage.retainChapters
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal val LocalComicEntity.shelfKey get() = "${sourceKey.length}:$sourceKey$comicId:$createdAt:$directory"

internal fun LocalComicEntity.chapterNames(): Map<String, String> {
    val model = toModel()
    return when (val chapters = model.chapters) {
        null -> emptyMap()
        is ComicChapters.Flat -> chapters.chapters.filterKeys { it in model.downloadedChapters }
        is ComicChapters.Grouped -> buildMap {
            chapters.groups.entries.forEachIndexed { index, (name, entries) ->
                val group = name.ifBlank { "第 ${index + 1} 组" }
                for ((eid, title) in entries) {
                    if (eid in model.downloadedChapters) putIfAbsent(eid, "$group · $title")
                }
            }
        }
    }
}

private fun LocalComicEntity.matches(book: JsonObject) =
    shelfKey == book["key"]?.jsonPrimitive?.content &&
        downloadedChaptersJson == book["chapters"]?.jsonPrimitive?.content

internal fun File.purge() {
    if (Files.isDirectory(toPath(), NOFOLLOW_LINKS)) checkNotNull(listFiles()).forEach { it.purge() }
    Files.deleteIfExists(toPath())
}

private fun File.moveTo(target: File) {
    check(!Files.exists(target.toPath(), NOFOLLOW_LINKS) && renameTo(target)) { "无法安全移动漫画目录" }
}

private fun Context.journals() = filesDir.resolve("shelf-removals")

object ShelfCleanup {
    internal val removals = RemovalController(RemovalController.Target.SHELF)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = mutableSetOf<File>()

    /** Rejoin the same undo stack after process death, keeping the original deadline. */
    fun recover(
        context: Context, db: ReVeneraDatabase, progress: HistoryRepository = HistoryRepository(db.historyDao()),
    ) {
        scope.launch {
            val pending = shelfMutations.withLock {
                context.journals().listFiles().orEmpty().filter { it.extension == "json" && active.add(it) }
                    .sortedBy { it.lastModified() }
            }
            for (file in pending) {
                try {
                    val data = Json.parseToJsonElement(file.readText()).jsonObject
                    val remaining = data.getValue("due").jsonPrimitive.long - System.currentTimeMillis()
                    if (remaining <= 0) {
                        finish(context, db, file, progress)
                        continue
                    }
                    val keys = data.getValue("books").jsonArray.mapNotNullTo(mutableSetOf()) {
                        val book = it.jsonObject
                        db.localComicDao().find(book.getValue("id").jsonPrimitive.content,
                            book.getValue("source").jsonPrimitive.content)
                            ?.takeIf { row -> row.matches(book) }?.shelfKey
                    }
                    schedule(context, db, file, keys, remaining, progress)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    shelfMutations.withLock { active.remove(file) }
                    Log.w("ShelfCleanup", "书架清理未完成", e)
                }
            }
        }
    }

    internal suspend fun schedule(
        context: Context, db: ReVeneraDatabase, file: File, keys: Set<String>, timeout: Long,
        progress: HistoryRepository,
    ) {
        val accepted = removals.stage(keys, timeout, undo = { undo(file) }) { finish(context, db, file, progress) }
        // Another page may have claimed this book during the journal write.
        if (!accepted) undo(file)
    }

    internal suspend fun prepare(
        context: Context, db: ReVeneraDatabase, rows: List<LocalComicEntity>, removed: Set<String>,
        favorites: Boolean, history: Boolean, disk: Boolean, timeout: Long,
    ): File = withContext(Dispatchers.IO) {
        shelfMutations.withLock {
            require(rows.isNotEmpty() && (removed.isEmpty() || rows.size == 1))
            val root = context.journals().apply { mkdirs() }
            val file = root.resolve("${UUID.randomUUID()}.json")
            val books = rows.map { row ->
                require(removed.isEmpty() || context.ownsShelfDirectory(File(row.directory))) {
                    "只能分章管理应用内的漫画"
                }
                val visit = if (history) db.historyDao().find(row.comicId, row.sourceKey) else null
                buildJsonObject {
                    put("id", row.comicId)
                    put("source", row.sourceKey)
                    put("key", row.shelfKey)
                    put("chapters", row.downloadedChaptersJson)
                    if (favorites) putJsonObject("memberships") {
                        for (entry in db.favoriteDao().memberships(row.comicId, row.sourceKey)) {
                            put(entry.folder, entry.addedTime)
                        }
                    }
                    if (visit != null) put("history", visit.updatedAt)
                }
            }
            val data = buildJsonObject {
                put("disk", disk || removed.isNotEmpty())
                put("removed", JsonArray(removed.map { JsonPrimitive(it) }))
                put("books", JsonArray(books))
                put("due", System.currentTimeMillis() + timeout)
            }
            val tmp = root.resolve("${file.name}.tmp")
            try {
                tmp.writeText(data.toString())
                tmp.moveTo(file)
                active.add(file)
                file
            } finally { tmp.delete() }
        }
    }

    internal suspend fun undo(file: File) = withContext(Dispatchers.IO) {
        shelfMutations.withLock {
            Files.deleteIfExists(file.toPath())
            active.remove(file)
            Unit
        }
    }

    internal suspend fun finish(
        context: Context, db: ReVeneraDatabase, file: File,
        progress: HistoryRepository = HistoryRepository(db.historyDao()),
    ) = withContext(Dispatchers.IO) {
        shelfMutations.withLock {
            try {
                if (!file.exists()) return@withLock
                val data = Json.parseToJsonElement(file.readText()).jsonObject
                val removed = data.getValue("removed").jsonArray.map { it.jsonPrimitive.content }.toSet()
                val books = data.getValue("books").jsonArray
                try {
                    for ((index, book) in books.withIndex()) {
                        applyBook(context, db, progress, data, book.jsonObject, removed, "${file.nameWithoutExtension}-$index")
                    }
                } catch (error: Exception) {
                    // A reported, rolled-back failure must not silently delete the book on next launch.
                    val root = context.filesDir.resolve("local")
                    if (books.indices.none { root.resolve(".removed-${file.nameWithoutExtension}-$it").exists() }) {
                        file.delete()
                    }
                    throw error
                }
                Files.delete(file.toPath())
            } finally { active.remove(file) }
        }
    }

    private suspend fun applyBook(
        context: Context, db: ReVeneraDatabase, progress: HistoryRepository,
        data: JsonObject, book: JsonObject, removed: Set<String>, token: String,
    ) {
        val dao = db.localComicDao()
        val root = context.filesDir.resolve("local")
        require(!Files.isSymbolicLink(root.toPath()))
        val old = root.resolve(".removed-$token")
        val stage = root.resolve(".prepared-$token")
        val id = book.getValue("id").jsonPrimitive.content
        val source = book.getValue("source").jsonPrimitive.content
        val row = dao.find(id, source)
        if (row == null || !row.matches(book)) {
            // Room already committed, or a replacement won. Never touch the live path.
            old.purge()
            stage.purge()
            return
        }
        val dir = File(row.directory)
        fun rollback() {
            if (!old.exists()) return
            check(dir.parentFile == root && !Files.isSymbolicLink(old.toPath()))
            if (dir.exists()) {
                check(context.ownsShelfDirectory(dir))
                dir.moveTo(stage)
            }
            old.moveTo(dir)
        }
        // If killed during the swap, Room rolled back. Restore the prior directory before retrying.
        rollback()
        stage.purge()
        val deleteFiles = data.getValue("disk").jsonPrimitive.boolean && context.ownsShelfDirectory(dir)
        if (removed.isNotEmpty() && !deleteFiles) return
        val comic = row.toModel()
        val downloaded = comic.downloadedChapters
        require(downloaded.containsAll(removed))
        val kept = if (removed.isEmpty()) emptySet() else downloaded - removed
        try {
            if (kept.isNotEmpty()) {
                ShelfFiles(context).use { it.retainChapters(dir, stage, downloaded, kept) }
            }
            db.withTransaction {
                if (dao.find(id, source) != row || dao.hasDownload(id, source)) return@withTransaction
                if (deleteFiles) {
                    check(context.ownsShelfDirectory(dir))
                    val target = dir.canonicalFile.toPath()
                    if ((dao.otherDirectories(id, source) + dao.downloadDirectories()).any {
                            val path = File(it).let { f -> if (f.isAbsolute) f else root.resolve(f.path) }.canonicalFile.toPath()
                            path.startsWith(target) || target.startsWith(path)
                        }) return@withTransaction
                    dir.moveTo(old)
                    if (kept.isNotEmpty()) stage.moveTo(dir)
                }
                if (kept.isEmpty()) {
                    dao.delete(id, source)
                    // Old journals have only a flag. Never infer their membership from today's folders.
                    for ((folder, added) in book["memberships"]?.jsonObject.orEmpty()) {
                        db.favoriteDao().deleteMembership(id, source, folder, added.jsonPrimitive.content)
                    }
                    val history = book["history"]?.jsonPrimitive?.long
                    if (history != null && db.historyDao().find(id, source)?.updatedAt == history) {
                        progress.delete(id, source)
                    }
                } else {
                    val index = if (source == SourceKeys.LOCAL) {
                        ComicChapters.Flat(kept.associateWithTo(linkedMapOf()) { comic.chapters?.chapterName(it) ?: it })
                    } else comic.chapters
                    dao.upsert(comic.copy(cover = "thumbnail", chapters = index, downloadedChapters = kept).toEntity())
                }
            }
        } catch (e: Exception) {
            rollback()
            throw e
        } finally { stage.purge() }
        old.purge()
    }
}
