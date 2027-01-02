package com.github.gwx90.revenera.feature.home

import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.feature.home.ui.*
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.Random
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

// Test vectors in protocol/home use a platform-independent schema.
@Serializable
private data class Module(
    val id: String,
    val apiVersion: Int = 1,
    val defaultOrder: Int? = null,
    val builtIn: Boolean = false,
)

@Serializable
private data class Config(
    val schemaVersion: Int,
    val orderedIds: List<String>,
    val hiddenIds: List<String>,
    val isCustomized: Boolean,
) {
    fun saved() = HomeLayoutConfig(schemaVersion, orderedIds, hiddenIds.toSet(), isCustomized)
}

@Serializable
private data class Input(val modules: List<Module>, val config: Config)

@Serializable
private data class Output(
    val registered: List<Int>,
    val order: List<String>,
    val hidden: Set<String>,
    val visibleIds: List<String>,
    val addableIds: List<String>,
    val canSave: Boolean,
)

@Serializable
private data class Case(val name: String, val input: Input, val expected: Output)

private fun cases(): List<Case> =
    Json.decodeFromString(File(checkNotNull(System.getProperty("home.layout.cases"))).readText())

private fun HomeLayoutDraft.output(registered: List<Int>) =
    Output(registered, order, hidden, visibleIds, addableIds, canSave)

private const val SEED = 0x52455631L
private const val COUNT = 10_000

class HomeLayoutContractTest {
    private val builtIns = with(HomeModuleBindings) { listOf(daily(), shortcuts(), continueReading()) }

    // Trust comes from the built-in object, never a plugin flag.
    private fun client(input: Input): Output {
        val modules = input.modules.map { spec ->
            if (spec.builtIn) builtIns.single {
                it.descriptor.run { id == spec.id && apiVersion == spec.apiVersion && defaultOrder == spec.defaultOrder }
            } else TestStatusModule(spec.id, spec.apiVersion, spec.defaultOrder)
        }
        val registry = HomeModuleRegistry(modules.toSet())
        val actual = registry.resolveLayout(input.config.saved())
        return actual.output(registry.available().map(modules::indexOf))
    }

    @Test fun sharedCasesMatchAndroidRegistryAndEditor() {
        val fixtures = cases()
        assertEquals(14, fixtures.size)
        for ((name, input, expected) in fixtures) {
            assertEquals(name, expected, client(input))
        }
    }

    @Test fun seededLayoutsMatchThePreMigrationDigest() {
        // Captured from the v1 reference at b84399b. Only hidden is a set.
        val random = Random(SEED)
        val specs = builtIns.map {
            Module(it.descriptor.id, defaultOrder = it.descriptor.defaultOrder, builtIn = true)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        repeat(COUNT) {
            val output = client(random.input(specs))
            digest.update(Json.encodeToString(output.copy(hidden = output.hidden.toSortedSet())).encodeToByteArray())
        }
        assertEquals("seed=$SEED count=$COUNT",
            "1995c2970c2a13c3e1e81a69fbdfe94e314495c994445d5c033620dcaf115124", digest.digest().toHexString())
    }
}

private fun Random.input(builtIns: List<Module>): Input {
    val pool = builtIns.map { it.id } + listOf(
        "test.a", "test.b", "test.c", "test._9-X", "test." + "a".repeat(91),
        "", "bad id", "noDot", "a..b", ".b", "a.b.", "a.b\n", "中文.id",
    ) + List(4) { "ext${nextInt(5)}.item${nextInt(9)}" }
    fun id() = pool[nextInt(pool.size)]
    val modules = builtIns.filterTo(mutableListOf()) { nextInt(6) != 0 }
    repeat(nextInt(12)) {
        val api = if (nextInt(5) == 0) nextInt(3) else 1
        modules.add(Module(id(), api, if (nextBoolean()) null else nextInt(6) - 1))
    }
    Collections.shuffle(modules, this)
    val version = if (nextInt(5) == 0) nextInt(4) else 1
    fun slots() = List(if (nextInt(20) == 0) 64 else nextInt(16)) { id() }
    return Input(modules, Config(version, slots(), slots(), nextInt(5) != 0))
}
