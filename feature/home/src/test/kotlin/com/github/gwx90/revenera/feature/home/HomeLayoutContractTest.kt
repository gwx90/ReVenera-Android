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

    @Test fun resolverReceivesOnlyRegisteredEntriesInDefaultOrderAndUnmodifiedConfig() {
        val extra = TestStatusModule()
        val entries = HomeLayoutConfig.DEFAULT_ORDER.map { HomeLayoutEntry(it, false) } +
            HomeLayoutEntry(extra.descriptor.id, true)
        val config = HomeLayoutConfig(2, listOf("missing.item"), setOf("hidden.item"), true)
        val modules = builtIns.reversed().toSet() + listOf(extra, TestStatusModule(api = 2), TestStatusModule(" "))
        val resolver = HomeLayoutResolver { registered, saved ->
            assertEquals(entries, registered)
            assertEquals(config, saved)
            KotlinHomeLayoutResolver.resolve(emptyList(), saved)
        }
        val result = HomeModuleRegistry(modules, resolver).resolveLayout(config)
        assertEquals(emptyList<String>(), result.order)
        assertEquals(false, result.canSave)
    }

    private fun android(input: Input) = evaluate(input) { HomeModuleRegistry(it, KotlinHomeLayoutResolver) }
    private fun client(input: Input) = evaluate(input, ::HomeModuleRegistry)

    // Trust comes from the built-in object, never a plugin flag.
    private fun evaluate(input: Input, register: (Set<HomeModule>) -> HomeModuleRegistry): Output {
        val modules = input.modules.map { spec ->
            if (spec.builtIn) builtIns.single {
                it.descriptor.run { id == spec.id && apiVersion == spec.apiVersion && defaultOrder == spec.defaultOrder }
            } else TestStatusModule(spec.id, spec.apiVersion, spec.defaultOrder)
        }
        val registry = register(modules.toSet())
        val actual = registry.resolveLayout(input.config.saved())
        return actual.output(registry.available().map(modules::indexOf))
    }

    @Test fun sharedCasesMatchAndroidRegistryAndEditor() {
        val fixtures = cases()
        check(fixtures.isNotEmpty())
        val native = java.lang.Boolean.getBoolean("home.layout.native")
        val shadow = java.lang.Boolean.getBoolean("home.layout.shadow")
        val rollout = platformHomeLayoutResolver as? HomeLayoutRollout
        assertEquals(native || shadow, rollout != null)
        for ((name, input, expected) in fixtures) assertEquals(name, expected, client(input))
        if (shadow) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (rollout?.status == null && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals(LayoutStatus.SHADOW_MATCH, rollout?.status)
        }
        if (native) assertEquals(LayoutStatus.RUST_ACTIVE, rollout?.status)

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
                val cli = Comparison(report, ::android, ::resolve)
                val bridge = if (native) {
                    Comparison(report.resolve("uniffi").apply { mkdirs() }, ::android, ::client)
                } else null
                fun compare(name: String, input: Input) {
                    cli.compare(name, input)
                    bridge?.compare(name, input)
                }
                for (case in fixtures) compare(case.name, case.input)
                repeat(COUNT) { index -> compare("seed=$SEED index=$index", random.input(specs)) }
            }
            check(process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0)
            if (native) assertEquals(LayoutStatus.RUST_ACTIVE, rollout?.status)
            val result = "Matched ${fixtures.size} fixtures and $COUNT generated inputs (seed=$SEED)" +
                if (native) " including UniFFI" else ""
            report.resolve("result.txt").writeText(result + "\n")
            println(result)
        } finally {
            process.destroyForcibly()
        }
    }

    @Test fun mismatchReportReplaysWithoutUnrelatedSlots() {
        val input = cases().first().input.copy(config = Config(2, listOf("old.first"), listOf("old.second"), true))
        val comparison = Comparison(temp.root, ::android) { android(it).copy(canSave = true) }
        assertThrows(IllegalStateException::class.java) { comparison.compare("future version", input) }
        val minimal = Json.decodeFromString<Input>(temp.root.resolve("minimal.json").readText())
        assertEquals(Input(emptyList(), Config(2, emptyList(), emptyList(), false)), minimal)
        assertEquals(input, Json.decodeFromString<Input>(temp.root.resolve("original.json").readText()))
        assertEquals(android(minimal), Json.decodeFromString<Output>(temp.root.resolve("kotlin.json").readText()))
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
    private val android: (Input) -> Output,
    private val rust: (Input) -> Output,
) {
    fun compare(name: String, input: Input) {
        try {
            if (android(input) == rust(input)) return
            val minimal = minimize(input) { android(it) != rust(it) }
            report.resolve("minimal.json").writeText(Json.encodeToString(minimal) + "\n")
            report.resolve("kotlin.json").writeText(Json.encodeToString(android(minimal)))
            report.resolve("rust.json").writeText(Json.encodeToString(rust(minimal)))
        } catch (failure: Exception) {
            report.resolve("original.json").writeText(Json.encodeToString(input) + "\n")
            throw AssertionError("Layout check failed at $name, input saved in $report", failure)
        }
        report.resolve("original.json").writeText(Json.encodeToString(input) + "\n")
        error("Layout mismatch at $name, see $report")
    }
}
