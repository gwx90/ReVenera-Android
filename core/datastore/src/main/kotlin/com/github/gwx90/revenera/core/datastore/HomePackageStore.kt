package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.github.gwx90.revenera.core.datastore.di.HomePackagePreferences
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import java.io.InputStream
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The review owns a snapshot of the verified bytes. Never reopen a document after user consent. */
class HomePackageReview internal constructor(
    val manifest: HomeManifest,
    val fingerprint: String,
    val previous: InstalledHomePackage?,
    internal val archive: String,
    internal val expectedRevision: String?,
) {
    val needsTrust get() = expectedRevision == null
}

@ConsistentCopyVisibility
data class InstalledHomePackage internal constructor(
    val manifest: HomeManifest,
    val fingerprint: String,
    val enabled: Boolean,
    // Default instance only. Absent = denied. A non-source permission has an explicit null value.
    val grants: Map<String, String?>,
    internal val revision: String,
    internal val instances: Map<String, HomeInstanceConfig>,
) {
    private val defaultId = HomeLayoutConfig.defaultInstanceId(manifest.pluginId)
    private val unconfigured by lazy { manifest.initialConfiguration(emptyMap()) }
    private val primary by lazy { if (grants.isEmpty()) unconfigured else manifest.initialConfiguration(grants) }

    fun configuration(instanceId: String): HomeInstanceConfig {
        val chosen = instances[instanceId] ?: return if (instanceId == defaultId) primary else unconfigured
        // The package settings dialog remains the authority for default-instance grants.
        if (instanceId != defaultId) return chosen
        return chosen.copy(granted = chosen.providerId in grants && grants[chosen.providerId] == chosen.sourceKey)
    }

    fun permits(version: String, instanceId: String, providerId: String, permission: String, sourceKey: String?): Boolean {
        if (!enabled || version != manifest.pluginVersion) return false
        val config = configuration(instanceId)
        return config.granted && config.providerId == providerId && config.sourceKey == sourceKey &&
            manifest.providers.any { it.providerId == providerId && it.permission == permission }
    }
}

private val catalogKey = stringPreferencesKey("homePackages")
private const val FORMAT = 1
private const val MAX_INSTALLED = 32
private const val MAX_PUBLISHER_PINS = 128

@Serializable
private data class Record(
    val revision: String,
    val fingerprint: String,
    val version: String,
    val digest: String,
    val archive: String?,
    val enabled: Boolean,
    val grants: Map<String, String?>,
    val instances: Map<String, HomeInstanceConfig> = emptyMap(),
)

@Serializable
private data class Catalog(val format: Int, val records: Map<String, Record>)

private fun Preferences.catalog(): Map<String, Record> {
    val raw = this[catalogKey] ?: return emptyMap()
    val catalog = Json.decodeFromString<Catalog>(raw)
    checkPackage(catalog.format == FORMAT, "模块记录来自更高版本，无法修改")
    return catalog.records
}

private fun validateGrants(manifest: HomeManifest, grants: Map<String, String?>, sources: Set<String>?) {
    val providers = manifest.providers.associateBy { it.providerId }
    for ((id, source) in grants) {
        val provider = providers[id] ?: throw HomePackageProblem("模块没有声明该数据权限")
        if (provider.needsSource) {
            checkPackage(!source.isNullOrBlank() && source.fitsUtf8(128) && (sources == null || source in sources),
                "请选择已启用的漫画源")
        } else checkPackage(source == null, "此权限不接受漫画源")
    }
}

private fun validateInstance(
    manifest: HomeManifest, instanceId: String, config: HomeInstanceConfig, sources: Set<String>?,
) {
    checkPackage(instanceId == HomeLayoutConfig.defaultInstanceId(manifest.pluginId) ||
        HomeLayoutConfig.copyNumber("@$instanceId") != null, "模块实例标识无效")
    checkPackage(manifest.accepts(config), "该模块不支持所选数据或视图")
    val provider = manifest.providers.first { it.providerId == config.providerId }
    val source = config.sourceKey
    checkPackage(source == null || (provider.needsSource && source.isNotBlank() && source.fitsUtf8(128)),
        "漫画源选择无效")
    checkPackage(config.period == null || (source != null && config.period.isNotBlank() && config.period.fitsUtf8(128)),
        "排行周期无效")
    if (config.granted) validateGrants(manifest, mapOf(config.providerId to source), sources)
}

