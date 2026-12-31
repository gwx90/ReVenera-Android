package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference

internal enum class LayoutStatus { SHADOW_MATCH, RUST_ACTIVE, MISMATCH, UNAVAILABLE }

/** A process-wide failure leaves the existing editor, subscriptions and storage on Kotlin. */
internal class HomeLayoutRollout(
    private val native: HomeLayoutResolver,
    private val compareOn: Executor?,
    private val report: (LayoutStatus) -> Unit,
) : HomeLayoutResolver {
    private val state = AtomicReference<LayoutStatus?>()
    val status: LayoutStatus? get() = state.get()
    val disabled: Boolean get() = when (status) {
        LayoutStatus.UNAVAILABLE, LayoutStatus.MISMATCH -> true
        else -> false
    }

    override fun resolve(entries: List<HomeLayoutEntry>, config: HomeLayoutConfig): HomeLayoutDraft {
        if (disabled) return KotlinHomeLayoutResolver.resolve(entries, config)
        if (compareOn == null) {
            val result = attempt(entries, config)
            if (result == null || disabled) return KotlinHomeLayoutResolver.resolve(entries, config)
            if (state.compareAndSet(null, LayoutStatus.RUST_ACTIVE)) report(LayoutStatus.RUST_ACTIVE)
            return result
        }
        // Only immutable layout inputs cross threads. Never queue a callback into the screen or store.
        val modules = entries.toList()
        val saved = config.copy(orderedIds = config.orderedIds.toList(), hiddenIds = config.hiddenIds.toSet())
        val reference = KotlinHomeLayoutResolver.resolve(modules, saved)
        try {
            compareOn.execute {
                if (disabled) return@execute
                val actual = attempt(modules, saved) ?: return@execute
                if (actual != reference) disable(LayoutStatus.MISMATCH)
                else if (state.compareAndSet(null, LayoutStatus.SHADOW_MATCH)) report(LayoutStatus.SHADOW_MATCH)
            }
        } catch (_: RejectedExecutionException) {
            disable(LayoutStatus.UNAVAILABLE)
        }
        return reference
    }

    private fun attempt(entries: List<HomeLayoutEntry>, config: HomeLayoutConfig): HomeLayoutDraft? {
        try {
            return native.resolve(entries, config)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LinkageError) {
            // Missing native libraries, dependencies or incompatible generated bindings.
        } catch (_: Exception) {
            // UniFFI errors can contain input IDs. Only report the status.
        }
        disable(LayoutStatus.UNAVAILABLE)
        return null
    }

    private fun disable(reason: LayoutStatus) {
        while (true) {
            val previous = state.get()
            if (previous == LayoutStatus.MISMATCH || previous == LayoutStatus.UNAVAILABLE) return
            if (state.compareAndSet(previous, reason)) {
                report(reason)
                return
            }
        }
    }
}
