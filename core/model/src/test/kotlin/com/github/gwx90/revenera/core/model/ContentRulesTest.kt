package com.github.gwx90.revenera.core.model

import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ContentRulesTest {
    private val fixtures = Json.parseToJsonElement(
        File(checkNotNull(System.getProperty("content.rules.cases"))).readText()
    ).jsonObject

    private fun JsonObject.cases(name: String): List<JsonObject> {
        assertEquals(1, getValue("version").jsonPrimitive.int)
        return getValue(name).jsonArray.map { it.jsonObject }.also { assertTrue(it.isNotEmpty()) }
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.indices(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.int }
    private fun JsonObject.bool(key: String) = getValue(key).jsonPrimitive.boolean
    private fun JsonObject.keys(key: String) = getValue(key).jsonArray.map {
        val pair = it.jsonArray
        RuleBookKey(pair[0].jsonPrimitive.content, pair[1].jsonPrimitive.content)
    }

    @Test fun dailySelection() {
        for (case in fixtures.cases("daily")) with(case) {
            val name = text("name")
            val wave = getValue("wave").jsonArray.map { entry ->
                val row = entry.jsonObject
                Comic(
                    id = row.text("id"), sourceKey = row.text("source"), title = row.text("title"),
                    subtitle = row["subtitle"]?.jsonPrimitive?.content,
                    description = row["description"]?.jsonPrimitive?.content.orEmpty(),
                    tags = row["tags"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                )
            }
            val allowed = strings("allowed")
            val candidates = ContentRules.dailyCandidates(wave.map { it.ruleKey }, keys("selected"), allowed, int("seed"))
            assertEquals(name, indices("candidates"), candidates)
            val eligible = ContentRules.dailyEligible(
                candidates.map(wave::get), allowed, strings("blocked"), keys("previous")
            ).map(candidates::get)
            assertEquals(name, indices("eligible"), eligible)
            val picked = ContentRules.dailyPicks(
                eligible.map { wave[it].ruleKey }, keys("read"), keys("downloaded")
            ).map(eligible::get)
            assertEquals(name, indices("picks"), picked)
        }
    }

    @Test fun searchFiltersAndPagination() {
        for (case in fixtures.cases("search")) with(case) {
            val name = text("name")
            val selected = if (getValue("selected") == JsonNull) null else strings("selected")
            assertEquals(name, strings("sources"), ContentRules.searchSources(strings("available"), selected))
            val language = LanguageFilter.fromKey(text("language"))
            assertEquals(name, text("keyword"), ContentRules.searchKeyword(text("source"), text("query"), language))
            assertEquals(name, strings("selection"), ContentRules.searchSelection(strings("defaults"), strings("initial")))
            assertEquals(name, bool("more"), ContentRules.searchHasMore(
                bool("cursor"), getValue("next").jsonPrimitive.contentOrNull, int("page"),
                getValue("maxPage").jsonPrimitive.intOrNull, bool("items"),
            ))
        }
    }

    @Test fun chapterLookup() {
        for (case in fixtures.cases("chapters")) with(case) {
            val chapters = getValue("directory").jsonArray.map {
                val row = it.jsonArray
                RuleChapter(row[0].jsonPrimitive.contentOrNull, row[1].jsonPrimitive.int, row[2].jsonPrimitive.intOrNull)
            }
            for (query in getValue("lookups").jsonArray) {
                val row = query.jsonArray
                val found = ContentRules.locateChapter(
                    chapters, row[0].jsonPrimitive.contentOrNull, row[1].jsonPrimitive.int, row[2].jsonPrimitive.intOrNull,
                )
                assertEquals("${text("name")} $row", row[3].jsonPrimitive.intOrNull, found)
            }
        }
    }

    @Test fun sourceAndCacheLimitsMatchTheCore() {
        val keys = List(30) { RuleBookKey("a", it.toString()) }
        val candidates = ContentRules.dailyCandidates(keys, emptyList(), listOf("a"), 42)
        val picks = ContentRules.dailyPicks(candidates.map(keys::get), emptyList(), emptyList())
        assertEquals(ContentRules.CANDIDATE_LIMIT, candidates.size)
        assertEquals(ContentRules.DISPLAY_COUNT, picks.size)
    }

    @Test fun seededResultsMatchKotlinBaseline() {
        val random = Random(0x425231)
        val values = listOf("", " ", "　", "a", "B", "i", "İ", "中文", "🔥", "xß", "xss", "Σ", "ς")
        fun text() = values.random(random)
        fun number() = random.nextInt(-1, 6)
        fun group() = if (random.nextBoolean()) null else number()
        fun options() = List(random.nextInt(6)) { text() }
        val digest = MessageDigest.getInstance("SHA-256")
        repeat(1_000) {
            val allowed = listOf("a", "b", "c")
            val rows = List(random.nextInt(73)) {
                Comic(
                    sourceKey = allowed.random(random), id = random.nextInt(14).toString(),
                    title = text(), subtitle = text(), tags = options(), description = text(),
                )
            }
            val keys = rows.map { it.ruleKey }
            val prior = keys.take(random.nextInt(25))
            val seed = random.nextInt()
            val blocked = options()
            val old = keys.takeLast(random.nextInt(11))
            val read = keys.drop(2).take(3)
            val local = keys.drop(8).take(4)
            val defaults = options()
            val initial = options()
            val query = text()
            val language = LanguageFilter.entries.random(random)
            val cursor = random.nextBoolean()
            val next = text()
            val page = number()
            val last = group()
            val items = random.nextBoolean()
            val chapters = List(random.nextInt(10)) { RuleChapter(text(), it % 3 + 1, it / 3 + 1) }
            val id = if (random.nextBoolean()) text() else null
            val ep = number()
            val group = group()

            val result = with(ContentRules) {
                val pool = dailyCandidates(keys, prior, allowed, seed)
                val eligible = dailyEligible(pool.map(rows::get), allowed, blocked, old).map(pool::get)
                val picks = dailyPicks(eligible.map(keys::get), read, local).map(eligible::get)
                assertTrue(pool.size + prior.distinct().size <= 24)
                assertEquals(pool.size, pool.map(keys::get).distinct().size)
                assertTrue(picks.size <= 10 && picks.none { keys[it] in read || keys[it] in local })
                buildJsonArray {
                    add(Json.encodeToJsonElement(pool))
                    add(Json.encodeToJsonElement(eligible))
                    add(Json.encodeToJsonElement(picks))
                    add(Json.encodeToJsonElement(searchSources(defaults, initial)))
                    add(searchKeyword("ehentai", query, language))
                    add(Json.encodeToJsonElement(searchSelection(defaults, initial)))
                    add(searchHasMore(cursor, next, page, last, items))
                    add(JsonPrimitive(locateChapter(chapters, id, ep, group)))
                }
            }
            digest.update(result.toString().encodeToByteArray())
        }
        // Kotlin at 85789e1, SHA-256 over 1,000 consecutive UTF-8 JSON arrays in call order.
        assertEquals("073e2d651592ceda3161601e4aeba2f7051f34a9f3e6f387d983792071377546", digest.digest().toHexString())
    }
}
