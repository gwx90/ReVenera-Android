package com.github.gwx90.revenera.core.model

import java.io.File
import java.util.concurrent.CancellationException
import kotlin.random.Random
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ContentRulesTest {
    private val fixtures = Json.parseToJsonElement(
        File(checkNotNull(System.getProperty("content.rules.cases"))).readText()
    ).jsonObject
    private val rust = System.getProperty("content.rules.rust").toBoolean()

    private fun JsonObject.cases(name: String): List<JsonObject> {
        assertEquals(1, getValue("version").jsonPrimitive.int)
        assertEquals(rust, platformContentRules !== KotlinContentRules)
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

    // Call the native backend directly. A missing library must fail this test, never silently fall back.
    private val backends = listOf(KotlinContentRules, platformContentRules).distinct()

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
            for (rules in backends) {
                val allowed = strings("allowed")
                val candidates = rules.dailyCandidates(wave.map { it.ruleKey }, keys("selected"), allowed, int("seed"))
                assertEquals(name, indices("candidates"), candidates)
                val eligible = rules.dailyEligible(
                    candidates.map(wave::get), allowed, strings("blocked"), keys("previous")
                ).map(candidates::get)
                assertEquals(name, indices("eligible"), eligible)
                val picked = rules.dailyPicks(
                    eligible.map { wave[it].ruleKey }, keys("read"), keys("downloaded")
                ).map(eligible::get)
                assertEquals(name, indices("picks"), picked)
            }
        }
    }

    @Test fun searchFiltersAndPagination() {
        for (case in fixtures.cases("search")) with(case) {
            val name = text("name")
            for (rules in backends) {
                val selected = if (getValue("selected") == JsonNull) null else strings("selected")
                assertEquals(name, strings("sources"), rules.searchSources(strings("available"), selected))
                val language = LanguageFilter.fromKey(text("language"))
                assertEquals(name, text("keyword"), rules.searchKeyword(text("source"), text("query"), language))
                assertEquals(name, strings("selection"), rules.searchSelection(strings("defaults"), strings("initial")))
                assertEquals(name, bool("more"), rules.searchHasMore(
                    bool("cursor"), getValue("next").jsonPrimitive.contentOrNull, int("page"),
                    getValue("maxPage").jsonPrimitive.intOrNull, bool("items"),
                ))
            }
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
                for (rules in backends) {
                    val found = rules.locateChapter(
                        chapters, row[0].jsonPrimitive.contentOrNull, row[1].jsonPrimitive.int, row[2].jsonPrimitive.intOrNull,
                    )
                    assertEquals("${text("name")} $row", row[3].jsonPrimitive.intOrNull, found)
                }
            }
        }
    }

    @Test fun cancellationPropagatesAndUnavailableBridgeFallsBackOnlyOnce() {
        val rollout = ContentRuleRollout(platformContentRules)
        assertThrows(CancellationException::class.java) {
            rollout.evaluate<Nothing> { throw CancellationException() }
        }
        assertSame(platformContentRules, rollout.evaluate { this })
        var calls = 0
        val result = rollout.evaluate {
            calls++
            if (this !== KotlinContentRules) throw UnsatisfiedLinkError()
            searchSelection(listOf("default"), listOf(""))
        }
        assertEquals(listOf("default"), result)
        assertEquals(if (rust) 2 else 1, calls)
        assertSame(KotlinContentRules, rollout.evaluate { this })
    }

    @Test fun seededDifferential() {
        val random = Random(0x425231)
        val values = listOf("", " ", "　", "a", "B", "i", "İ", "中文", "🔥", "xß", "xss", "Σ", "ς")
        fun text() = values.random(random)
        fun number() = random.nextInt(-1, 6)
        fun group() = if (random.nextBoolean()) null else number()
        fun options() = List(random.nextInt(6)) { text() }
        repeat(1_000) { iteration ->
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

            fun run(rules: ContentRules) = with(rules) {
                val pool = dailyCandidates(keys, prior, allowed, seed)
                val eligible = dailyEligible(pool.map(rows::get), allowed, blocked, old).map(pool::get)
                val picks = dailyPicks(eligible.map(keys::get), read, local).map(eligible::get)
                assertTrue(pool.size + prior.distinct().size <= 24)
                assertEquals(pool.size, pool.map(keys::get).distinct().size)
                assertTrue(picks.size <= 10 && picks.none { keys[it] in read || keys[it] in local })
                listOf(
                    pool, eligible, picks, searchSources(defaults, initial),
                    searchKeyword("ehentai", query, language), searchSelection(defaults, initial),
                    searchHasMore(cursor, next, page, last, items), locateChapter(chapters, id, ep, group),
                )
            }
            val expected = run(KotlinContentRules)
            if (rust) assertEquals("iteration=$iteration seed=$seed", expected, run(platformContentRules))
        }
    }
}
