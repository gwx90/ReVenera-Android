package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class EditPhase { VIEWING, EDITING, SAVING, CONFLICT, READ_ONLY }

internal data class HomeLayoutState(
    val registry: HomeModuleRegistry,
    val saved: HomeLayoutConfig? = null,
    val expected: HomeLayoutConfig? = null,
    val draft: HomeLayoutDraft? = null,
    val phase: EditPhase = EditPhase.VIEWING,
    val message: String? = null,
) {
    val readFailed get() = saved == null && message != null
    val navigationBlocked get() = phase == EditPhase.SAVING
    // Recheck the current immutable state on every action without resolving the whole layout for every card.
    val visiblePackages by lazy { registry.visiblePackages(saved) }
}

/** Owned by HomeViewModel. Store emissions update the preview baseline only on explicit user action. */
internal class HomeLayoutEditor(
    private val catalog: HomeModuleCatalog,
    private val store: ImplicitDataStore,
    private val scope: CoroutineScope,
) {
    private val current = MutableStateFlow(HomeLayoutState(catalog.initial))
    val state = current.asStateFlow()

    init {
        observeLayout()
        scope.launch {
            catalog.registries.collect { registry ->
                // Publish availability and its draft together. Do not replace the edit baseline
                // or re-read the persisted order while the user is dragging a module.
                current.update { old ->
                    if (old.registry === registry) old else old.copy(registry = registry,
                        draft = old.draft?.let { if (it.canSave) registry.resolveInstances(it.toConfig()) else it })
                }
            }
        }
    }

    fun retryRead() {
        val failed = current.value
        if (failed.readFailed && current.compareAndSet(failed, failed.copy(message = null))) {
            observeLayout()
        }
    }

    private fun observeLayout() {
        scope.launch {
            try {
                store.homeLayout.collect { saved ->
                    ensureActive()
                    current.update { it.copy(saved = saved) }
                }
            } catch (_: IOException) {
                ensureActive()
                current.update { it.copy(message = "首页布局读取失败") }
            }
        }
    }

    fun begin() = current.update { old ->
        val saved = old.saved ?: return@update old
        if (old.phase != EditPhase.VIEWING) old
        else old.copy(expected = saved, draft = old.registry.resolveInstances(saved), phase = EditPhase.EDITING, message = null)
    }

    fun edit(change: (HomeLayoutDraft) -> HomeLayoutDraft) = current.update { old ->
        if (old.phase != EditPhase.EDITING || old.draft == null) old
        else old.copy(draft = change(old.draft), message = null)
    }

    fun discard() = current.update { if (it.navigationBlocked) it else HomeLayoutState(it.registry, saved = it.saved) }

    fun dismissMessage() = current.update { if (it.saved != null) it.copy(message = null) else it }

    /** After a CAS conflict the user chooses between reloading and explicitly reapplying this draft. */
    fun resolveConflict(keepDraft: Boolean) = current.update { old ->
        val latest = old.saved ?: return@update old
        if (old.phase != EditPhase.CONFLICT || latest == old.expected) old
        else old.copy(expected = latest, draft = if (keepDraft) old.draft else old.registry.resolveInstances(latest),
            phase = EditPhase.EDITING, message = null)
    }

    fun save(): Job? {
        val edit = current.value
        val expected = edit.expected ?: return null
        val draft = edit.draft ?: return null
        if (edit.phase != EditPhase.EDITING) return null
        if (!draft.canSave || expected.schemaVersion > HomeLayoutConfig.SCHEMA_VERSION) {
            current.compareAndSet(edit, edit.copy(phase = EditPhase.READ_ONLY, message = "首页布局来自更高版本，无法覆盖"))
            return null
        }
        if (!current.compareAndSet(edit, edit.copy(phase = EditPhase.SAVING, message = null))) return null
        return scope.launch {
            try {
                ensureActive()
                val next = draft.toConfig()
                try {
                    store.saveHomeLayout(expected, next)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (rejected: IllegalStateException) {
                    // Future/oversized payloads are deliberately opaque on read (display fallback B).
                    val latest = store.homeLayout.first()
                    ensureActive()
                    val phase = if (latest != expected) EditPhase.CONFLICT else EditPhase.READ_ONLY
                    current.update { it.copy(saved = latest, phase = phase, message = rejected.message) }
                    return@launch
                }
                ensureActive()
                // Do not revoke grants for a preview, a cancelled edit or a failed layout write.
                val warning = try {
                    catalog.removeInstances(expected, next)
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "首页已保存，移除的实例配置未能清除，请在模块设置中停用该包以撤销授权"
                }
                current.update { HomeLayoutState(it.registry, saved = next, message = warning) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                current.update { it.copy(phase = EditPhase.EDITING, message = "保存首页布局失败，请重试") }
            } finally {
                current.update { if (it.navigationBlocked) it.copy(phase = EditPhase.EDITING) else it }
            }
        }
    }
}
