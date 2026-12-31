package com.github.gwx90.revenera.core.rustbridge

import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test

class BindingsTest {
    @Test fun sharedCasesCrossTheNativeBoundary() {
        val cases = File(checkNotNull(System.getProperty("core.binding.cases"))).readText()
        val fixtures = Json.parseToJsonElement(cases).jsonArray
        check(fixtures.isNotEmpty())
        for (item in fixtures) {
            val fixture = item.jsonObject
            val name = fixture.string("name")
            val entries = fixture.getValue("entries").jsonArray.map { entry ->
                LayoutEntry(entry.jsonObject.string("id"), entry.jsonObject.bool("hiddenByDefault"))
            }
            val config = fixture.getValue("config").takeUnless { it == JsonNull }?.jsonObject?.run {
                LayoutConfig(getValue("schemaVersion").jsonPrimitive.int,
                    strings("orderedIds"), strings("hiddenIds"), bool("isCustomized"))
            }
            try {
                val actual = resolveLayout(entries, config)
                val expected = fixture.getValue("expected").jsonObject.run {
                    ResolvedLayout(strings("order"), strings("hidden"), strings("visibleIds"),
                        strings("addableIds"), bool("canSave"))
                }
                assertEquals(name, expected, actual)
            } catch (error: LayoutException) {
                val expected = fixture.getValue("error").jsonObject
                val actual = when (error) {
                    is LayoutException.InvalidId -> Triple("InvalidId", error.index, error.id)
                    is LayoutException.DuplicateId -> Triple("DuplicateId", error.index, error.id)
                }
                assertEquals(name, Triple(expected.string("kind"), expected.getValue("index").jsonPrimitive.int,
                    expected.string("id")), actual)
            }
        }
        println("Kotlin: ${fixtures.size} shared layout cases passed")
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.bool(key: String) = getValue(key).jsonPrimitive.boolean
    private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }
}
