package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.model.HomeLayoutConfig.Companion.DEFAULT_B
import com.github.gwx90.revenera.core.model.HomeLayoutConfig.Companion.DEFAULT_ORDER
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class HomeLayoutMigrationTest {
    private val env = TestStoreEnvironment()
    private val legacy = stringPreferencesKey("homeLayout")
    private val current = stringPreferencesKey("homeLayoutV2")
    private val backing = env.implicitDataStore
    private val store = env.implicit

    @After fun close() = env.close()

    private fun v1(order: List<String>, hidden: List<String>) = buildJsonObject {
        put("schemaVersion", 1)
        put("orderedIds", JsonArray(order.map(::JsonPrimitive)))
        put("hiddenIds", JsonArray(hidden.map(::JsonPrimitive)))
        put("isCustomized", true)
    }.toString()

    private suspend fun record(): String = requireNotNull(backing.data.first()[current])

    private suspend fun instances(): List<JsonObject> {
        val doc = Json.parseToJsonElement(record()).jsonObject
        assertEquals(2, doc.getValue("layoutVersion").jsonPrimitive.int)
        return doc.getValue("instances").jsonArray.map { it.jsonObject }
    }

    private fun JsonObject.id() = getValue("instanceId").jsonPrimitive.content
    private fun JsonObject.module() = getValue("moduleId").jsonPrimitive.content

    @Test fun packageCopiesRoundTripByInstanceAndCanBeForgottenWithoutTouchingOtherSlots() = runBlocking {
        val pkg = "community.weekly"
        val second = HomeLayoutConfig.newCopySlot(2)
        val third = HomeLayoutConfig.newCopySlot(3)
        val other = "demo.home"
        val expected = HomeLayoutConfig(orderedIds = listOf(second, other, pkg, third) + DEFAULT_ORDER,
            hiddenIds = setOf(pkg, other), isCustomized = true, copies = mapOf(second to pkg, third to pkg))
        store.saveHomeLayout(DEFAULT_B, expected)
        assertEquals(expected, store.homeLayout.first())
        val weekly = instances().filter { it.module() == pkg }
        assertEquals(listOf(expected.instanceId(second), HomeLayoutConfig.defaultInstanceId(pkg),
            expected.instanceId(third)), weekly.map { it.id() })
        assertTrue(weekly.all { it.id().startsWith("local.") })
        store.forgetHomePackage(pkg)
        val cleaned = store.homeLayout.first()
        assertEquals(listOf(other) + DEFAULT_ORDER, cleaned.orderedIds)
        assertEquals(setOf(other), cleaned.hiddenIds)
        assertTrue(cleaned.copies.isEmpty())
        assertTrue(runCatching { store.saveHomeLayout(expected, expected) }.isFailure)
        store.forgetHomePackage(other)
        assertEquals(DEFAULT_B, store.homeLayout.first())
    }

    @Test fun rejectUnknownOrBuiltinCopiesAndNeverFlattenTheirLayout() = runBlocking {
        val second = HomeLayoutConfig.newCopySlot(2)
        val saved = HomeLayoutConfig(orderedIds = DEFAULT_ORDER + second, isCustomized = true,
            copies = mapOf(second to "demo.home"))
        store.saveHomeLayout(DEFAULT_B, saved)
        val raw = record()
        for (invalid in listOf(raw.replace("demo.home", DEFAULT_ORDER.first()),
            raw.replace(saved.instanceId(second), "other.instance"), raw.replace("demo.home", "demo/unsafe"))) {
            backing.edit { it[current] = invalid }
            assertEquals(DEFAULT_B, store.homeLayout.first())
            assertTrue(runCatching { store.saveHomeLayout(DEFAULT_B, DEFAULT_B) }.isFailure)
            assertEquals(invalid, record())
        }
    }

    @Test fun firstReadMigratesOnceAndDowngradeCannotReplaceTheNewLayout() = runBlocking {
        val (a, b, c) = DEFAULT_ORDER
        val order = listOf(c, "absent.slot", a, b)
        val hidden = listOf(c, b, "only.hidden")
        val raw = "  " + v1(order + a, hidden + b) + "\n"
        backing.edit { it[legacy] = raw }
        val first = store.homeLayout.first()
        assertEquals(order + "only.hidden", first.orderedIds)
        assertEquals(hidden.toSet(), first.hiddenIds)
        val slots = instances()
        assertEquals(first.orderedIds, slots.map { it.module() })
        assertEquals(hidden.toSet(), slots.filter { it.getValue("hidden").jsonPrimitive.boolean }.map { it.module() }.toSet())
        val keys = slots.associate { it.module() to it.id() }
        assertEquals(first.orderedIds.size, keys.values.toSet().size)
        assertEquals(listOf("revenera.default.daily", "revenera.default.shortcuts", "revenera.default.continue"),
            DEFAULT_ORDER.map(keys::getValue))

        val changed = first.copy(orderedIds = first.orderedIds.reversed(), hiddenIds = first.orderedIds.toSet())
        store.saveHomeLayout(first, changed)
        val saved = record()
        assertEquals(raw, backing.data.first()[legacy])
        assertEquals(keys, instances().associate { it.module() to it.id() })
        assertFalse(env.settings.backupSnapshot().contains(current.name))
        assertNull(store.webdavPendingUpload.first())
        // A downgraded build only knows the old key.
        backing.edit { it[legacy] = v1(DEFAULT_ORDER, emptyList()) }
        val reopened = TestStoreEnvironment()
        try {
            env.implicitFile.copyTo(reopened.implicitFile)
            assertEquals(changed, reopened.implicit.homeLayout.first())
            assertEquals(saved, reopened.implicitDataStore.data.first()[current])
        } finally {
            reopened.close()
        }
    }

    @Test fun exactLegacyLimitsSurviveMigrationWithoutTruncation() = runBlocking {
        val ids = List(64) { "漫".repeat(31) + it.toString().padStart(3, '0') }
        val json = v1(ids, ids)
        val raw = json + " ".repeat(16 * 1024 - json.encodeToByteArray().size)
        backing.edit { it[legacy] = raw }
        val migrated = store.homeLayout.first()
        assertEquals(ids, migrated.orderedIds)
        assertEquals(ids.toSet(), migrated.hiddenIds)
        assertEquals(ids, instances().map { it.module() })
        assertTrue(instances().all { it.id().encodeToByteArray().size <= 96 })
        assertEquals(raw, backing.data.first()[legacy])
    }

    @Test fun oneByteOverTheLegacyLimitIsReadOnlyEvenWhenTheJsonIsValid() = runBlocking {
        val raw = v1(DEFAULT_ORDER, DEFAULT_ORDER).padEnd(16 * 1024 + 1)
        backing.edit { it[legacy] = raw }
        assertEquals(DEFAULT_B, store.homeLayout.first())
        assertTrue(runCatching { store.saveHomeLayout(DEFAULT_B, DEFAULT_B) }.exceptionOrNull() is IllegalStateException)
        assertEquals(raw, backing.data.first()[legacy])
        assertNull(backing.data.first()[current])
    }

    @Test fun malformedAndOversizeLegacyInputsAreNeverAutoMigrated() = runBlocking {
        val ids = List(64) { "test.m$it" }
        for (raw in listOf("{", v1(ids + "last.id", emptyList()), v1(ids, listOf("other.id")),
            v1(listOf("漫".repeat(32) + "x"), emptyList()), """{"schemaVersion":3}""")) {
            backing.edit { it[legacy] = raw }
            assertEquals(DEFAULT_B, store.homeLayout.first())
            assertNull(backing.data.first()[current])
            assertEquals(raw, backing.data.first()[legacy])
        }
    }

    @Test fun incompatibleAndDuplicateInstancesStayOpaqueEvenIfLegacyIsValid() = runBlocking {
        val raw = v1(DEFAULT_ORDER, DEFAULT_ORDER)
        backing.edit { it[legacy] = raw }
        store.homeLayout.first()
        val good = record()
        val slots = instances()
        val collision = JsonObject(slots[1] + ("instanceId" to slots[0].getValue("instanceId")))
        val duplicate = JsonObject(Json.parseToJsonElement(good).jsonObject +
            ("instances" to JsonArray(listOf(slots.first(), collision))))
        for (bad in listOf(good.replace("\"layoutVersion\":2", "\"layoutVersion\":3"),
            duplicate.toString(), "{", " ".repeat(64 * 1024 + 1))) {
            backing.edit { it[current] = bad }
            val shown = store.homeLayout.first()
            assertEquals(DEFAULT_B, shown)
            val error = runCatching { store.saveHomeLayout(shown, DEFAULT_B) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertEquals(bad, record())
            assertEquals(raw, backing.data.first()[legacy])
        }
    }

    @Test fun concurrentMigrationAndEditsUseTheLatestTransaction() = runBlocking {
        val raw = v1(DEFAULT_ORDER, emptyList())
        backing.edit { it[legacy] = raw }
        val readers = List(4) { async { store.homeLayout.first() } }.awaitAll()
        val base = readers.first()
        assertTrue(readers.all { it == base })
        val before = instances().map { it.id() }
        val results = DEFAULT_ORDER.map { id ->
            async {
                runCatching { store.saveHomeLayout(base, base.copy(hiddenIds = setOf(id))) }
            }
        }.awaitAll()
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(2, results.count { it.exceptionOrNull() is IllegalStateException })
        assertEquals(1, store.homeLayout.first().hiddenIds.size)
        assertEquals(before, instances().map { it.id() })
        assertEquals(raw, backing.data.first()[legacy])
    }

    @Test fun delayedMigrationRechecksBothKeysInsideTheTransaction() = runBlocking {
        val old = v1(DEFAULT_ORDER, emptyList())
        val expected = DEFAULT_B.copy(isCustomized = true)
        val other = expected.copy(orderedIds = DEFAULT_ORDER.reversed())
        for (updatedLegacy in listOf(true, false)) {
            backing.edit {
                it.remove(current)
                it[legacy] = old
            }
            val delayed = ImplicitDataStore(object : DataStore<Preferences> by backing {
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    if (updatedLegacy) backing.edit { it[legacy] = v1(other.orderedIds, emptyList()) }
                    else store.saveHomeLayout(expected, other)
                    return backing.updateData(transform)
                }
            })
            assertEquals(other, delayed.homeLayout.first())
            assertEquals(other.orderedIds, instances().map { it.module() })
            assertEquals(other, store.homeLayout.first())
        }
    }

    @Test fun failedMigrationDoesNotPublishPartialStateAndCanRetry() = runBlocking {
        val raw = v1(DEFAULT_ORDER, DEFAULT_ORDER)
        backing.edit { it[legacy] = raw }
        val failing = ImplicitDataStore(object : DataStore<Preferences> by backing {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                transform(data.first())
                throw IOException("disk full")
            }
        })
        assertTrue(runCatching { failing.homeLayout.first() }.exceptionOrNull() is IOException)
        assertNull(backing.data.first()[current])
        assertEquals(raw, backing.data.first()[legacy])
        assertEquals(DEFAULT_ORDER.toSet(), store.homeLayout.first().hiddenIds)
        assertEquals(DEFAULT_ORDER, instances().map { it.module() })
    }
}
