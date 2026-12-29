package com.github.gwx90.revenera.core.network

import java.net.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxySupportTest {
    @Test
    fun parsesDirectAndSystem() {
        assertEquals(ProxyMode.DIRECT, ProxySpecParser.parse("direct").mode)
        assertEquals(ProxyMode.SYSTEM, ProxySpecParser.parse("system").mode)
        assertEquals(ProxyMode.DIRECT, ProxySpecParser.parse(null).mode)
    }

    @Test
    fun parsesHttpCredentialsAndBareHost() {
        val parsed = ProxySpecParser.parse("http://user:" + "p%40ss" + "@proxy.example:8080")
        assertEquals(ProxyMode.MANUAL, parsed.mode)
        assertEquals(Proxy.Type.HTTP, parsed.type)
        assertEquals("proxy.example", parsed.host)
        assertEquals(8080, parsed.port)
        assertEquals("user", parsed.username)
        assertEquals("p@ss", parsed.password)

        val bare = ProxySpecParser.parse("proxy.example:3128")
        assertEquals(Proxy.Type.HTTP, bare.type)
        assertEquals(3128, bare.port)
    }

    @Test
    fun parsesSocksAndRejectsMissingPort() {
        val parsed = ProxySpecParser.parse("socks5://user:" + "pass" + "@127.0.0.1:1080")
        assertEquals(Proxy.Type.SOCKS, parsed.type)
        assertEquals("127.0.0.1", parsed.host)
        assertEquals("user", parsed.username)
        assertEquals("pass", parsed.password)
        assertNull(runCatching { ProxySpecParser.parse("proxy.example") }.getOrNull())
    }

    @Test
    fun selectorReturnsManualProxy() {
        val parsed = ProxySpecParser.parse("proxy.example:8080")
        val selected = ReVeneraProxySelector(parsed).select(java.net.URI("https://example.com"))
        assertEquals(1, selected.size)
        assertTrue(selected.single().type() == Proxy.Type.HTTP)
    }
}
