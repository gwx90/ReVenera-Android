package com.github.gwx90.revenera.core.storage

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.rustbridge.NativeBackupPlan
import com.github.gwx90.revenera.core.rustbridge.nativeBackupPlan
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okio.ByteString.Companion.encodeUtf8

private const val FORMAT = "reveneraAndroid"
private const val VERSION = 1
internal const val BACKUP_ZIP_LIMIT = BACKUP_TOTAL + TEXT_LIMIT

/** Serialized across startup recovery, document imports, exports and DAV transfers. */
class LibraryBackup(
    private val context: Context,
    private val db: ReVeneraDatabase,
    private val settings: AppSettingsStore,
    private val implicit: ImplicitDataStore,
    private val catalog: suspend () -> Collection<String>,
    private val afterRestore: suspend () -> Unit = {},
    /** Returns the digests actually mounted by the source manager, keyed by file name. */
    private val reload: suspend (Sequence<Pair<String, JsonObject?>>) -> Map<String, String>,
) {
    private val mutex = Mutex()
    private val sources = context.filesDir.resolve(SOURCES)
    private val root = context.noBackupFilesDir.resolve("library-restore")
    private val pending = root.resolve("pending")
    private val portablePending = root.resolve("portable-pending")
    private val portable = PortableBackup(context, db, settings)
    private val previous = root.resolve("previous")

    // Do not hold the transfer mutex while recording edits. A PUT may take longer than the debounce.
    private val edits = Mutex()
    private val restoreEpoch = MutableStateFlow(0L)

    /** Even epochs observe local writes. A restore invalidates both collectors and their queued emissions. */
    suspend fun trackChanges(ready: () -> Unit) {
        restoreEpoch.collectLatest { epoch ->
            if (epoch % 2 != 0L) return@collectLatest
            val rows = db.invalidationTracker.createFlow(
                "history", "chapter_progress", "favorite_folders", "favorite_items", "image_favorite_comics", "image_favorite_items",
            )
            var initial = true
            combine(rows, settings.syncContent) { _, _ -> Unit }.collect {
                if (initial) {
                    initial = false
                    ready()
                } else edits.withLock {
                    if (restoreEpoch.value == epoch) implicit.markWebdavUpload()
                }
            }
        }
    }

    private suspend fun <T> exclusive(block: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            recoverLocked()
            val work = root.resolve("work")
            check(work.mkdirs())
            try {
                block(work)
            } finally {
                if (!pending.exists() && !portablePending.exists()) root.deleteRecursively()
            }
        }
    }

    suspend fun recover() = withContext(Dispatchers.IO) { mutex.withLock { recoverLocked() } }

    private suspend fun recoverLocked() {
        if (!root.exists()) return
        if (portablePending.exists()) {
            val undo = previous.resolve(APP_DATA).backupObject()
            db.withTransaction {
                val rows = previous.resolve(NATIVE_DB)
                val tables = portableTables(undo["sections"]?.jsonArray?.map { it.jsonPrimitive.content }
                    ?: listOf("history", "favorites"))
                val legacy = "chapter_progress" !in rows.readOnlyDb().use { it.tables() }
                db.openHelper.writableDatabase.replaceRows(rows,
                    if (legacy) tables - "chapter_progress" else tables,
                ) {}
                for (id in undo.getValue("tasks").jsonArray) db.downloadTaskDao().delete(id.jsonPrimitive.content)
                settings.applyPortable(undo.str("pending"), undo["plans"]?.jsonPrimitive?.content) { it.mergePortable(undo, emptyMap(), rollback = true) }
            }
            check(portablePending.delete())
        }
        if (pending.exists()) {
            val snapshot = previous.resolve(APP_DATA).backupObject()
            val rows = previous.resolve(NATIVE_DB)
            val rollback = rollbackPlan(snapshot, rows)
            db.withTransaction {
                db.openHelper.writableDatabase.replaceRows(rows, rollback.tables.toSet()) {}
            }
            restoreExternal(snapshot, rollback)
            if (snapshot["hadUpload"]?.jsonPrimitive?.boolean == true && implicit.webdavPendingUpload.first() == null) {
                implicit.markWebdavUpload()
            }
            check(pending.delete())
        }
        check(root.deleteRecursively())
    }

    internal suspend fun <T> exportTo(write: suspend (File) -> T) = exclusive { work -> write(archive(work, null)) }

    suspend fun export(): Uri = exportTo { file ->
        val job = currentCoroutineContext().job
        publish(context.contentResolver, "${System.currentTimeMillis() / 1000}.venera", "application/zip", false, job::ensureActive) {
            file.inputStream().use { input -> input.transfer(it, BACKUP_ZIP_LIMIT, checkActive = job::ensureActive) }
        }
    }

    internal suspend fun portableContent(): String = exclusive { portable.content() }

    suspend fun exportPortable(): Uri = exclusive {
        val bytes = portable.content().toByteArray()
        val job = currentCoroutineContext().job
        publish(context.contentResolver, "ReVenera-${System.currentTimeMillis()}.json", "application/json", false, job::ensureActive) {
            it.write(bytes)
        }
    }

    suspend fun pullPortable(client: WebDavClient): PortablePreview = exclusive { work ->
        val (bytes, tag) = client.pullLibrary()
        bytes.inputStream().use { portable.inspect(it, work, tag) }
    }

    suspend fun pushPortable(client: WebDavClient, replacement: PortableReplacement?): Unit = exclusive {
        client.pushLibrary(portable.content(replacement).toByteArray(), replacement?.tag.orEmpty())
        Unit
    }

    suspend fun inspectPortable(input: InputStream): PortablePreview = exclusive { portable.inspect(input, it) }

    suspend fun applyPortable(plan: PortablePreview): PortableReplacement? = exclusive {
        val replacement = plan.replacement()
        try {
            portable.apply(plan, previous, portablePending)
            replacement
        } catch (failure: Throwable) {
            if (portablePending.exists()) withContext(NonCancellable) { recoverLocked() }
            throw failure
        }
    }

    suspend fun import(input: InputStream, pica: Boolean): Unit = exclusive { work ->
        val file = work.resolve("backup.zip")
        val job = currentCoroutineContext().job
        file.outputStream().use { input.transfer(it, BACKUP_ZIP_LIMIT, checkActive = job::ensureActive) }
        restore(work, file, pica, null)
    }

    suspend fun sync(client: WebDavClient, action: SyncAction): SyncResult = exclusive { work ->
        // A deferred upload may have waited behind a manual transfer or import that cleared its token.
        if (action == SyncAction.AUTO && implicit.webdavPendingUpload.first() == null) return@exclusive SyncResult.CURRENT
        val local = settings.current().dataVersion
        val remote = client.list()
        val latest = remote.maxByOrNull { it.version }
        val revision = implicit.webdavPendingUpload.first()
        val cleanStartup = action == SyncAction.STARTUP && revision == null
        when {
            action == SyncAction.TEST -> SyncResult.CONNECTED
            latest != null && latest.version > local -> {
                if (action != SyncAction.DOWNLOAD && !cleanStartup) return@exclusive SyncResult.NEWER_REMOTE
                val file = work.resolve("remote.zip")
                client.download(latest, file)
                if (restore(work, file, false, latest.version, automatic = action == SyncAction.STARTUP)) {
                    SyncResult.DOWNLOADED
                } else SyncResult.NEWER_REMOTE
            }
            action == SyncAction.DOWNLOAD || cleanStartup && latest?.version == local -> SyncResult.CURRENT
            else -> {
                val next = Math.addExact(local, 1)
                val file = archive(work, next)
                val uploaded = client.upload(next, file)
                settings.update { it.copy(dataVersion = maxOf(it.dataVersion, next)) }
                implicit.confirmWebdavUpload(revision)
                client.prune(remote, uploaded)
                SyncResult.UPLOADED
            }
        }
    }

    private suspend fun archive(work: File, remoteVersion: Int?): File {
        val job = currentCoroutineContext().job
        val data = settings.backupSnapshot()
        val remote = remoteVersion != null
        val plan = checkNotNull(nativeBackupPlan(VERSION, backupTables.keys.toList(), remote, emptyList(), emptyList()))
        db.withTransaction {
            db.openHelper.writableDatabase.snapshotRows(work.resolve(NATIVE_DB), plan.tables.toSet(), job::ensureActive)
        }
        val meta = buildJsonObject {
            data.forEach { (key, value) -> put(key, value) }
            put(FORMAT, VERSION)
            if (remoteVersion != null) put("dataVersion", remoteVersion)
        }
        work.resolve(APP_DATA).store(meta)
        val target = work.resolve("native.venera")
        BackupBudget(job::ensureActive).pack(work, sources, remote, target)
        require(target.length() <= BACKUP_ZIP_LIMIT)
        return target
    }

    private suspend fun restore(
        work: File, file: File, pica: Boolean, remoteVersion: Int?, automatic: Boolean = false,
    ): Boolean {
        val job = currentCoroutineContext().job
        val remote = remoteVersion != null
        BackupBudget(job::ensureActive).unpack(file, work, remote)
        val scripts = work.resolve(SOURCES)
        val data = work.resolve(APP_DATA).takeIf { it.exists() }?.backupObject() ?: JsonObject(emptyMap())
        val rows = work.resolve(NATIVE_DB)
        val version = if (rows.exists()) {
            requireNotNull(data[FORMAT]?.jsonPrimitive?.int) { "无法识别的原生备份版本" }
        } else {
            require(FORMAT !in data)
            LegacyBackup(LegacySourceKeys(catalog(), scripts), pica, db.openHelper.writableDatabase, job::ensureActive)
                .convert(work)
            null
        }
        val incoming = scripts.sourceFiles()
        val existing = incoming.mapNotNull { item ->
            val current = sources.resolve(item.name)
            require(!Files.isSymbolicLink(current.toPath()) && (!current.exists() || current.isFile))
            item.name.takeIf { current.isFile }
        }
        val plan = requireNotNull(nativeBackupPlan(version, rows.readOnlyDb().use { it.tables().toList() },
            remote, incoming.map { it.name }, existing)) { "无法识别的备份版本或数据表" }
        val tables = plan.tables.toSet()
        val changes = incoming.filter { it.extension == "data" }
        val expectedScripts = mutableMapOf<String, String>()
        for (item in incoming) {
            job.ensureActive()
            if (item.extension == "data") item.backupObject()
            else expectedScripts[item.name] = item.backupText().encodeUtf8().sha256().hex()
        }
        val current = settings.current()
        val dataVersion = (data["dataVersion"] ?: data["settings"]?.jsonObject?.get("dataVersion"))?.jsonPrimitive?.int
        if (remoteVersion != null) {
            require(remoteVersion > current.dataVersion && (dataVersion == null || dataVersion == remoteVersion)) { "远端版本不一致" }
        }
        val before = settings.backupSnapshot()
        val old = previous.resolve(SOURCES)
        check(old.mkdirs())
        for (name in plan.replace) {
            job.ensureActive()
            copySource(sources.resolve(name), old.resolve(name), job)
        }
        previous.resolve("added.json").store(JsonArray(plan.add.map(::JsonPrimitive)))
        val revision = edits.withLock {
            // A local edit during GET or validation must also veto an unattended replacement.
            val latest = implicit.webdavPendingUpload.first()
            if (automatic && latest != null) return false
            restoreEpoch.value++
            latest
        }
        try {
            // Only the private undo journal carries pending bookmarks and the
            // exact projection to validate before replay after a restart.
            val bookmarks = if ("history" in tables) settings.pendingBookmarks() else null
            // Even an older archive can clear the child rows through the book FK.
            val undoTables = if ("history" in tables && "chapter_progress" !in tables) {
                plan.tables.toMutableList().apply { add(1, "chapter_progress") }
            } else plan.tables
            previous.resolve(APP_DATA).store(buildJsonObject {
                before.forEach { (key, value) -> put(key, value) }
                put("dataVersion", current.dataVersion)
                put("hadUpload", revision != null)
                put("tables", JsonArray(undoTables.map(::JsonPrimitive)))
                put("replace", JsonArray(plan.replace.map(::JsonPrimitive)))
                if (bookmarks != null) put("pendingBookmarks", bookmarks)
            })
            db.withTransaction {
                val database = db.openHelper.writableDatabase
                database.snapshotRows(previous.resolve(NATIVE_DB), undoTables.toSet(), job::ensureActive)
                database.replaceRows(rows, tables, native = version != null, check = job::ensureActive)
                job.ensureActive()
                check(pending.createNewFile())
                if (incoming.isNotEmpty()) {
                    sources.mkdirs()
                    for (item in incoming) {
                        job.ensureActive()
                        Files.move(item.toPath(), sources.resolve(item.name).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                }
                settings.restoreSnapshot(data, remoteVersion, if ("history" in tables) "" else null)
                job.ensureActive()
            }
            if (incoming.isNotEmpty()) {
                val mounted = reload(changes.asSequence().map {
                    job.ensureActive()
                    it.nameWithoutExtension to sources.resolve(it.name).backupObject()
                })
                if (expectedScripts.any { (name, digest) -> mounted[name] != digest }) {
                    throw BackupProblem("备份中的漫画源未能载入，请检查脚本和已安装源的版本")
                }
            }
            job.ensureActive()
            afterRestore()
            implicit.confirmWebdavUpload(revision)
            job.ensureActive()
            check(pending.delete())
            return true
        } catch (failure: Throwable) {
            // A reload can fail after Room committed. The restart path and cancellation use the same undo log.
            if (pending.exists()) withContext(NonCancellable) { recoverLocked() }
            throw failure
        } finally {
            restoreEpoch.value++
        }
    }

    private fun rollbackPlan(snapshot: JsonObject, rows: File): NativeBackupPlan {
        val added = Json.parseToJsonElement(previous.resolve("added.json").backupText()).jsonArray
            .map { safeName(it.jsonPrimitive.content) }
        val old = previous.resolve(SOURCES).sourceFiles().map { it.name }
        val plan = checkNotNull(nativeBackupPlan(null, rows.readOnlyDb().use { it.tables().toList() },
            false, old + added, old))
        // Older journals have no explicit manifest. Never replay an incomplete
        // newer journal, even if the surviving files would be valid on their own.
        snapshot["tables"]?.jsonArray?.let { check(it.map { entry -> entry.jsonPrimitive.content } == plan.tables) }
        snapshot["replace"]?.jsonArray?.let {
            check(it.map { entry -> entry.jsonPrimitive.content }.sorted() == plan.replace.sorted())
        }
        return plan
    }

    private suspend fun restoreExternal(snapshot: JsonObject, plan: NativeBackupPlan) {
        val old = plan.replace.map { previous.resolve(SOURCES).resolve(it) }
        val removed = mutableListOf<File>()
        for (name in plan.add) {
            val dest = sources.resolve(name)
            if (dest.extension == "data") removed.add(dest)
            Files.deleteIfExists(dest.toPath())
        }
        for (item in old) {
            val temp = previous.resolve("restore.tmp")
            copySource(item, temp, currentCoroutineContext().job)
            Files.move(temp.toPath(), sources.resolve(item.name).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        }
        settings.restoreSnapshot(snapshot, snapshot.getValue("dataVersion").jsonPrimitive.int,
            snapshot["pendingBookmarks"]?.jsonPrimitive?.content)
        if (plan.add.isNotEmpty() || old.isNotEmpty()) {
            reload(removed.asSequence().map { it.nameWithoutExtension to null } +
                old.asSequence().filter { it.extension == "data" }.map { it.nameWithoutExtension to it.backupObject() })
            // The dispatcher persists an empty map while invalidating newly created session data.
            for (file in removed) Files.deleteIfExists(file.toPath())
        }
    }

    private fun copySource(src: File, dest: File, job: Job) {
        src.inputStream().use { input -> dest.outputStream().use { input.transfer(it, TEXT_LIMIT, checkActive = job::ensureActive) } }
    }

    private fun File.store(json: JsonElement) {
        val bytes = json.toString().toByteArray()
        require(bytes.size <= TEXT_LIMIT)
        outputStream().use { it.write(bytes); it.fd.sync() }
    }
}