private fun Map<String, HomeInstanceConfig>.withApprovals(
    id: String, grants: Map<String, String?>, revokeCopies: Boolean,
): Map<String, HomeInstanceConfig> {
    val defaultId = HomeLayoutConfig.defaultInstanceId(id)
    return mapValues { (slot, config) ->
        when {
            slot == defaultId && config.providerId in grants -> {
                val source = grants[config.providerId]
                config.copy(sourceKey = source, period = config.period.takeIf { source == config.sourceKey })
            }
            revokeCopies -> config.copy(granted = false)
            else -> config
        }
    }
}

private fun Map<String, Record>.installedPackages(): List<InstalledHomePackage> = mapNotNull { (id, row) ->
    val bytes = row.archive ?: return@mapNotNull null
    val verified = verifyPackage(Base64.getDecoder().decode(bytes))
    checkPackage(verified.manifest.pluginId == id && verified.fingerprint == row.fingerprint &&
        verified.manifest.pluginVersion == row.version && verified.digest == row.digest)
    validateGrants(verified.manifest, row.grants, null)
    checkPackage(row.instances.size <= HomeLayoutConfig.MAX_INSTANCES)
    row.instances.forEach { (key, config) -> validateInstance(verified.manifest, key, config, null) }
    InstalledHomePackage(verified.manifest, row.fingerprint, row.enabled, row.grants, row.revision, row.instances)
}.sortedBy { it.manifest.pluginId }

// Valid version components have no leading zeroes. Compare by length first to avoid integer overflow.
private fun compareVersions(candidate: String, current: String): Int {
    for ((a, b) in candidate.split('.').zip(current.split('.'))) {
        if (a.length != b.length) return a.length.compareTo(b.length)
        if (a != b) return a.compareTo(b)
    }
    return 0
}

private fun Map<String, Record>.checkCandidate(candidate: VerifiedPackage): InstalledHomePackage? {
    val manifest = candidate.manifest
    val id = manifest.pluginId
    val pin = this[id]
    if (pin != null) {
        checkPackage(pin.fingerprint == candidate.fingerprint, "同名模块的发布者指纹不一致")
        val order = compareVersions(manifest.pluginVersion, pin.version)
        checkPackage(order > 0 || (order == 0 && pin.archive == null && pin.digest == candidate.digest),
            "版本过旧、已安装或同版本内容不一致")
    }
    val installed = installedPackages()
    val previous = installed.singleOrNull { it.manifest.pluginId == id }
    checkPackage((pin != null || size < MAX_PUBLISHER_PINS) && (previous != null || installed.size < MAX_INSTALLED),
        "本机模块数量已达上限")
    val ids = manifest.identities.toSet()
    checkPackage(installed.none { it !== previous && it.manifest.identities.any(ids::contains) },
        "模块标识与已安装的模块冲突")
    return previous
}

