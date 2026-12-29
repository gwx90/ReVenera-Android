package com.github.gwx90.revenera.core.database

import com.github.gwx90.revenera.core.database.dao.CookieDao
import com.github.gwx90.revenera.core.database.entity.CookieEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CookieDaoTest {

    private lateinit var db: ReVeneraDatabase
    private lateinit var dao: CookieDao

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
        dao = db.cookieDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun acceptedDomainListAndPathMatching() {
        assertEquals(
            listOf("a.b.c", ".a.b.c", ".b.c"),
            CookieDao.acceptedDomains("a.b.c"),
        )
        assertTrue(CookieDao.pathMatches(null, "/anything"))
        assertTrue(CookieDao.pathMatches("/", "/deep/path"))
        assertTrue(CookieDao.pathMatches("/api", "/api"))
        assertTrue(CookieDao.pathMatches("/api", "/api/v1"))
        assertFalse(CookieDao.pathMatches("/api", "/other"))
    }

    @Test
    fun sessionAndDomainCookiesAreReadForTheRightHost() = runBlocking {
        dao.upsert(CookieEntity("sid", "v1", "example.com", "/"))
        dao.upsert(CookieEntity("token", "v2", ".example.com", "/"))

        val hostCookies = dao.cookiesForRequest("example.com", "/")
        assertEquals(listOf("v1", "v2"), hostCookies.map { it.value }.sorted())

        val subCookies = dao.cookiesForRequest("sub.example.com", "/")
        assertEquals(listOf("v2"), subCookies.map { it.value })

        assertTrue(dao.cookiesForRequest("other.com", "/").isEmpty())
    }

    @Test
    fun exactHostBeatsDotDomainForTheSameName() = runBlocking {
        dao.upsert(CookieEntity("same", "dot", ".sub.example.com", "/"))
        dao.upsert(CookieEntity("same", "exact", "sub.example.com", "/"))
        val cookies = dao.cookiesForRequest("sub.example.com", "/")
        assertEquals(1, cookies.size)
        assertEquals("exact", cookies.single().value)
        assertEquals("exact", dao.cookieHeaderForRequest("sub.example.com", "/").let {
            it.substringAfter("same=").substringBefore(";")
        })
    }

    @Test
    fun longestDotDomainWins() = runBlocking {
        dao.upsert(CookieEntity("k", "parent", ".example.com", "/"))
        dao.upsert(CookieEntity("k", "child", ".sub.example.com", "/"))
        val cookies = dao.cookiesForRequest("a.sub.example.com", "/")
        assertEquals("child", cookies.single().value)
    }

    @Test
    fun expiredCookiesAreDeletedLazily() = runBlocking {
        val now = 1_700_000_000_000L
        dao.upsert(CookieEntity("old", "v", "example.com", "/", expires = now - 1_000))
        dao.upsert(CookieEntity("live", "v", "example.com", "/", expires = now + 60_000))
        dao.upsert(CookieEntity("session", "v", "example.com", "/", expires = null))

        val cookies = dao.cookiesForRequest("example.com", "/", now)
        assertEquals(setOf("live", "session"), cookies.map { it.name }.toSet())
        assertEquals(2, dao.count())
    }

    @Test
    fun writeReusesExistingDomainToAvoidDuplicates() = runBlocking {
        val now = 1_700_000_000_000L
        // The response carries a dot-domain cookie first.
        dao.save(
            name = "sid",
            value = "first",
            host = "sub.example.com",
            path = "/",
            expires = null,
            secure = true,
            httpOnly = true,
        )
        dao.upsert(CookieEntity("sid", "first", ".example.com", "/"))

        // A later response from the bare host must update the same row.
        dao.save(
            name = "sid",
            value = "second",
            host = "example.com",
            path = "/",
            expires = null,
            secure = true,
            httpOnly = false,
        )
        val rows = dao.byName("sid")
        assertEquals(2, rows.size)
        assertTrue(rows.any { it.domain == ".example.com" && it.value == "second" })
        assertTrue(rows.any { it.domain == "sub.example.com" && it.value == "first" })
    }

    @Test
    fun writeReusesPathScopedExistingCookie() = runBlocking {
        val now = 1_700_000_000_000L
        dao.upsert(CookieEntity("sid", "old", ".example.com", "/api"))
        dao.save(
            name = "sid",
            value = "new",
            host = "example.com",
            path = "/api/v2",
            expires = null,
            secure = true,
            httpOnly = true,
            now = now,
        )
        val rows = dao.byName("sid").sortedBy { it.path }
        // The domain is reused (no bare-host duplicate), the distinct path is kept.
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.domain == ".example.com" })
        assertEquals(listOf("/api", "/api/v2"), rows.map { it.path })
        assertEquals("old", rows.first { it.path == "/api" }.value)
        assertEquals("new", rows.first { it.path == "/api/v2" }.value)
    }

    @Test
    fun pathScopedCookiesOnlyApplyInsideTheirPath() = runBlocking {
        dao.upsert(CookieEntity("api", "v", "example.com", "/api"))
        assertTrue(dao.cookiesForRequest("example.com", "/").isEmpty())
        assertEquals(1, dao.cookiesForRequest("example.com", "/api/v2").size)
    }

    @Test
    fun deleteOperations() = runBlocking {
        dao.upsert(CookieEntity("a", "1", "example.com", "/"))
        dao.upsert(CookieEntity("b", "2", ".example.com", "/"))
        assertEquals(1, dao.deleteExact("a", "example.com", "/"))
        assertEquals(1, dao.deleteByDomain(".example.com"))
        assertEquals(0, dao.count())
        dao.upsert(CookieEntity("c", "3", "x.com", "/"))
        assertEquals(1, dao.deleteAll())
    }
}
