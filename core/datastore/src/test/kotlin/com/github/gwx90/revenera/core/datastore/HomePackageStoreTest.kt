package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class HomePackageStoreTest {
    private var env = TestStoreEnvironment()
    private val store get() = env.homePackages
    private val protocol = File(checkNotNull(System.getProperty("home.protocol")))
    private val weekly = "community.weekly"
    private val provider = "$weekly.ranking"
    private val grants = mapOf(provider to "source_a")
    private val sources = setOf("source_a", "source_b")
    private val firstId = HomeLayoutConfig.defaultInstanceId(weekly)
    private val copySlot = HomeLayoutConfig.newCopySlot(2)
    private val secondId = copySlot.removePrefix("@")
    private val secondConfig = HomeInstanceConfig(provider, "$weekly.grid", "source_b", "week", granted = true)

    @After fun close() = env.close()

    private suspend fun sample(name: String) = protocol.resolve("signed/$name.rvp").inputStream().use { store.review(it) }
    private suspend fun current() = store.installed.first().single()

    @Test fun instanceSourcesComponentsAndGrantsSurviveReopenButNeverCrossSlots() = runBlocking {
        store.install(sample("weekly-ranking-1.2.0"), true, grants, sources)
        val installed = current()
        val first = HomeInstanceConfig(provider, "$weekly.list", "source_a", granted = true)
        assertEquals(first, installed.configuration(firstId))
        assertEquals(HomeInstanceConfig(provider, "$weekly.list"), installed.configuration(secondId))
        assertEquals(listOf("$weekly.list", "$weekly.grid"),
            installed.manifest.compatibleComponents(installed.manifest.providers.single()).map { it.componentId })
        store.configureInstance(installed, secondId, secondConfig, sources)
        rejected { store.configureInstance(installed, firstId, first.copy(period = "day"), sources) }
        store.configureInstance(current(), firstId, first.copy(period = "day"), sources)
        env = env.reopen()
        val pkg = current()
        assertEquals(first.copy(period = "day"), pkg.configuration(firstId))
        assertEquals(secondConfig, pkg.configuration(secondId))
        assertTrue(pkg.permits("1.2.0", secondId, provider, "ranking.query", "source_b"))
        assertFalse(pkg.permits("1.2.0", secondId, provider, "ranking.query", "source_a"))
        assertFalse(pkg.permits("1.2.0", firstId, provider, "ranking.query", "source_b"))
        assertFalse(pkg.permits("1.3.0", secondId, provider, "ranking.query", "source_b"))
        assertFalse(pkg.permits("1.2.0", secondId, provider, "history.read", "source_b"))
        assertFalse(pkg.permits("1.2.0", secondId, "other.provider", "ranking.query", "source_b"))
        store.configure(current(), true, mapOf(provider to "source_b"), sources)
        assertEquals(first.copy(sourceKey = "source_b"), current().configuration(firstId))
        assertEquals(secondConfig, current().configuration(secondId))
        store.configureInstance(current(), firstId, first.copy(granted = false))
        assertTrue(current().grants.isEmpty())
        assertFalse(current().permits("1.2.0", firstId, provider, "ranking.query", "source_a"))
        assertTrue(current().permits("1.2.0", secondId, provider, "ranking.query", "source_b"))
    }

    @Test fun instanceSelectionRejectsUnknownKeysWrongTypesDisabledSourcesAndOversizeValues() = runBlocking {
        store.install(sample("weekly-ranking-1.2.0"), true)
        val before = current()
        for (bad in listOf("other.instance", copySlot, HomeLayoutConfig.defaultInstanceId("other.id"))) {
            rejected { store.configureInstance(before, bad, secondConfig, sources) }
        }
        for (bad in listOf(secondConfig.copy(sourceKey = null), secondConfig.copy(sourceKey = "disabled"),
            secondConfig.copy(sourceKey = " "), secondConfig.copy(period = "漫".repeat(129)),
            secondConfig.copy(providerId = "other.ranking"), secondConfig.copy(componentId = "other.list"))) {
            rejected { store.configureInstance(before, secondId, bad, sources) }
        }
        assertEquals(before, current())
        store.install(sample("continue-reading-1.0.0"), true)
        val recent = store.installed.first().single { it.manifest.pluginId == "demo.home" }
        val ok = recent.configuration(secondId).copy(granted = true)
        rejected { store.configureInstance(recent, secondId, ok.copy(sourceKey = "source_a"), sources) }
        rejected { store.configureInstance(recent, secondId, ok.copy(period = "week")) }
        store.configureInstance(recent, secondId, ok)
        val updated = store.installed.first().single { it.manifest.pluginId == "demo.home" }
        assertTrue(updated.permits("1.0.0", secondId, "demo.home.recent", "history.read", null))
        assertTrue(updated.grants.isEmpty())
    }

    @Test fun removalRevokesOnlyItsBindingAndStopUpgradeUninstallCannotResurrectConsent() = runBlocking {
        store.install(sample("weekly-ranking-1.2.0"), true, grants, sources)
        store.configureInstance(current(), secondId, secondConfig, sources)
        val initial = current()
        store.removeInstances(weekly, setOf(firstId))
        assertEquals(secondConfig, current().configuration(secondId))
        assertTrue(current().grants.isEmpty())
        rejected { store.configureInstance(initial, firstId, secondConfig, sources) }
        store.removeInstances(weekly, setOf(secondId))
        val cleared = current()
        assertEquals(HomeInstanceConfig(provider, "$weekly.list"), cleared.configuration(secondId))
        store.removeInstances(weekly, setOf(secondId))
        assertEquals(cleared, current())
        store.configureInstance(cleared, secondId, secondConfig, sources)
        store.configure(current(), false, emptyMap())
        rejected { store.configureInstance(current(), secondId, secondConfig, sources) }
        store.configure(current(), true, grants, sources)
        assertEquals(secondConfig.copy(granted = false), current().configuration(secondId))
        store.configureInstance(current(), secondId, secondConfig, sources)
        store.install(sample("weekly-ranking-1.3.0"), false)
        assertEquals(secondConfig.copy(granted = false), current().configuration(secondId))
        assertFalse(current().permits("1.3.0", secondId, provider, "ranking.query", "source_b"))
        store.uninstall(current())
        store.removeInstances(weekly, setOf(secondId))
        store.install(sample("weekly-ranking-1.3.0"), false)
        assertEquals(HomeInstanceConfig(provider, "$weekly.list"), current().configuration(secondId))
    }

    @Test fun incompatiblePairCannotBeChosenAndUpgradeCannotRecyclePermissionsWithTheSameIds() = runBlocking {
        val old = manifest().replace("view.ranked-list", "view.comic-grid")
        val source = old.replace("\"view.comic-grid\"]", "\"view.comic-grid\",\"view.continue-reading\"]")
            .replace("\"components\":[", "\"components\":[{\"componentId\":\"$weekly.card\",\"capability\":\"view.continue-reading\"},")
        store.install(store.review(pack(source).inputStream()), true)
        val before = current()
        assertEquals("$weekly.list", before.configuration(firstId).componentId)
        rejected { store.configureInstance(before, secondId, secondConfig.copy(componentId = "$weekly.card"), sources) }
        store.configureInstance(before, secondId, secondConfig.copy(componentId = "$weekly.list"), sources)
        val changed = old.replace("2.0.0", "2.0.1").replace("data.source-ranking", "data.recent-reading")
            .replace("query-ranking", "resume")
        store.install(store.review(pack(changed).inputStream()), false)
        val updated = current()
        assertEquals(HomeInstanceConfig(provider, "$weekly.list"), updated.configuration(secondId))
        assertFalse(updated.permits("2.0.1", secondId, provider, "history.read", null))
    }

    @Test fun capabilityTablesMatchTheSharedProtocol() {
        fun rules(name: String) = Json.parseToJsonElement(protocol.resolve(name).readText()).jsonObject
        fun JsonElement.strings() = jsonArray.map { it.jsonPrimitive.content }.toSet()
        val actions = rules("actions.json").mapValues { (_, spec) ->
            spec.jsonObject.getValue("permission").jsonPrimitive.content to spec.jsonObject.getValue("actions").strings()
        }
        assertEquals(actions, providerRules)
        val components = rules("presentation.json").getValue("components").jsonObject
        assertEquals(components.mapValues { it.value.jsonObject.getValue("accepts").strings() }, viewRules)
    }

    @Test fun zipChecksApplyBeforeAnIdentityHasBeenClaimed() = runBlocking {
        val good = pack(manifest())
        val name = "manifest.json".encodeToByteArray()
        val directoryName = good.indices.last { i ->
            i + name.size <= good.size && name.indices.all { good[i + it] == name[it] }
        }
        val changedDirectory = good.clone().also { it[directoryName] = 'M'.code.toByte() }
        for (bad in listOf(changedDirectory, good.copyOf(good.size - 1), good + 0.toByte(),
            pack(manifest(), "../manifest.json"), pack(manifest(), "folder/manifest.json"),
            pack(manifest(), compressed = true), pack(manifest(), extra = "index.js"))) {
            rejected { store.review(bad.inputStream()) }
        }
        assertTrue(store.installed.first().isEmpty())
        assertEquals(weekly, store.review(good.inputStream()).manifest.pluginId)
    }

    @Test fun signedExamplesRequireExplicitTrustAndSourceSpecificGrants() = runBlocking {
        val review = sample("weekly-ranking-1.2.0")
        assertEquals(weekly, review.manifest.pluginId)
        assertTrue(review.needsTrust)
        assertTrue(store.installed.first().isEmpty())
        rejected { store.install(review, false) }
        rejected { store.install(review, true, grants) }
        rejected { store.install(review, true, mapOf(provider to null), sources) }
        rejected { store.install(review, true, mapOf("other.provider" to null)) }
        store.install(review, true, grants, sources)
        val app = current()
        val instance = HomeLayoutConfig.defaultInstanceId(weekly)
        fun allowed(ver: String = "1.2.0", key: String = instance, id: String = provider,
                    name: String = "ranking.query", source: String? = "source_a") =
            app.permits(ver, key, id, name, source)
        assertTrue(allowed())
        assertFalse(allowed(source = "source_b"))
        assertFalse(allowed(source = null))
        assertFalse(allowed(name = "history.read"))
        assertFalse(allowed(key = "other.instance"))
        assertFalse(allowed(ver = "1.3.0"))
        assertFalse(allowed(id = "other.provider"))
        assertFalse(env.settings.backupSnapshot().toString().contains(weekly))
        assertNull(env.implicit.webdavPendingUpload.first())
        assertEquals(HomeLayoutConfig.DEFAULT_B, env.implicit.homeLayout.first())
        env = env.reopen()
        assertEquals(app, current())
    }

    @Test fun pauseUpdateReauthorizeUninstallAndReinstallAreIndependentOfHomeVisibility() = runBlocking {
        val initial = sample("weekly-ranking-1.2.0")
        store.install(initial, true, grants, sources)
        val first = current()
        val stale = sample("weekly-ranking-1.3.0")
        store.configure(first, false, emptyMap())
        assertFalse(current().enabled)
        rejected { store.install(stale, true) }
        rejected { store.uninstall(first) }
        val next = sample("weekly-ranking-1.3.0")
        assertFalse(next.needsTrust)
        rejected { store.install(next, false, grants, sources) }
        store.install(next, false)
        val updated = current()
        assertFalse(updated.enabled)
        assertEquals("1.3.0", updated.manifest.pluginVersion)
        assertTrue(updated.grants.isEmpty())
        rejected { sample("weekly-ranking-1.2.0") }
        rejected { sample("weekly-ranking-1.3.0") }
        store.configure(updated, true, grants, sources)
        assertTrue(current().enabled)
        assertEquals(grants, current().grants)
        store.configure(current(), true, emptyMap())
        assertTrue(current().grants.isEmpty())
        store.uninstall(current())
        assertTrue(store.installed.first().isEmpty())
        rejected { sample("weekly-ranking-1.2.0") }
        store.install(sample("weekly-ranking-1.3.0"), false)
        assertTrue(current().grants.isEmpty())
        store.install(sample("continue-reading-1.0.0"), true)
        assertEquals(2, store.installed.first().size)
    }

    @Test fun truncatedUpdateKeepsTheDamageMessageAndBothSavedGrants() = runBlocking {
        store.install(sample("weekly-ranking-1.2.0"), true, grants, sources)
        store.configureInstance(current(), secondId, secondConfig, sources)
        val before = current()
        val saved = env.homePackagesFile.readBytes()
        val bytes = protocol.resolve("signed/weekly-ranking-1.3.0.rvp").readBytes()
        val failure = runCatching {
            store.review(bytes.copyOf(bytes.size - 1).inputStream(), before)
        }.exceptionOrNull()
        assertTrue(failure is HomePackageProblem)
        assertEquals("模块包损坏、未签名或格式不受支持", failure?.message)
        assertArrayEquals(saved, env.homePackagesFile.readBytes())
        env = env.reopen()
        assertEquals(before, current())
    }

    @Test fun rejectedUpdatesDoNotReplaceOrAuthorizeTheInstalledPackage() = runBlocking {
        store.install(sample("weekly-ranking-1.2.0"), true, grants, sources)
        store.configureInstance(current(), secondId, secondConfig, sources)
        val before = current()
        val bytesBefore = env.homePackagesFile.readBytes()
        val raw = protocol.resolve("signed/weekly-ranking-1.3.0.rvp").readBytes()
        val tampered = raw.clone().apply { this[60] = (this[60].toInt() xor 1).toByte() }
        for (bytes in listOf(tampered, raw.copyOf(raw.size - 1), raw + 0.toByte(), ByteArray(32769),
            protocol.resolve("samples/weekly-ranking.rvp").readBytes(), pack(manifest()))) {
            rejected { store.review(bytes.inputStream()) }
            assertEquals(before, current())
        }
        rejected { protocol.resolve("signed/continue-reading-1.0.0.rvp").inputStream().use { store.review(it, before) } }
        assertArrayEquals(bytesBefore, env.homePackagesFile.readBytes())
        store.uninstall(before)
        rejected { store.review(pack(manifest()).inputStream()) }
    }

    @Test fun failedUpgradePreservesBothBindingsOnDiskAndReinstallKeepsLayoutWithoutGrants() = runBlocking {
        store.install(sample("weekly-ranking-1.2.0"), true)
        val first = HomeInstanceConfig(provider, "$weekly.list", "source_a", "day", granted = true)
        store.configureInstance(current(), firstId, first, sources)
        store.configureInstance(current(), secondId, secondConfig, sources)
        val layout = HomeLayoutConfig(orderedIds = listOf(copySlot) + HomeLayoutConfig.DEFAULT_ORDER + weekly,
            hiddenIds = setOf(weekly), isCustomized = true, copies = mapOf(copySlot to weekly))
        env.implicit.saveHomeLayout(HomeLayoutConfig.DEFAULT_B, layout)
        val before = current()
        val bytes = env.homePackagesFile.readBytes()
        val update = sample("weekly-ranking-1.3.0")
        assertEquals(before, update.previous)

        // Block the real DataStore write before atomic replacement, even on privileged CI runners.
        val scratch = File("${env.homePackagesFile}.tmp")
        check(scratch.mkdir())
        val failure = runCatching { store.install(update, false) }.exceptionOrNull()
        assertTrue("Expected an I/O failure, got $failure", failure is IOException)
        if (scratch.exists()) check(scratch.delete())
        assertArrayEquals(bytes, env.homePackagesFile.readBytes())
        assertEquals(before, current())

        env = env.reopen()
        val recovered = current()
        assertEquals(before, recovered)
        assertEquals(first, recovered.configuration(firstId))
        assertEquals(secondConfig, recovered.configuration(secondId))
        assertTrue(recovered.permits("1.2.0", firstId, provider, "ranking.query", "source_a"))
        assertTrue(recovered.permits("1.2.0", secondId, provider, "ranking.query", "source_b"))
        assertEquals(layout, env.implicit.homeLayout.first())

        store.uninstall(recovered)
        env = env.reopen()
        assertTrue(store.installed.first().isEmpty())
        assertEquals(layout, env.implicit.homeLayout.first())
        store.install(sample("weekly-ranking-1.2.0"), false)
        env = env.reopen()
        val fresh = current()
        assertTrue(fresh.grants.isEmpty())
        assertTrue(fresh.instances.isEmpty())
        for (id in listOf(firstId, secondId)) {
            assertEquals(HomeInstanceConfig(provider, "$weekly.list"), fresh.configuration(id))
            for (source in sources) {
                assertFalse(fresh.permits("1.2.0", id, provider, "ranking.query", source))
            }
        }
        assertEquals(layout, env.implicit.homeLayout.first())

        store.uninstall(fresh)
        env.implicit.forgetHomePackage(weekly)
        env = env.reopen()
        assertEquals(HomeLayoutConfig.DEFAULT_B, env.implicit.homeLayout.first())
    }

    @Test fun badSignaturesUnsupportedManifestsAndConflictingDeclarationsAreRejectedBeforeConsent() = runBlocking {
        val source = manifest()
        val bad = listOf(
            source.replace("\"hostApiVersion\":1", "\"hostApiVersion\":2"),
            source.replace("\"manifestVersion\":1", "\"manifestVersion\":2"),
            source.replace("community.weekly", "revenera.weekly"),
            source.replace("2.0.0", "02.0.0"),
            source.replace("query-ranking", "resume"),
            source.replace("data.source-ranking", "data.unavailable"),
            source.replace("view.ranked-list", "view.action-group"),
            source.replace("community.weekly.ranking", "other.name.ranking"),
            source.replace("community.weekly.list", "community.weekly.ranking"),
            source.replaceFirst("{", "{\"script\":\"test\","),
            source.replaceFirst("{", "{\"hostApiVersion\":1,"),
            "[".repeat(8192), "a".repeat(16385)
        )
        for (json in bad) rejected { store.review(pack(json).inputStream()) }
        rejected { store.review(pack(source, sign = manifest("2.1.0")).inputStream()) }
        val valid = store.review(pack(source).inputStream())
        store.install(valid, true)
        rejected { store.review(pack(source.replace("community.weekly", "community.weekly.list")).inputStream()) }
        assertEquals(weekly, current().manifest.pluginId)
    }

    @Test fun samePublisherCannotReplaceAnUninstalledVersionWithADifferentManifest() = runBlocking {
        val first = manifest()
        store.install(store.review(pack(first).inputStream()), true)
        store.uninstall(current())
        val changed = first.replace("query-ranking", "open-details")
        rejected { store.review(pack(changed).inputStream()) }
        val original = store.review(pack(first).inputStream())
        assertFalse(original.needsTrust)
        store.install(original, false)
        assertEquals("2.0.0", current().manifest.pluginVersion)
    }

    @Test fun numericVersionOrderAndAtomicWriteFailures() = runBlocking {
        store.install(store.review(pack(manifest("1.9.0")).inputStream()), true, grants, sources)
        val before = current()
        val update = store.review(pack(manifest("1.10.0")).inputStream(), before)
        for (failure in listOf(IOException("disk full"), CancellationException("interrupted"))) {
            val broken = HomePackageStore(object : DataStore<Preferences> by env.homePackagesDataStore {
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    transform(data.first())
                    throw failure
                }
            })
            assertSame(failure, runCatching { broken.install(update, false) }.exceptionOrNull())
            assertEquals(before, current())
        }
        val result = List(2) { async { runCatching { store.install(update, false) } } }.awaitAll()
        assertEquals(1, result.count { it.isSuccess })
        assertEquals("1.10.0", current().manifest.pluginVersion)
        assertTrue(current().grants.isEmpty())
    }

    private suspend fun rejected(action: suspend () -> Unit) {
        val error = runCatching { action() }.exceptionOrNull()
        assertTrue("Expected a package rejection, got $error", error is HomePackageProblem)
    }

    private fun manifest(version: String = "2.0.0") =
        """{"manifestVersion":1,"pluginId":"community.weekly","pluginVersion":"$version","hostApiVersion":1,"requiredCapabilities":["data.source-ranking","view.ranked-list"],"providers":[{"providerId":"community.weekly.ranking","capability":"data.source-ranking","actions":["query-ranking"]}],"components":[{"componentId":"community.weekly.list","capability":"view.ranked-list"}]}"""

    private fun pack(text: String, name: String = "manifest.json", compressed: Boolean = false,
                     extra: String? = null, sign: String = text): ByteArray {
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(publisher.private)
            update("ReVenera RVP v1\u0000".encodeToByteArray())
            update(sign.encodeToByteArray())
        }.sign()
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun put(path: String, body: ByteArray) {
                zip.putNextEntry(ZipEntry(path).apply {
                    if (!compressed) {
                        method = ZipEntry.STORED
                        size = body.size.toLong()
                        crc = CRC32().also { it.update(body) }.value
                    }
                })
                zip.write(body)
                zip.closeEntry()
            }
            put(name, text.encodeToByteArray())
            put("publisher.der", publisher.public.encoded)
            put("signature.bin", signature)
            if (extra != null) put(extra, byteArrayOf(0))
        }
        return bytes.toByteArray()
    }

    companion object {
        private val publisher: KeyPair by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair() }
    }
}
