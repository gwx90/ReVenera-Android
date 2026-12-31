package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.model.HomeLayoutConfig.Companion.DEFAULT_B
import com.github.gwx90.revenera.core.model.HomeLayoutConfig.Companion.MAX_INSTANCES
import com.github.gwx90.revenera.core.model.HomeLayoutConfig.Companion.defaultInstanceId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

private val legacyKey = stringPreferencesKey("homeLayout")
private val instanceKey = stringPreferencesKey("homeLayoutV2")
private const val LEGACY_BYTES = 16 * 1024
private const val LEGACY_SLOTS = 64
private const val ID_BYTES = 96

// A full legacy layout may have no built-ins. Leave room for their slots and the instance metadata.
private const val LAYOUT_VERSION = 2
private const val MAX_BYTES = 64 * 1024

@Serializable
private data class Instance(val instanceId: String, val moduleId: String, val hidden: Boolean)

@Serializable
private data class Layout(val layoutVersion: Int, val instances: List<Instance>, val isCustomized: Boolean) {
    fun config(): HomeLayoutConfig {
        require(layoutVersion == LAYOUT_VERSION && instances.size <= MAX_INSTANCES)
        val order = linkedSetOf<String>()
        val hidden = mutableSetOf<String>()
        val keys = mutableSetOf<String>()
        val copies = mutableMapOf<String, String>()
        val numbers = mutableSetOf<Pair<String, Int>>()
        for ((key, id, hide) in instances) {
            require(validId(id) && keys.add(key))
            val slot = if (key == defaultInstanceId(id)) id else {
                val copy = "@$key"
                val number = requireNotNull(HomeLayoutConfig.copyNumber(copy))
                require(isCustomized && validExternalId(id) && numbers.add(id to number))
                copies[copy] = id
                copy
            }
            require(order.add(slot))
            if (hide) hidden.add(slot)
        }
        return HomeLayoutConfig(orderedIds = order.toList(), hiddenIds = hidden, isCustomized = isCustomized,
            copies = copies)
    }
}

private fun validId(id: String) = id.isNotBlank() && id.fitsUtf8(ID_BYTES)

private fun HomeLayoutConfig.encode(): String {
    require(schemaVersion == HomeLayoutConfig.SCHEMA_VERSION)
    require(orderedIds.size <= MAX_INSTANCES && hiddenIds.size <= MAX_INSTANCES)
    val ids = orderedIds.toMutableSet().apply { addAll(hiddenIds) }
    require(ids.size <= MAX_INSTANCES && ids.all(::validId))
    val slots = ids.map { Instance(instanceId(it), copies[it] ?: it, it in hiddenIds) }
    val layout = Layout(LAYOUT_VERSION, slots, isCustomized)
    require(layout.config().copies == copies)
    return Json.encodeToString(layout).also { require(it.fitsUtf8(MAX_BYTES)) }
}

private fun decode(raw: String): HomeLayoutConfig? {
    if (!raw.fitsUtf8(MAX_BYTES)) return null
    return try {
        Json.decodeFromString<Layout>(raw).config()
    } catch (_: IllegalArgumentException) {
        null
    }
}

// Keep the v1 limits and field types. Never convert a fallback view into a successful migration.
private fun legacy(raw: String?, forWrite: Boolean = false): HomeLayoutConfig? {
    if (raw == null) return null
    if (!raw.fitsUtf8(LEGACY_BYTES)) {
        check(!forWrite) { "已存首页布局超出读取上限" }
        return null
    }
    return try {
        val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return null
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.takeUnless { it.isString } ?: return null
        if (version.intOrNull != 1) {
            check(!forWrite || version.intOrNull == 0) { "首页布局来自更高版本，无法覆盖" }
            return null
        }
        fun ids(name: String): List<String> {
            val array = requireNotNull(obj[name] as? JsonArray)
            require(array.size <= LEGACY_SLOTS)
            return array.map {
                require(it is JsonPrimitive && it.isString && validId(it.content))
                it.content
            }
        }
        val customized = (obj["isCustomized"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            ?: return null
        val order = ids("orderedIds").toMutableSet()
        val hidden = ids("hiddenIds").toSet()
        order.addAll(hidden)
        require(order.size <= LEGACY_SLOTS)
        HomeLayoutConfig(orderedIds = order.toList(), hiddenIds = hidden, isCustomized = customized)
    } catch (_: IllegalArgumentException) {
        null
    }
}

internal fun DataStore<Preferences>.homeLayouts(): Flow<HomeLayoutConfig> =
    data.map { it[instanceKey] to it[legacyKey] }.distinctUntilChanged().map { (current, old) ->
        if (current != null) return@map decode(current) ?: DEFAULT_B
        val saved = legacy(old) ?: return@map DEFAULT_B
        // Other readers, a settings toggle or a downgrade can win between the read and this transaction.
        val after = edit { prefs ->
            if (prefs[instanceKey] == null) {
                val latest = if (prefs[legacyKey] == old) saved else legacy(prefs[legacyKey])
                if (latest != null) prefs[instanceKey] = latest.encode()
            }
            currentCoroutineContext().ensureActive()
        }
        after[instanceKey]?.let(::decode) ?: DEFAULT_B
    }.distinctUntilChanged()

internal suspend fun DataStore<Preferences>.saveLayout(expected: HomeLayoutConfig, next: HomeLayoutConfig) {
    edit { prefs ->
        val raw = prefs[instanceKey]
        val current = if (raw == null) legacy(prefs[legacyKey], forWrite = true) ?: DEFAULT_B
            else checkNotNull(decode(raw)) { "首页布局来自更高版本或已损坏，无法覆盖" }
        check(current == expected) { "首页布局已更改，请重新编辑" }
        // Only v2 is writable. An old APK keeps its exact pre-upgrade snapshot under the original key.
        prefs[instanceKey] = next.encode()
        currentCoroutineContext().ensureActive()
    }
}
