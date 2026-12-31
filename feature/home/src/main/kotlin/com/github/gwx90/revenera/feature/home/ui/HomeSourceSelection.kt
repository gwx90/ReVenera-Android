package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class HomeSourceState(
    val disabled: Set<String> = emptySet(),
    val initialized: Boolean = false,
    val open: Boolean = false,
    val settling: Boolean = false,
    val message: String? = null,
)

/** One menu session owns its optimistic changes. Only dismissal can trigger a feed refresh. */
internal class HomeSourceSelection(
    private val manager: ComicSourceManager,
    private val store: ImplicitDataStore,
    private val scope: CoroutineScope,
    private val refresh: (Set<String>) -> Job,
) {
    private val current = MutableStateFlow(HomeSourceState())
    val state = current.asStateFlow()
    private val writes = Mutex()
    private val pending = mutableMapOf<String, Any>()
    private var committed = emptySet<String>()
    private var installed = emptyMap<String, ComicSource>()
    private var before = emptySet<String>()
    private var refreshDeferred = false
    val active get() = state.value.open || state.value.settling

    // A newly visible module may still need its first load even if no switches change.
    fun deferRefreshIfActive(): Boolean {
        if (!active) return false
        refreshDeferred = true
        return true
    }

    suspend fun readDisabled(): Set<String> {
        val disabled = store.disabledComicSources.first()
        currentCoroutineContext().ensureActive()
        if (!active) current.update { it.copy(disabled = disabled, initialized = true) }
        return disabled
    }

    fun open() {
        if (active) return
        installed = manager.all().associateBy { it.key }
        committed = state.value.disabled
        before = installed.keys - committed
        current.update { it.copy(open = true) }
    }

    fun dismissMessage() = current.update { it.copy(message = null) }

    fun setEnabled(key: String, enabled: Boolean): Job? {
        val source = installed[key] ?: return null
        if (!state.value.open || manager.find(key) !== source || (key !in state.value.disabled) == enabled) return null
        val token = Any()
        pending[key] = token
        current.update { it.copy(disabled = it.disabled.withEnabled(key, enabled)) }
        // Enter the mutex queue before returning, so close() also waits for the last tap.
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            writes.withLock {
                try {
                    ensureActive()
                    check(manager.find(key) === source)
                    try {
                        store.setComicSourceEnabled(key, enabled)
                    } finally {
                        // A queued old installation must not disable its replacement after uninstall cleanup.
                        if (!enabled && manager.find(key) !== source) {
                            withContext(NonCancellable) { store.setComicSourceEnabled(key, true) }
                        }
                    }
                    ensureActive()
                    check(manager.find(key) === source)
                    committed = committed.withEnabled(key, enabled)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ensureActive()
                    if (pending[key] === token) current.update {
                        it.copy(message = "无法保存漫画源「${source.name}」的开关，请重试")
                    }
                } finally {
                    if (pending[key] === token) {
                        pending.remove(key)
                        current.update { it.copy(disabled = it.disabled.withEnabled(key, key !in committed)) }
                    }
                }
            }
        }
    }

    fun close(): Job? {
        if (!state.value.open) return null
        current.update { it.copy(open = false, settling = true) }
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val settled = try {
                writes.withLock {
                    try {
                        committed = store.disabledComicSources.first()
                    } catch (_: IOException) {
                        ensureActive()
                        current.update { it.copy(message = "无法读取漫画源设置") }
                    }
                    ensureActive()
                    val enabled = manager.all().mapTo(mutableSetOf()) { it.key } - committed
                    installed = emptyMap()
                    val snapshot = committed.takeIf { enabled != before || refreshDeferred }
                    refreshDeferred = false
                    current.update { it.copy(disabled = committed, settling = false) }
                    snapshot
                }
            } catch (cancelled: CancellationException) {
                current.update { it.copy(open = true, settling = false) }
                throw cancelled
            }
            ensureActive()
            if (settled != null) refresh(settled).join()
        }
    }

    private fun Set<String>.withEnabled(key: String, enabled: Boolean) = if (enabled) this - key else this + key
}
