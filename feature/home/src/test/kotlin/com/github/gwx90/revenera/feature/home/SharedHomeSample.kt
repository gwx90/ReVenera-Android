package com.github.gwx90.revenera.feature.home

import com.github.gwx90.revenera.core.datastore.HomeInstanceConfig
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import java.io.File
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.assertEquals

/** Bind the shared home case to Android's signed modules and device-local slot IDs. */
internal suspend fun HomeTestEnvironment.prepareSharedHome(): List<Pair<String, String>> {
    val samples = File(checkNotNull(System.getProperty("home.acceptance")))
    fun read(name: String) = JSONObject(File(samples, "$name.json").readText())
    val host = read("host")
    val layout = read("layout").getJSONArray("instances")
    val slots = listOf("demo.home", "community.weekly", HomeLayoutConfig.newCopySlot(2))
    val initial = HomeLayoutConfig.DEFAULT_B
    val placed = initial.copy(orderedIds = initial.orderedIds + slots, hiddenIds = initial.orderedIds.toSet(),
        copies = mapOf(slots.last() to "community.weekly"), isCustomized = true)

    // The app still requires signatures. test_sign.py checks both manifests against P4.
    for (file in listOf("continue-reading-1.0.0.rvp", "weekly-ranking-1.2.0.rvp")) {
        val archive = File(checkNotNull(System.getProperty("home.package.samples")), file)
        packages.install(archive.inputStream().use { packages.review(it) }, true)
    }
    val record = host.getJSONArray("history").getJSONObject(0)
    val progress = record.getJSONObject("progress")
    history.recordVisit(HistoryRecord(record.getString("comicId"), record.getString("title"),
        "", 1, record.getString("sourceKey"), ep = progress.getInt("episode"), page = progress.getInt("page"),
        chapterGroup = progress.getInt("chapterGroup"), eid = progress.getString("chapterId"),
        maxPage = progress.getInt("maxPage")))
    val sources = host.getJSONObject("sources")
    val keys = sources.keys().asSequence().toSet()
    for (key in keys) {
        val books = sources.getJSONObject(key).getJSONArray("week")
        manager.install("""
            class Rank extends ComicSource {
                key = '$key'; name = '$key'; version = '1.0.0';
                categoryComics = {ranking: {options:['week-本周'], load(period, page) {
                    if (period !== 'week' || page !== 1) throw Error('unexpected query');
                    return {comics:$books.map(b => ({id:b.comicId, title:b.title})), maxPage:1};
                }}};
            }
        """.trimIndent(), "$key.js")
    }
    val grants = host.getJSONArray("grants")
    for ((index, slot) in slots.withIndex()) {
        val binding = layout.getJSONObject(index)
        val pkg = packages.installed.first().single { it.manifest.pluginId == binding.getString("pluginId") }
        val provider = pkg.manifest.providers.single { it.providerId == binding.getString("providerId") }
        val granted = (0 until grants.length()).any {
            val grant = grants.getJSONObject(it)
            grant.getString("instanceId") == binding.getString("instanceId") &&
                grant.getString("pluginId") == pkg.manifest.pluginId &&
                grant.getString("version") == pkg.manifest.pluginVersion &&
                grant.getString("providerId") == provider.providerId && grant.getString("name") == provider.permission &&
                grant.get("sourceKey") == binding.get("sourceKey")
        }
        val config = HomeInstanceConfig(provider.providerId, binding.getString("componentId"),
            if (binding.isNull("sourceKey")) null else binding.getString("sourceKey"),
            binding.getJSONObject("filters").optJSONArray("period")?.getString(0), granted)
        packages.configureInstance(pkg, placed.instanceId(slot), config, keys)
    }
    implicit.saveHomeLayout(initial, placed)

    val expected = read("expected").getJSONObject("cases").getJSONArray("home")
    val targets = mutableListOf<Pair<String, String>>()
    for ((index, slot) in slots.withIndex()) {
        val panel = expected.getJSONObject(index)
        assertEquals(panel.getString("instanceId"), layout.getJSONObject(index).getString("instanceId"))
        val commands = panel.getJSONArray("commands")
        for (row in 0 until commands.length()) {
            val command = commands.getJSONObject(row)
            val source = command.getString("sourceKey")
            val id = command.getString("comicId")
            val route = when (command.getString("action")) {
                "resume" -> "resume/$source/$id/" + listOf("episode", "page", "chapterGroup")
                    .joinToString("/") { command.getInt(it).toString() }
                "open-details" -> "open/$source/$id/" + sharedCoverKey("home.${placed.instanceId(slot)}", source, id)
                else -> error("Unexpected click command")
            }
            targets += panel.getJSONArray("items").getJSONObject(row).getString("title") to route
        }
    }
    return targets
}
