package com.github.gwx90.revenera.core.network

import java.util.LinkedHashMap
import okhttp3.Cookie
import okio.ByteString.Companion.encodeUtf8

data class ResponseCacheKey(
    val method: String,
    val url: String,
    val requestHeaders: List<Pair<String, String>> = emptyList(),
    val cookieJarDigest: String? = null,
    val sourceScope: String? = null,
) {
    companion object {
        fun forRequest(
            method: String,
            url: String,
            headers: Map<String, String>,
            cookies: List<Cookie> = emptyList(),
        ): ResponseCacheKey {
            val stableHeaders = headers.entries
                .filterNot { it.key.equals("cache-time", ignoreCase = true) }
                .map { (name, value) ->
                    val normalized = if (name.equals("Cookie", true)) {
                        canonicalCookies(value.split(';').map { it.trim() })
                    } else value.trim()
                    name.lowercase() to normalized.digest()
                }
                .sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
            val jarDigest = if (cookies.isEmpty()) null else {
                canonicalCookies(cookies.map { "${it.name}=${it.value}" }).digest()
            }
            return ResponseCacheKey(method.uppercase(), url, stableHeaders, jarDigest)
        }

        // Preserve relative order for duplicate names (e.g. cookies with different paths).
        private fun canonicalCookies(pairs: List<String>) =
            pairs.sortedBy { it.substringBefore('=') }.joinToString("; ")

        private fun String.digest() = encodeUtf8().sha256().hex()
    }
}

data class CachedResponse(
    val statusCode: Int,
    val headers: Map<String, List<String>>,
    val bodyBytes: ByteArray,
    val storedAtEpochMs: Long,
    val ttlMs: Long,
) {
    val expiresAtEpochMs: Long
        get() = if (ttlMs == Long.MAX_VALUE) Long.MAX_VALUE else storedAtEpochMs + ttlMs

    fun isFresh(nowEpochMs: Long): Boolean = nowEpochMs < expiresAtEpochMs
}

/** Thread-safe access-order LRU response cache with a hard 10 MiB default cap. */
class MemoryResponseCache(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = LinkedHashMap<ResponseCacheKey, CachedResponse>(16, 0.75f, true)
    private var currentBytes: Long = 0

    @Synchronized
    fun get(key: ResponseCacheKey, nowEpochMs: Long = clock()): CachedResponse? {
        val value = entries[key] ?: return null
        return if (value.isFresh(nowEpochMs)) value.copy(bodyBytes = value.bodyBytes.clone()) else null
    }

    /** Returns an expired entry for conditional HEAD validation without reviving it. */
    @Synchronized
    fun getStale(key: ResponseCacheKey): CachedResponse? =
        entries[key]?.let { it.copy(bodyBytes = it.bodyBytes.clone()) }

    @Synchronized
    fun put(
        key: ResponseCacheKey,
        statusCode: Int,
        headers: Map<String, List<String>>,
        bodyBytes: ByteArray,
        ttlSeconds: Long,
        nowEpochMs: Long = clock(),
    ): Boolean {
        if (bodyBytes.size > maxBytes || maxBytes <= 0) return false
        val response = CachedResponse(
            statusCode, headers.mapValues { it.value.toList() }, bodyBytes.clone(), nowEpochMs, ttlSeconds.toTtlMillis(),
        )
        val previous = entries.put(key, response)
        currentBytes += bodyBytes.size - (previous?.bodyBytes?.size ?: 0)
        evictIfNeeded()
        return true
    }

    @Synchronized
    fun refresh(key: ResponseCacheKey, ttlSeconds: Long, nowEpochMs: Long = clock()): Boolean {
        val existing = entries[key] ?: return false
        entries[key] = existing.copy(storedAtEpochMs = nowEpochMs, ttlMs = ttlSeconds.toTtlMillis())
        return true
    }

    @Synchronized
    fun invalidate(url: String? = null) {
        if (url == null) {
            entries.clear()
            currentBytes = 0
            return
        }
        val keys = entries.keys.filter { it.url == url }
        keys.forEach { key -> entries.remove(key)?.let { currentBytes -= it.bodyBytes.size } }
    }

    @Synchronized
    fun sizeBytes(): Long = currentBytes

    @Synchronized
    fun hasSameValidationHeaders(cached: Map<String, List<String>>, fresh: Map<String, List<String>>): Boolean {
        fun comparable(headers: Map<String, List<String>>): Map<String, List<String>> = headers
            .filterKeys { key -> key.lowercase() !in VOLATILE_VALIDATION_HEADERS }
            .mapKeys { it.key.lowercase() }
            .mapValues { it.value.map(String::trim) }
        return comparable(cached) == comparable(fresh)
    }

    private fun evictIfNeeded() {
        val iterator = entries.entries.iterator()
        while (currentBytes > maxBytes && iterator.hasNext()) {
            val removed = iterator.next()
            currentBytes -= removed.value.bodyBytes.size
            iterator.remove()
        }
    }

    private fun Long.toTtlMillis(): Long = when {
        this <= 0L -> 0L
        this >= Long.MAX_VALUE / 1_000L -> Long.MAX_VALUE
        else -> this * 1_000L
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 10L * 1024L * 1024L
        private val VOLATILE_VALIDATION_HEADERS = setOf(
            "date",
            "age",
            "expires",
            "set-cookie",
            "content-length",
            "connection",
            "keep-alive",
            "transfer-encoding",
        )
    }
}
