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
    // Absent = denied. Only a non-source permission may have an explicit null value.
    val grants: Map<String, String?>,
    internal val revision: String,
) {
    fun permits(version: String, instanceId: String, providerId: String, permission: String, sourceKey: String?): Boolean =
        enabled && version == manifest.pluginVersion && instanceId == HomeLayoutConfig.defaultInstanceId(manifest.pluginId) &&
            providerId in grants && grants[providerId] == sourceKey &&
            manifest.providers.any { it.providerId == providerId && it.permission == permission }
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

private fun Map<String, Record>.installedPackages(): List<InstalledHomePackage> = mapNotNull { (id, row) ->
    val bytes = row.archive ?: return@mapNotNull null
    val verified = verifyPackage(Base64.getDecoder().decode(bytes))
    checkPackage(verified.manifest.pluginId == id && verified.fingerprint == row.fingerprint &&
        verified.manifest.pluginVersion == row.version && verified.digest == row.digest)
    validateGrants(verified.manifest, row.grants, null)
    InstalledHomePackage(verified.manifest, row.fingerprint, row.enabled, row.grants, row.revision)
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
            Record(UUID.randomUUID().toString(), candidate.fingerprint, manifest.pluginVersion, candidate.digest,
                review.archive, previous?.enabled ?: true, approval)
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
            current.copy(revision = UUID.randomUUID().toString(), enabled = enabled, grants = approval)
        }
    }

    suspend fun uninstall(expected: InstalledHomePackage) {
        val id = expected.manifest.pluginId
        update(id, expected.revision) { records ->
            // Retain publisher and version continuity even across uninstall. No package data or grants survive.
            records.getValue(id).copy(revision = UUID.randomUUID().toString(), archive = null,
                enabled = false, grants = emptyMap())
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
