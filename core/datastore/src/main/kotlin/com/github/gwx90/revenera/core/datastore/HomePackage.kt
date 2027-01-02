package com.github.gwx90.revenera.core.datastore

import com.github.gwx90.revenera.core.rustbridge.rvpActions
import com.github.gwx90.revenera.core.rustbridge.rvpIdentifier
import com.github.gwx90.revenera.core.rustbridge.rvpPermissions
import com.github.gwx90.revenera.core.rustbridge.rvpViews
import kotlinx.serialization.Serializable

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

// The settings UI and the verifier must use exactly the same permission table.
internal val providerRules by lazy {
    rvpPermissions().mapValues { (capability, permission) -> permission to rvpActions(capability).toSet() }
}
internal val viewRules by lazy { rvpViews().mapValues { it.value.toSet() } }

internal fun validExternalId(id: String) = rvpIdentifier(id)
