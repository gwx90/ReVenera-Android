package com.github.gwx90.revenera.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.github.gwx90.revenera.core.database.entity.CookieEntity

/**
 * Cookie persistence with the exact v1 matching rules
 * (`lib/network/cookie_jar.dart`):
 *
 * - accepted domains for host `a.b.c` are `[a.b.c, .a.b.c, .b.c]`;
 * - same name wins by exact (dot-less) host first, then longest domain;
 * - expired rows are deleted lazily while reading;
 * - writing a cookie reuses the existing domain when a same-name cookie with a
 *   matching path prefix exists, so `.example.com` and `example.com` never
 *   duplicate.
 */
@Dao
abstract class CookieDao {

    @Query("SELECT * FROM cookies")
    abstract suspend fun all(): List<CookieEntity>

    @Query("SELECT * FROM cookies WHERE domain IN (:domains)")
    abstract suspend fun byDomains(domains: List<String>): List<CookieEntity>

    @Query("SELECT * FROM cookies WHERE name = :name")
    abstract suspend fun byName(name: String): List<CookieEntity>

    @Upsert
    abstract suspend fun upsert(entity: CookieEntity)

    @Upsert
    abstract suspend fun upsertAll(entities: List<CookieEntity>)

    @Query("DELETE FROM cookies WHERE name = :name AND domain = :domain AND path = :path")
    abstract suspend fun deleteExact(name: String, domain: String, path: String): Int

    @Query("DELETE FROM cookies WHERE domain = :domain")
    abstract suspend fun deleteByDomain(domain: String): Int

    @Query("DELETE FROM cookies WHERE expires IS NOT NULL AND expires <= :now")
    abstract suspend fun deleteExpired(now: Long): Int

    @Query("DELETE FROM cookies")
    abstract suspend fun deleteAll(): Int

    @Query("SELECT COUNT(*) FROM cookies")
    abstract suspend fun count(): Int

    /** Reads the cookies a request to [host] + [path] should carry. */
    @Transaction
    open suspend fun cookiesForRequest(
        host: String,
        path: String,
        now: Long = System.currentTimeMillis(),
    ): List<CookieEntity> {
        deleteExpired(now)
        val rows = byDomains(acceptedDomains(host))
            .filter { (it.expires == null || it.expires > now) && pathMatches(it.path, path) }
        val best = LinkedHashMap<String, CookieEntity>(rows.size)
        for (row in rows) {
            val existing = best[row.name]
            if (existing == null) {
                best[row.name] = row
                continue
            }
            val rowExact = !row.domain.startsWith(".")
            val existingExact = !existing.domain.startsWith(".")
            val wins = when {
                rowExact != existingExact -> rowExact
                else -> row.domain.length > existing.domain.length
            }
            if (wins) best[row.name] = row
        }
        return best.values.toList()
    }

    /** Serialises the request cookie header, exact host preference included. */
    @Transaction
    open suspend fun cookieHeaderForRequest(
        host: String,
        path: String,
        now: Long = System.currentTimeMillis(),
    ): String = cookiesForRequest(host, path, now).joinToString("; ") { "${it.name}=${it.value}" }

    /**
     * Writes one cookie, reusing an existing domain with a matching path prefix.
     * The lookup uses the response URL path, not "/", so a path-scoped cookie is
     * recognised and never duplicated under a second domain.
     */
    @Transaction
    open suspend fun save(
        name: String,
        value: String,
        host: String,
        path: String?,
        expires: Long?,
        secure: Boolean,
        httpOnly: Boolean,
        now: Long = System.currentTimeMillis(),
    ) {
        val requestPath = path ?: "/"
        val existing = cookiesForRequest(host, requestPath, now).firstOrNull { cookie ->
            cookie.name == name && (path == null || requestPath.startsWith(cookie.path))
        }
        upsert(
            CookieEntity(
                name = name,
                value = value,
                domain = existing?.domain ?: host,
                path = requestPath,
                expires = expires,
                secure = secure,
                httpOnly = httpOnly,
            ),
        )
    }

    companion object {
        /** `a.b.c` -> `[a.b.c, .a.b.c, .b.c]`. */
        fun acceptedDomains(host: String): List<String> {
            if (host.isEmpty()) return emptyList()
            val result = ArrayList<String>(4)
            result.add(host)
            val parts = host.split(".")
            for (i in 0 until parts.size - 1) {
                result.add("." + parts.subList(i, parts.size).joinToString("."))
            }
            return result
        }

        /** v1 path semantics: null/empty = any, equal = match, "/" = match, otherwise prefix. */
        fun pathMatches(cookiePath: String?, requestPath: String): Boolean {
            if (cookiePath.isNullOrEmpty()) return true
            if (cookiePath == requestPath) return true
            if (cookiePath == "/") return true
            return requestPath.startsWith(cookiePath)
        }
    }
}
