package com.github.gwx90.revenera.feature.follow

import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.FollowBook
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.rustbridge.followDay
import java.time.LocalDate
import kotlinx.coroutines.CancellationException

internal suspend inline fun <T> tryFollow(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}

internal fun ComicDetails.updateDay(): LocalDate? {
    val day = updateTime?.let { followDay(it, "") } ?: tags.entries.firstNotNullOfOrNull { (label, values) ->
        if (label.isEmpty()) null else values.firstOrNull()?.let { followDay(it, label) }
    }
    return day?.let(LocalDate::parse)
}

private val picaToken = Regex("[a-zA-Z0-9._~-]{16,4096}")
private val copyToken = Regex("[a-zA-Z0-9._~+/=-]{1,4096}")

internal fun validToken(source: FollowSource, value: String?): String? {
    if (value == null || value.length > 4096) return null
    return when (source) {
        FollowSource.PICACG -> value.takeIf(picaToken::matches)
        FollowSource.COPY -> value.takeIf(copyToken::matches)
        else -> null
    }
}

/** A single upstream id can designate several local spellings (e.g. JM123 and 123). */
internal class FollowRoster(
    private val permissions: Set<FollowSource>,
    private val dynamicKeys: Set<String> = emptySet(),
) {
    val dynamic = mutableMapOf<String, MutableMap<String, FollowBook>>()
    val invalid = mutableSetOf<String>()
    private var dynamicCount = 0
    var dynamicOverflow = false
        private set
    var builtInsOverflow = false
        private set
    val books = mutableMapOf<FollowSource, MutableMap<String, MutableList<FollowBook>>>()
    var count = 0
        private set

    fun append(page: List<FollowBook>) {
        for (book in page) {
            if (book.sourceKey in dynamicKeys) {
                if (dynamicOverflow) continue
                val ids = dynamic.getOrPut(book.sourceKey) { mutableMapOf() }
                if (!dynamicId.matches(book.comicId)) invalid += book.sourceKey
                else if (book.comicId !in ids && dynamicCount == 500) dynamicOverflow = true
                else if (ids.put(book.comicId, book) == null) dynamicCount++
                continue
            }
            if (builtInsOverflow) continue
            val source = FollowSource.fromKey(book.sourceKey) ?: continue
            if (source !in permissions) continue
            val id = source.normalize(book.comicId) ?: continue
            val entries = books.getOrPut(source) { mutableMapOf() }
            if (id !in entries && count == 500) {
                builtInsOverflow = true
                continue
            }
            entries.getOrPut(id) {
                count++
                mutableListOf()
            }.add(book)
        }
    }
}

private val dynamicId = Regex("[A-Za-z0-9_~-][A-Za-z0-9_.~-]{0,149}")
internal val dynamicVersion = Regex("[A-Za-z0-9_.-]{1,64}")
