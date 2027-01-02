package com.github.gwx90.revenera.feature.home

import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.feature.home.ui.*
import java.io.File
import java.util.Collections
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Wire models belong to the verification tool, not to the device's persistence format.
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
    @get:Rule val temp = TemporaryFolder()
    private val builtIns = with(HomeModuleBindings) { listOf(daily(), shortcuts(), continueReading()) }

    // Frozen v1 behavior used only to check the production UniFFI adapter and CLI.
    private fun reference(input: Input): Output {
        val valid = Regex("""[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)+""")
        val modules = input.modules
        val registered = modules.indices
            .filter { modules[it].apiVersion == 1 && valid.matches(modules[it].id) }
            .groupBy { modules[it].id }.values
            .mapNotNull { group -> group.singleOrNull() ?: group.singleOrNull { modules[it].builtIn } }
            .sortedWith(compareBy({ modules[it].defaultOrder ?: Int.MAX_VALUE }, { modules[it].id }))
        val available = registered.map { modules[it].id }
        val saved = input.config
        val retained = if (saved.schemaVersion == 1 && saved.isCustomized)
            (saved.orderedIds + saved.hiddenIds).filter(valid::matches).distinct() else emptyList()
        val added = available - retained.toSet()
        val order = retained + added
        val hidden = if (retained.isEmpty())
            registered.filterNot { modules[it].builtIn }.mapTo(mutableSetOf()) { modules[it].id }
        else saved.hiddenIds.intersect(retained.toSet()) + added
        return Output(registered, order, hidden,
            order.filter { it in available && it !in hidden },
            order.filter { it in available && it in hidden }, saved.schemaVersion <= 1)
    }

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
            assertEquals(name, expected, reference(input))
            assertEquals(name, expected, client(input))
        }

        val rust = System.getProperty("home.layout.rust") ?: return
        val report = File(checkNotNull(System.getProperty("home.layout.report"))).apply { mkdirs() }
        report.resolve("result.txt").delete()
        val process = ProcessBuilder("cargo", "run", "--locked", "--quiet")
            .directory(File(rust)).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val replies = process.inputStream.bufferedReader()
            process.outputStream.bufferedWriter().use { requests ->
                fun resolve(input: Input): Output {
                    requests.write(Json.encodeToString(input))
                    requests.newLine()
                    requests.flush()
                    return Json.decodeFromString(checkNotNull(replies.readLine()) { "Rust process stopped" })
                }

                val random = Random(SEED)
                val specs = builtIns.map {
                    Module(it.descriptor.id, defaultOrder = it.descriptor.defaultOrder, builtIn = true)
                }
                val cli = Comparison(report, ::reference, ::resolve)
                val bridge = Comparison(report.resolve("uniffi").apply { mkdirs() }, ::reference, ::client)
                fun compare(name: String, input: Input) {
                    cli.compare(name, input)
                    bridge.compare(name, input)
                }
                for (case in fixtures) compare(case.name, case.input)
                repeat(COUNT) { index -> compare("seed=$SEED index=$index", random.input(specs)) }
            }
            check(process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0)
            val result = "Matched ${fixtures.size} fixtures and $COUNT generated inputs (seed=$SEED) including UniFFI"
            report.resolve("result.txt").writeText(result + "\n")
            println(result)
        } finally {
            process.destroyForcibly()
        }
    }

    @Test fun mismatchReportReplaysWithoutUnrelatedSlots() {
        val input = cases().first().input.copy(config = Config(2, listOf("old.first"), listOf("old.second"), true))
        val comparison = Comparison(temp.root, ::reference) { reference(it).copy(canSave = true) }
        assertThrows(IllegalStateException::class.java) { comparison.compare("future version", input) }
        val minimal = Json.decodeFromString<Input>(temp.root.resolve("minimal.json").readText())
        assertEquals(Input(emptyList(), Config(2, emptyList(), emptyList(), false)), minimal)
        assertEquals(input, Json.decodeFromString<Input>(temp.root.resolve("original.json").readText()))
        assertEquals(reference(minimal), Json.decodeFromString<Output>(temp.root.resolve("kotlin.json").readText()))
        assertEquals(true, Json.decodeFromString<Output>(temp.root.resolve("rust.json").readText()).canSave)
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

// Repeat each deletion pass until no single module, slot or flag can be dropped.
private fun minimize(initial: Input, fails: (Input) -> Boolean): Input {
    fun Input.reductions() = sequence {
        for (i in modules.indices) yield(copy(modules = modules.filterIndexed { j, _ -> i != j }))
        for (i in config.orderedIds.indices) {
            yield(copy(config = config.copy(orderedIds = config.orderedIds.filterIndexed { j, _ -> i != j })))
        }
        for (i in config.hiddenIds.indices) {
            yield(copy(config = config.copy(hiddenIds = config.hiddenIds.filterIndexed { j, _ -> i != j })))
        }
        if (config.isCustomized) yield(copy(config = config.copy(isCustomized = false)))
        if (config.schemaVersion != 1) yield(copy(config = config.copy(schemaVersion = 1)))
    }
    var current = initial
    while (true) current = current.reductions().firstOrNull(fails) ?: return current
}

private class Comparison(
    private val report: File,
    private val reference: (Input) -> Output,
    private val rust: (Input) -> Output,
) {
    fun compare(name: String, input: Input) {
        try {
            if (reference(input) == rust(input)) return
            val minimal = minimize(input) { reference(it) != rust(it) }
            report.resolve("minimal.json").writeText(Json.encodeToString(minimal) + "\n")
            report.resolve("kotlin.json").writeText(Json.encodeToString(reference(minimal)))
            report.resolve("rust.json").writeText(Json.encodeToString(rust(minimal)))
        } catch (failure: Exception) {
            report.resolve("original.json").writeText(Json.encodeToString(input) + "\n")
            throw AssertionError("Layout check failed at $name, input saved in $report", failure)
        }
        report.resolve("original.json").writeText(Json.encodeToString(input) + "\n")
        error("Layout mismatch at $name, see $report")
    }
}
