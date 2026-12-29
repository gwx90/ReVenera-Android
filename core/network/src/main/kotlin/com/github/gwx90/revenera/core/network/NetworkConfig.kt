package com.github.gwx90.revenera.core.network

import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore

/** Immutable network settings snapshot used when constructing an OkHttp client. */
data class NetworkConfig(
    val proxy: String = "system",
    val enableDnsOverrides: Boolean = false,
    val dnsOverrides: Map<String, String> = emptyMap(),
    val sni: Boolean = true,
    val ignoreBadCertificate: Boolean = false,
    val userAgent: String? = null,
) {
    companion object {
        suspend fun read(
            appSettingsStore: AppSettingsStore,
            implicitDataStore: ImplicitDataStore,
        ): NetworkConfig {
            val settings = appSettingsStore.current()
            val ua = implicitDataStore.current().ua.trim().takeIf { it.isNotEmpty() }
            return NetworkConfig(
                proxy = settings.proxy,
                enableDnsOverrides = settings.enableDnsOverrides,
                dnsOverrides = settings.dnsOverrides,
                sni = settings.sni,
                ignoreBadCertificate = settings.ignoreBadCertificate,
                userAgent = ua,
            )
        }
    }
}
