package com.github.gwx90.revenera.core.datastore

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Only fixed messages from this exception may be shown to the user. */
class HomePackageProblem internal constructor(message: String) : Exception(message)

internal fun checkPackage(valid: Boolean, message: String = "模块包格式不正确或文件已损坏") {
    if (!valid) throw HomePackageProblem(message)
}

@Serializable
data class HomeProvider(val providerId: String, val capability: String, val actions: List<String> = emptyList()) {
    val permission: String get() = providerRules.getValue(capability).first
    val needsSource: Boolean get() = capability == "data.source-ranking"
}

@Serializable
data class HomeComponent(val componentId: String, val capability: String)

/** A device-local choice for one provider and view. A saved source alone never grants access. */
@Serializable
data class HomeInstanceConfig(
    val providerId: String,
    val componentId: String,
    val sourceKey: String? = null,
    val period: String? = null,
    val granted: Boolean = false,
)

@Serializable
data class HomeManifest(
    val manifestVersion: Int,
    val pluginId: String,
    val pluginVersion: String,
    val hostApiVersion: Int,
    val requiredCapabilities: List<String>,
    val optionalCapabilities: List<String> = emptyList(),
    val providers: List<HomeProvider>,
    val components: List<HomeComponent>,
) {
    internal val identities get() = listOf(pluginId) + providers.map { it.providerId } + components.map { it.componentId }

    fun compatibleComponents(provider: HomeProvider): List<HomeComponent> =
        if (provider !in providers) emptyList() else components.filter { provider.capability in viewRules[it.capability].orEmpty() }

    internal fun accepts(config: HomeInstanceConfig): Boolean {
        val provider = providers.find { it.providerId == config.providerId } ?: return false
        return compatibleComponents(provider).any { it.componentId == config.componentId }
    }

    internal fun initialConfiguration(grants: Map<String, String?>): HomeInstanceConfig {
        // Parsing guarantees at least one compatible pair. Prefer an already approved provider on A2/A3.
        val usable = providers.filter { compatibleComponents(it).isNotEmpty() }
        val provider = usable.firstOrNull { it.providerId in grants } ?: usable.first()
        return HomeInstanceConfig(provider.providerId, compatibleComponents(provider).first().componentId,
            grants[provider.providerId], granted = provider.providerId in grants)
    }
}

// Mirror actions.json and presentation.json. Package-supplied names never become permissions.
internal val providerRules = mapOf(
    "data.recent-reading" to ("history.read" to setOf("open-details", "resume")),
    "data.shortcut-counts" to ("shortcuts.read" to setOf("open-shortcut")),
    "data.daily-recommendations" to ("recommendations.read" to setOf("open-details")),
    "data.source-ranking" to ("ranking.query" to setOf("query-ranking", "open-details")),
)
internal val viewRules = mapOf(
    "view.continue-reading" to setOf("data.recent-reading"),
    "view.action-group" to setOf("data.shortcut-counts"),
    "view.comic-carousel" to setOf("data.daily-recommendations", "data.source-ranking"),
    "view.ranked-list" to setOf("data.source-ranking"),
    "view.comic-grid" to setOf("data.recent-reading", "data.daily-recommendations", "data.source-ranking"),
)

private val externalId = Regex("""[a-z][a-z0-9_-]*(\.[a-z][a-z0-9_-]*)+""")
private val version = Regex("""(0|[1-9][0-9]*)(\.(0|[1-9][0-9]*)){2}""")

internal fun validExternalId(id: String) = id.length <= 96 && externalId.matches(id) && !id.startsWith("revenera.")

internal fun parseHomeManifest(bytes: ByteArray): HomeManifest {
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    // All strings in v1 are ASCII identifiers. Reject deep nesting before building a JSON tree.
    var depth = 0
    for (c in text) {
        when (c) {
            '[', '{' -> checkPackage(++depth <= 4)
            ']', '}' -> checkPackage(--depth >= 0)
            else -> checkPackage(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "\"-._,:")
        }
    }
    val tree = Json.parseToJsonElement(text).jsonObject
    // Compact JSON also prevents duplicate fields being silently collapsed on decode.
    checkPackage(tree.toString() == text)
    checkPackage(tree["manifestVersion"] == JsonPrimitive(1) && tree["hostApiVersion"] == JsonPrimitive(1),
        "模块格式或宿主版本不兼容")
    val doc = Json.decodeFromJsonElement(HomeManifest.serializer(), tree)
    val ids = doc.identities
    checkPackage(ids.distinct().size == ids.size && ids.all(::validExternalId) &&
        ids.drop(1).all { it.substringBeforeLast('.') == doc.pluginId }, "模块标识无效、重复或使用了保留名称")
    checkPackage(doc.pluginVersion.length <= 96 && version.matches(doc.pluginVersion), "模块版本号无效")
    val capabilities = doc.requiredCapabilities + doc.optionalCapabilities
    checkPackage(capabilities.distinct().size == capabilities.size &&
        capabilities.all { it.length <= 96 && externalId.matches(it) } &&
        doc.requiredCapabilities.all { it in providerRules || it in viewRules }, "模块需要当前版本不支持的能力")
    checkPackage(doc.providers.isNotEmpty() && doc.components.isNotEmpty())
    for (provider in doc.providers) {
        val allowed = providerRules[provider.capability]?.second
        checkPackage(allowed != null && provider.capability in capabilities &&
            provider.actions.distinct().size == provider.actions.size && allowed.containsAll(provider.actions),
            "模块请求了不支持的数据或操作")
    }
    checkPackage(doc.components.all { it.capability in capabilities && it.capability.startsWith("view.") } &&
        doc.providers.any { doc.compatibleComponents(it).isNotEmpty() },
        "模块缺少与数据匹配的展示组件")
    return doc
}
