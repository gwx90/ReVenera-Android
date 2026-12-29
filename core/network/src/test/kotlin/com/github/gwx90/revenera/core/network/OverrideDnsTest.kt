package com.github.gwx90.revenera.core.network

import java.net.InetAddress
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test

class OverrideDnsTest {
    @Test
    fun usesConfiguredAddressCaseInsensitively() {
        val fallback = Dns { listOf(InetAddress.getByName("192.0.2.8")) }
        val dns = OverrideDns(
            enabled = true,
            overrides = mapOf("Example.COM." to "192.0.2.44, 192.0.2.45"),
            fallback = fallback,
        )
        assertEquals(listOf("192.0.2.44", "192.0.2.45"), dns.lookup("example.com").map { it.hostAddress })
    }

    @Test
    fun fallsBackWhenDisabledOrMissing() {
        val fallback = Dns { listOf(InetAddress.getByName("192.0.2.8")) }
        val disabled = OverrideDns(true, mapOf("other.example" to "bad-address"), fallback)
        assertEquals(listOf("192.0.2.8"), disabled.lookup("example.com").map { it.hostAddress })
        assertEquals(listOf("192.0.2.8"), OverrideDns(false, emptyMap(), fallback)
            .lookup("example.com").map { it.hostAddress })
    }
}
