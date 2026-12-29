package com.github.gwx90.revenera.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryResponseCacheTest {
    private var now = 1_000L

    private fun cache(maxBytes: Long = 10L * 1024L * 1024L) = MemoryResponseCache(maxBytes) { now }

    @Test
    fun cookieKeysNormalizeSpacingAndHideCredentials() {
        fun key(cookie: String) = ResponseCacheKey.forRequest(
            "GET", "https://example.com", mapOf("cOoKiE" to cookie, "Authorization" to "Bearer secret"),
        )
        val first = key("sid=private; lang=en")
        assertEquals(first, key("lang=en;sid=private"))
        assertFalse(first == key("sid=other; lang=en"))
        assertFalse("private" in first.toString())
        assertFalse("secret" in first.toString())
    }

    @Test
    fun supportsHitTtlAndManualInvalidation() {
        val cache = cache()
        val key = ResponseCacheKey.forRequest("GET", "https://example.com/a", emptyMap())
        assertTrue(cache.put(key, 200, mapOf("etag" to listOf("v1")), byteArrayOf(1, 2), 5))
        assertEquals(2L, cache.sizeBytes())
        assertEquals(2, cache.get(key)!!.bodyBytes.size)
        now += 5_001
        assertNull(cache.get(key))
        assertTrue(cache.getStale(key) != null)
        cache.invalidate("https://example.com/a")
        assertNull(cache.getStale(key))
    }

    @Test
    fun evictsLeastRecentlyUsedEntriesAndCountsOnlyTheReplacement() {
        val cache = cache(maxBytes = 4)
        val a = ResponseCacheKey.forRequest("GET", "https://example.com/a", emptyMap())
        val b = ResponseCacheKey.forRequest("GET", "https://example.com/b", emptyMap())
        assertTrue(cache.put(a, 200, emptyMap(), byteArrayOf(1, 2), 60))
        cache.get(a)
        assertTrue(cache.put(b, 200, emptyMap(), byteArrayOf(3, 4, 5), 60))
        assertNull(cache.getStale(a))
        assertEquals(3L, cache.sizeBytes())
        assertFalse(cache.put(a, 200, emptyMap(), ByteArray(5), 60))

        val updated = byteArrayOf(7)
        assertTrue(cache.put(b, 200, emptyMap(), updated, 60))
        updated[0] = 0
        assertEquals(1L, cache.sizeBytes())
        assertEquals(7, cache.get(b)!!.bodyBytes.single().toInt())
    }

    @Test
    fun ignoresVolatileHeadersWhenValidatingHead() {
        val cache = cache()
        assertTrue(
            cache.hasSameValidationHeaders(
                mapOf("etag" to listOf("v1"), "date" to listOf("old")),
                mapOf("etag" to listOf("v1"), "date" to listOf("new")),
            ),
        )
    }
}