@Singleton
class HomePackageStore @Inject constructor(
    @HomePackagePreferences private val data: DataStore<Preferences>,
) {
    val installed = data.data.map { it.catalog().installedPackages() }.flowOn(Dispatchers.Default)

    suspend fun review(input: InputStream, replacing: InstalledHomePackage? = null): HomePackageReview {
        val bytes = input.readNBytes(MAX_RVP_BYTES + 1)
        val candidate = verifyPackage(bytes)
        val records = data.data.first().catalog()
        val previous = records.checkCandidate(candidate)
        if (replacing != null) checkPackage(replacing == previous, "请选择当前模块的更新包，或重新打开模块信息")
        return HomePackageReview(candidate.manifest, candidate.fingerprint, previous,
            Base64.getEncoder().encodeToString(bytes), records[candidate.manifest.pluginId]?.revision)
    }

    suspend fun install(
        review: HomePackageReview, confirmPublisher: Boolean, grants: Map<String, String?> = emptyMap(),
        sources: Set<String> = emptySet(),
    ) {
        checkPackage(!review.needsTrust || confirmPublisher, "请先核对发布者指纹")
        val candidate = verifyPackage(Base64.getDecoder().decode(review.archive))
        checkPackage(candidate.manifest == review.manifest && candidate.fingerprint == review.fingerprint)
        val approval = grants.toMap()
        validateGrants(candidate.manifest, approval, sources)
        val manifest = candidate.manifest
        update(manifest.pluginId, review.expectedRevision) { records ->
            val previous = records.checkCandidate(candidate)
            checkPackage(previous?.enabled != false || approval.isEmpty(), "停用的模块无法授权")
            // The same local IDs can be reused for a different capability by a later version.
            val retained = previous?.let { old ->
                val providers = old.manifest.providers.intersect(manifest.providers.toSet()).map { it.providerId }
                val components = old.manifest.components.intersect(manifest.components.toSet()).map { it.componentId }
                old.instances.filterValues { it.providerId in providers && it.componentId in components }
            }.orEmpty().withApprovals(manifest.pluginId, approval, revokeCopies = true)
            Record(UUID.randomUUID().toString(), candidate.fingerprint, manifest.pluginVersion, candidate.digest,
                review.archive, previous?.enabled ?: true, approval, retained)
        }
    }

    suspend fun configure(
        expected: InstalledHomePackage, enabled: Boolean, grants: Map<String, String?>,
        sources: Set<String> = emptySet(),
    ) {
        val id = expected.manifest.pluginId
        val approval = if (enabled) grants.toMap() else emptyMap()
        update(id, expected.revision) { records ->
            val current = records.getValue(id)
            val verified = verifyPackage(Base64.getDecoder().decode(checkNotNull(current.archive)))
            validateGrants(verified.manifest, approval, sources)
            current.copy(revision = UUID.randomUUID().toString(), enabled = enabled, grants = approval,
                instances = current.instances.withApprovals(id, approval, revokeCopies = !enabled))
        }
    }

    suspend fun configureInstance(
        expected: InstalledHomePackage, instanceId: String, config: HomeInstanceConfig, sources: Set<String> = emptySet(),
    ) {
        val id = expected.manifest.pluginId
        update(id, expected.revision) { records ->
            val current = records.getValue(id)
            checkPackage(current.enabled, "模块已停用")
            val verified = verifyPackage(Base64.getDecoder().decode(checkNotNull(current.archive)))
            validateInstance(verified.manifest, instanceId, config, sources)
            val primary = instanceId == HomeLayoutConfig.defaultInstanceId(id)
            val grants = when {
                !primary -> current.grants
                config.granted -> mapOf(config.providerId to config.sourceKey)
                else -> emptyMap()
            }
            // Never persist the same permission in two places.
            val binding = if (primary) config.copy(granted = false) else config
            val instances = current.instances + (instanceId to binding)
            checkPackage(instances.size <= HomeLayoutConfig.MAX_INSTANCES, "模块实例数量已达上限")
            current.copy(revision = UUID.randomUUID().toString(), grants = grants, instances = instances)
        }
    }

    /** Called only for removals in a committed layout. Hiding an instance preserves its choices. */
    suspend fun removeInstances(id: String, instanceIds: Set<String>) {
        if (instanceIds.isEmpty()) return
        data.edit { prefs ->
            val records = prefs.catalog()
            val current = records[id] ?: return@edit
            val grants = if (HomeLayoutConfig.defaultInstanceId(id) in instanceIds) emptyMap() else current.grants
            val instances = current.instances - instanceIds
            if (instances == current.instances && grants == current.grants) return@edit
            val next = current.copy(revision = UUID.randomUUID().toString(), instances = instances, grants = grants)
            prefs[catalogKey] = Json.encodeToString(Catalog(FORMAT, records + (id to next)))
            currentCoroutineContext().ensureActive()
        }
    }

    suspend fun uninstall(expected: InstalledHomePackage) {
        val id = expected.manifest.pluginId
        update(id, expected.revision) { records ->
            // Retain publisher and version continuity even across uninstall. No package data or grants survive.
            records.getValue(id).copy(revision = UUID.randomUUID().toString(), archive = null,
                enabled = false, grants = emptyMap(), instances = emptyMap())
        }
    }

    private suspend fun update(id: String, expected: String?, change: (Map<String, Record>) -> Record) {
        data.edit { prefs ->
            val records = prefs.catalog()
            checkPackage(records[id]?.revision == expected, "模块已更改，请重新查看后再试")
            val next = records + (id to change(records))
            prefs[catalogKey] = Json.encodeToString(Catalog(FORMAT, next))
            currentCoroutineContext().ensureActive()
        }
    }
}
