package com.github.gwx90.revenera.core.network

import java.net.InetAddress
import okhttp3.Dns

/** Static host-to-address overrides with strict fallback to the system resolver. */
class OverrideDns(
    private val enabled: Boolean,
    overrides: Map<String, String>,
    private val fallback: Dns = Dns.SYSTEM,
) : Dns {
    private val overrides: Map<String, List<String>> = overrides.entries.associate { (host, value) ->
        normalizeHost(host) to value.split(ADDRESS_SEPARATOR)
            .map(String::trim)
            .filter(String::isNotEmpty)
    }

    override fun lookup(hostname: String): List<InetAddress> {
        if (!enabled) return fallback.lookup(hostname)
        val values = overrides[normalizeHost(hostname)].orEmpty()
        if (values.isEmpty()) return fallback.lookup(hostname)
        val resolved = values.mapNotNull { value ->
            runCatching { InetAddress.getByName(value) }.getOrNull()
        }
        return resolved.ifEmpty { fallback.lookup(hostname) }
    }

    companion object {
        private val ADDRESS_SEPARATOR = Regex("[,\\s]+")

        fun normalizeHost(host: String): String = host.trim().trimEnd('.').lowercase()
    }
}
