package com.github.gwx90.revenera.feature.library.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A list-local receipt. Pending entries never keep a screen or its grid state alive. */
class UndoAnchor internal constructor(
    val firstKey: String,
    internal val restored: MutableSharedFlow<String>,
    internal val removalKey: String = firstKey,
) {
    /** Image favorites hide individual pages but anchor their containing book. */
    fun forPage(pageKey: String) = UndoAnchor(firstKey, restored, pageKey)
}

/** One process-wide undo stack. Only views of the same collection share hidden rows. */
class RemovalController(private val target: Target = Target.HISTORY) {
    enum class Target {
        HISTORY, SHELF, FAVORITES, NETWORK, IMAGES;

        internal val masked = MutableStateFlow(emptySet<String>())
        internal val writes = Mutex()
    }

    internal data class Countdown(val count: Int, val started: Long, val duration: Long)

    private class Entry(
        val target: Target,
        val keys: MutableSet<String>,
        val duration: Long,
        val restore: suspend () -> Unit,
        val anchor: UndoAnchor?,
    ) {
        val started = System.nanoTime()
        lateinit var timer: Job
    }

    private companion object {
        val pending = mutableListOf<Entry>()
        val top = MutableStateFlow<Countdown?>(null)
        val failure = MutableStateFlow<String?>(null)

        fun publish() {
            top.value = pending.lastOrNull()?.let { Countdown(pending.size, it.started, it.duration) }
        }
    }

    val hidden = target.masked.asStateFlow()
    internal val countdown get() = top
    internal val error get() = failure

    fun stage(
        keys: Set<String>,
        timeoutMillis: Long,
        undo: suspend () -> Unit = {},
        anchor: UndoAnchor? = null,
        commit: suspend (Set<String>) -> Unit,
    ): Boolean {
        val entry = Entry(target, keys.toMutableSet(), timeoutMillis, undo, anchor)
        synchronized(pending) {
            if (keys.isEmpty() || keys.any { it in hidden.value }) return false
            entry.timer = CoroutineScope(Dispatchers.Main.immediate).launch(start = CoroutineStart.LAZY) {
                delay(timeoutMillis)
                target.writes.withLock {
                    synchronized(pending) {
                        if (!pending.remove(entry)) return@launch
                        publish()
                    }
                    finish(entry, "删除失败") { commit(entry.keys) }
                }
            }
            pending.add(entry)
            target.masked.value += keys
            publish()
        }
        entry.timer.start()
        return true
    }

    /** Serialize replacement with expiry, including a write of an identical snapshot. */
    suspend fun replace(write: suspend () -> Set<String>) = target.writes.withLock {
        withContext(NonCancellable) {
            val changed = write()
            synchronized(pending) {
                if (changed.none { it in hidden.value }) return@synchronized
                pending.removeAll { entry ->
                    if (entry.target != target || !entry.keys.removeAll(changed)) return@removeAll false
                    if (entry.keys.isNotEmpty()) return@removeAll false
                    entry.timer.cancel()
                    true
                }
                target.masked.value -= changed
                publish()
            }
        }
    }

    internal fun undo() {
        val entry = synchronized(pending) {
            val last = pending.lastOrNull() ?: return
            if ((System.nanoTime() - last.started) / 1_000_000 >= last.duration) return
            pending.removeAt(pending.lastIndex)
            last.timer.cancel()
            publish()
            last
        }
        CoroutineScope(Dispatchers.Main.immediate).launch {
            finish(entry, "撤销失败") {
                entry.restore()
                entry.anchor?.let { if (it.removalKey in entry.keys) it.restored.tryEmit(it.firstKey) }
            }
        }
    }

    private suspend fun finish(entry: Entry, message: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
            failure.value = message
        } finally {
            synchronized(pending) { entry.target.masked.value -= entry.keys }
        }
    }
}
