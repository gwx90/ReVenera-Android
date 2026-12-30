package com.github.gwx90.revenera.feature.follow

import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.InstalledScript
import com.github.gwx90.revenera.core.model.DynamicEntry
import com.github.gwx90.revenera.core.model.DynamicResult
import com.github.gwx90.revenera.core.model.FollowCapabilities
import com.github.gwx90.revenera.core.model.FollowScript
import com.github.gwx90.revenera.feature.details.data.call
import dagger.Lazy
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class FollowRoutes(
    val installation: String? = null,
    val capabilities: FollowCapabilities? = null,
    val scripts: Map<String, InstalledScript> = emptyMap(),
    val issues: Map<String, String> = emptyMap(),
)

/** Runs under the repository network lock. Never infer consent or removal from a partial reload. */
internal class DynamicFollowSync(
    private val implicit: ImplicitDataStore,
    private val gateway: FollowPushGateway,
    private val manager: Lazy<ComicSourceManager>,
) {
    suspend fun clear(id: String) {
        submit(id, emptyList()) {}
    }

    private suspend fun submit(
        id: String,
        entries: List<DynamicEntry>,
        registerSources: Boolean = false,
        validate: suspend () -> Unit,
    ): DynamicResult {
        check(manager.get().installedScripts.value.isComplete)
        val pending = implicit.pendingDynamicRevocation(id)
        val revision = implicit.reserveDynamicRevision(id, entries.isNotEmpty())
        validate()
        currentCoroutineContext().ensureActive()
        check(manager.get().installedScripts.value.isComplete)
        val result = gateway.syncDynamic(id, revision, entries)
        validate()
        check(result.revision == revision && result.accepted + result.issues.keys == entries.map { it.script.key }.toSet())
        val active = result.accepted.isNotEmpty() || registerSources && "source_untrusted" in result.issues.values
        implicit.confirmDynamicSnapshot(id, revision, pending, active)
        return result
    }

    suspend fun sync(
        config: FollowConfig,
        roster: FollowRoster,
        retryRejected: Boolean,
        validate: suspend () -> Unit,
    ): DynamicResult {
        val id = requireNotNull(config.installation)
        val scripts = config.snapshot.scripts
        check(config.snapshot.isComplete && scripts.keys.containsAll(config.dynamicForSync))
        val issues = mutableMapOf<String, String>()
        val entries = mutableListOf<DynamicEntry>()
        // Leave space for registration, revision and JSON framing under the relay's 96 KiB cap.
        var remaining = 96 * 1024 - 128
        val keys = if (config.registerSources) config.dynamicForSync else roster.dynamic.keys
        for (key in keys) {
            val script = scripts.getValue(key)
            // A periodic pull or unrelated push must not re-register a blocked job just withdrawn.
            val previous = config.issue(key)
            if (key.length > 80 || !dynamicVersion.matches(script.version)) {
                issues[key] = "unsupported"
                continue
            }
            if (key in roster.invalid) issues[key] = "unsupported"
            else if (!retryRejected && previous != null) {
                issues[key] = previous
            }
            if (key in issues && !config.registerSources) continue
            val ids = if (key in issues) emptyList() else roster.dynamic[key]?.keys.orEmpty().toList()
            val source = checkNotNull(manager.get().find(key))
            suspend fun credential(field: String): String? {
                if (ids.isEmpty() || key !in config.credentials) return null
                return tryFollow {
                    source.call("loadData", listOf(field)) { raw ->
                        (raw as? String)?.takeIf { value -> value.length in 1..4096 && value.all { it in ' '..'~' } }
                    }
                }.getOrNull()
            }
            val entry = DynamicEntry(
                FollowScript(key, script.version, script.scriptDigest), ids,
                credential("token"), credential("cookie"),
            )
            remaining -= 160 + key.length + script.version.length + entry.ids.sumOf { it.length + 3 } +
                2 * (entry.token.orEmpty().length + entry.cookie.orEmpty().length)
            check(remaining >= 0)
            entries += entry
        }
        if (entries.isEmpty() && !implicit.hasDynamicSnapshot(id) && implicit.pendingDynamicRevocation(id) == null) {
            return DynamicResult(0, emptySet(), emptyMap(), issues)
        }
        // Each cleanup removes at least one executable job. A second script can fail during the first cleanup.
        val confirmed = mutableMapOf<String, MutableMap<String, Long>>()
        var remainingEntries: List<DynamicEntry> = entries
        while (true) {
            val result = submit(id, remainingEntries, config.registerSources, validate)
            issues += result.issues
            for ((key, changes) in result.changes) {
                if (key !in result.accepted || key in issues) continue
                val books = confirmed.getOrPut(key) { mutableMapOf() }
                for ((book, seconds) in changes) books[book] = maxOf(books[book] ?: 0L, seconds)
            }
            val blocked = remainingEntries.any {
                it.ids.isNotEmpty() && it.script.key in result.accepted && it.script.key in issues
            }
            if (!blocked) {
                return result.copy(changes = confirmed.filterKeys { it in result.accepted }, issues = issues)
            }
            remainingEntries = remainingEntries.mapNotNull { entry ->
                val key = entry.script.key
                when {
                    key !in issues -> entry
                    config.registerSources -> DynamicEntry(entry.script, emptyList())
                    else -> null
                }
            }
        }
    }
}
