package com.github.gwx90.revenera.core.database

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReVeneraDatabaseSchemaTest {

    private lateinit var db: ReVeneraDatabase

    private val schemaFile = File(
        "schemas/com.github.gwx90.revenera.core.database.ReVeneraDatabase/1.json",
    )

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun createsAllEightNormalizedTables() {
        val names = mutableSetOf<String>()
        db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'")
            .use { cursor ->
                while (cursor.moveToNext()) names.add(cursor.getString(0))
            }
        val tables = ReVeneraDatabase.TABLES
        tables.forEach { table ->
            assertTrue("missing table $table in $names", names.contains(table))
        }
        assertEquals(8, tables.size)
        assertTrue(names.contains("room_master_table"))
    }

    @Test
    fun foreignKeyEnforcementIsOn() {
        val enabled = db.openHelper.readableDatabase
            .query("PRAGMA foreign_keys")
            .use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
        assertEquals(1, enabled)
    }

    @Test
    fun exportsVersionOneSchemaToDisk() {
        assertTrue("schema not exported at ${schemaFile.absolutePath}", schemaFile.exists())
        val database = Json.parseToJsonElement(schemaFile.readText()).jsonObject["database"]!!
            .jsonObject
        assertEquals(1, database["version"]!!.jsonPrimitive.int)
        val entities = database["entities"]!!.jsonArray.map {
            it.jsonObject["tableName"]!!.jsonPrimitive.content
        }
        assertEquals(ReVeneraDatabase.TABLES.toSet(), entities.toSet())
    }

    @Test
    fun historyAndFavoriteIndicesAreDeclaredInTheSchema() {
        val entities = Json.parseToJsonElement(schemaFile.readText()).jsonObject["database"]!!
            .jsonObject["entities"]!!.jsonArray.map { it.jsonObject }
        fun indexNames(table: String): Set<String> =
            entities.first { it["tableName"]!!.jsonPrimitive.content == table }["indices"]!!
                .jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
        assertTrue(indexNames("history").contains("idx_history_updated_at"))
        assertTrue(indexNames("favorite_items").contains("idx_fav_folder_order"))
        assertTrue(indexNames("favorite_items").contains("idx_fav_comic_lookup"))
    }

    @Test
    fun foreignKeysAreDeclaredInTheSchema() {
        // A composite parent key yields one pragma row per column pair.
        assertEquals(
            1,
            db.openHelper.readableDatabase
                .query("SELECT COUNT(DISTINCT id) FROM pragma_foreign_key_list('image_favorite_items')")
                .use { cursor -> cursor.moveToFirst(); cursor.getInt(0) },
        )
        assertTrue(
            db.openHelper.readableDatabase
                .query("SELECT COUNT(*) FROM pragma_foreign_key_list('favorite_items')")
                .use { cursor -> cursor.moveToFirst(); cursor.getInt(0) } >= 1,
        )
    }
}
