package com.github.gwx90.revenera.feature.follow

import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.FollowBook
import com.github.gwx90.revenera.core.model.FollowInvite
import com.github.gwx90.revenera.core.model.FollowPair
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSubscription
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FollowChecksTest {
    private fun book(id: String, key: String = "jm") =
        FollowBook("追更", id, key, "added", "title", "cover", null, false, null)

    @Test
    fun limitAppliesAcrossSourcesAfterNormalizationAndPermissionChecks() {
        val roster = FollowRoster(setOf(FollowSource.JM, FollowSource.COPY))
        roster.append(listOf(book("JM12"), book("bad"), book("555", "baihehui")))
        for (page in (1..499).map { book(it.toString()) }.chunked(100)) roster.append(page)
        roster.append(listOf(book("12", "copy_manga")))
        assertFalse(roster.builtInsOverflow)
        assertEquals(500, roster.count)
        assertEquals(2, roster.books.getValue(FollowSource.JM).getValue("12").size)
        roster.append(listOf(book("501", "copy_manga")))
        assertTrue(roster.builtInsOverflow)
        assertEquals(500, roster.count)
    }

    @Test
    fun eachOverflowKeepsScanningTheOtherRosterIncludingLaterPages() {
        for (first in listOf("jm", "extra")) {
            val roster = FollowRoster(setOf(FollowSource.JM), setOf("extra"))
            val other = if (first == "jm") "extra" else "jm"
            roster.append((1..501).map { book(it.toString(), first) } + book("1", other))
            roster.append(listOf(book("2", other)))
            assertEquals(first == "jm", roster.builtInsOverflow)
            assertEquals(first == "extra", roster.dynamicOverflow)
            assertEquals(if (first == "jm") 500 else 2, roster.count)
            assertEquals(if (first == "extra") 500 else 2, roster.dynamic.getValue("extra").size)
        }
    }

    @Test
    fun dateFieldsAndCredentialInputsAreBounded() {
        val details = ComicDetails("id", "source", "Title", "", updateTime = "2026-2-7 11:09:03")
        val day = LocalDate.of(2026, 2, 7)
        assertEquals(day, details.updateDay())
        assertEquals(day, details.copy(updateTime = null, tags = mapOf("更新时间" to listOf("2026年02月07日"))).updateDay())
        assertNull(details.copy(updateTime = "2026-02-30").updateDay())
        assertNull(details.copy(updateTime = "2026-02-07" + "日".repeat(8)).updateDay())
        val token = "X".repeat(4096)
        assertEquals(token, validToken(FollowSource.PICACG, token))
        assertNull(validToken(FollowSource.COPY, token + "1"))
        assertNull(validToken(FollowSource.COPY, "line\nbreak"))
        assertNull(validToken(FollowSource.JM, "anything"))
        assertFalse(FollowInvite("server", "pin", token).toString().contains(token))
        assertFalse(FollowPair("server", token).toString().contains(token))
        assertFalse(FollowSubscription(listOf("1"), token).toString().contains(token))
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotARecoverableBookFailure() {
        runBlocking { tryFollow { throw CancellationException() } }
    }
}
