package com.github.gwx90.revenera.core.datastore

import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import legacy.datastore.HomePackageStore as A3Store
import legacy.model.HomeLayoutConfig as A3Layout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Compiled only by compatibility/android.sh. Every host transition closes and reopens the file. */
class HomeCompatibilityTest {
    private val matrix = File(checkNotNull(System.getProperty("compatibility.matrix")))
        .let { Json.parseToJsonElement(it.readText()).jsonObject.getValue("androidUpgrade").jsonObject }
    private val protocol = File(checkNotNull(System.getProperty("home.protocol")))
    private val id = matrix.getValue("pluginId").jsonPrimitive.content
    private val versions = matrix.getValue("versions").jsonArray.map { it.jsonPrimitive.content }
    private val provider = "$id.ranking"
    private val grant = mapOf(provider to "source_a")
    private val defaultId = HomeLayoutConfig.defaultInstanceId(id)
    private var env = TestStoreEnvironment()

    @After fun close() = env.close()

    private fun weekly(version: String) = protocol.resolve("signed/weekly-ranking-$version.rvp").inputStream()

    @Test fun incompatibleHostAndManifestVersionsAreRejectedByBothParsers() {
        val manifest = ZipInputStream(weekly(versions.last())).use {
            assertEquals("manifest.json", it.nextEntry.name)
            it.readBytes().decodeToString()
        }
        for (field in listOf("manifestVersion", "hostApiVersion")) {
            val future = manifest.replace("\"$field\":1", "\"$field\":2")
            assertTrue(future != manifest)
            val payload = future.encodeToByteArray()
            assertTrue(runCatching { parseHomeManifest(payload) }.exceptionOrNull() is HomePackageProblem)
            assertTrue(runCatching { legacy.datastore.parseHomeManifest(payload) }
                .exceptionOrNull() is legacy.datastore.HomePackageProblem)
        }
    }

    @Test fun olderHostAcceptsCompatibleNewerPackage() = runBlocking {
        val old = A3Store(env.homePackagesDataStore)
        val review = weekly(versions.last()).use { old.review(it) }
        assertEquals(versions.last(), review.manifest.pluginVersion)
        old.install(review, true, grant, grant.values.toSet())
        env = env.reopen()
        val pkg = A3Store(env.homePackagesDataStore).installed.first().single()
        assertTrue(pkg.permits(versions.last(), A3Layout.defaultInstanceId(id), provider, "ranking.query", "source_a"))
    }

    @Test fun currentHostInstallsOlderPackageDirectly() = runBlocking {
        val version = versions.first()
        val review = weekly(version).use { env.homePackages.review(it) }
        env.homePackages.install(review, true)
        env = env.reopen()
        val pkg = env.homePackages.installed.first().single()
        assertEquals(id, pkg.manifest.pluginId)
        assertEquals(version, pkg.manifest.pluginVersion)
        assertTrue(pkg.grants.isEmpty())
    }

    @Test fun currentHostUpgradesOldPackageAndProtectsNewSettingsAcrossRollback() = runBlocking {
        val (before, after) = versions
        val old = A3Store(env.homePackagesDataStore)
        val install = weekly(before).use { old.review(it) }
        old.install(install, true, grant, grant.values.toSet())
        env = env.reopen()
        val today = env.homePackages
        val original = today.installed.first().single()
        assertEquals(id, original.manifest.pluginId)
        assertTrue(original.permits(before, defaultId, provider, "ranking.query", "source_a"))
        val upgrade = weekly(after).use { today.review(it, original) }
        assertFalse(upgrade.needsTrust)
        today.install(upgrade, false)
        val updated = today.installed.first().single()
        assertEquals(after, updated.manifest.pluginVersion)
        assertTrue(updated.grants.isEmpty())
        assertFalse(updated.permits(after, defaultId, provider, "ranking.query", "source_a"))
        val copy = HomeLayoutConfig.newCopySlot(2).removePrefix("@")
        val config = HomeInstanceConfig(provider, "$id.grid", "source_b", "week", granted = true)
        today.configureInstance(updated, copy, config, setOf("source_b"))
        env = env.reopen()
        val saved = env.homePackagesFile.readBytes()
        val rollback = A3Store(env.homePackagesDataStore)
        // A3's strict decoder cannot interpret per-instance grants. Reading or writing must fail closed.
        assertTrue(runCatching { rollback.installed.first() }.exceptionOrNull() is SerializationException)
        assertTrue(runCatching { rollback.install(install, true) }.exceptionOrNull() is SerializationException)
        env = env.reopen()
        assertArrayEquals(saved, env.homePackagesFile.readBytes())
        val restored = env.homePackages.installed.first().single()
        assertEquals(config, restored.configuration(copy))
        assertTrue(restored.permits(after, copy, provider, "ranking.query", "source_b"))
        assertFalse(restored.permits(after, defaultId, provider, "ranking.query", "source_b"))
        val rejected = runCatching { weekly(before).use { env.homePackages.review(it) } }
        assertTrue(rejected.exceptionOrNull() is HomePackageProblem)
        assertArrayEquals(saved, env.homePackagesFile.readBytes())
    }
}
