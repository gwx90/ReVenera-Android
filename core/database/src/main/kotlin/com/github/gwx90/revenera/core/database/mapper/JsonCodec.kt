package com.github.gwx90.revenera.core.database.mapper

import com.github.gwx90.revenera.core.model.ComicChapters
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * JSON packing used by the text columns. Kept internal to the database module so
 * the entities stay plain strings and no serializer plugin is needed in
 * `core:model`.
 */
internal object JsonCodec {

    val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun encodeStringList(values: List<String>): String =
        JsonArray(values.map { JsonPrimitive(it) }).toString()

    fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            (json.parseToJsonElement(raw) as JsonArray).mapNotNull { element ->
                (element as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
            }
        }.getOrDefault(emptyList())
    }

    fun encodeStringSet(values: Set<String>): String = encodeStringList(values.toList())

    fun decodeStringSet(raw: String?): Set<String> = decodeStringList(raw).toSet()

    fun encodeElementMap(values: Map<String, JsonElement>): String =
        JsonObject(values).toString()

    fun decodeElementMap(raw: String?): Map<String, JsonElement> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.parseToJsonElement(raw).jsonObject.toMap() }
            .getOrDefault(emptyMap())
    }

    fun encodeImageMap(values: Map<String, List<String>>): String =
        JsonObject(values.mapValues { (_, pages) -> JsonArray(pages.map { JsonPrimitive(it) }) })
            .toString()

    fun decodeImageMap(raw: String?): Map<String, List<String>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.parseToJsonElement(raw).jsonObject.mapValues { (_, value) ->
                (value as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
            }
        }.getOrDefault(emptyMap())
    }

    /**
     * Chapters are stored as a plain JSON object: `{eid: name}` for flat lists and
     * `{group: {eid: name}}` for grouped ones, which keeps insertion order.
     */
    fun encodeChapters(chapters: ComicChapters?): String? = when (chapters) {
        null -> null
        is ComicChapters.Flat -> JsonObject(
            chapters.chapters.mapValues { (_, name) -> JsonPrimitive(name) },
        ).toString()
        is ComicChapters.Grouped -> JsonObject(
            chapters.groups.mapValues { (_, group) ->
                JsonObject(group.mapValues { (_, name) -> JsonPrimitive(name) })
            },
        ).toString()
    }

    fun decodeChapters(raw: String?): ComicChapters? {
        if (raw.isNullOrBlank()) return null
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        if (obj.isEmpty()) return ComicChapters.Flat(LinkedHashMap())
        val grouped = obj.values.all { it is JsonObject }
        return if (grouped) {
            val groups = LinkedHashMap<String, LinkedHashMap<String, String>>(obj.size)
            obj.forEach { (group, value) ->
                val chapters = LinkedHashMap<String, String>()
                value.jsonObject.forEach { (eid, name) ->
                    (name as? JsonPrimitive)?.let { chapters[eid] = it.content }
                }
                groups[group] = chapters
            }
            ComicChapters.Grouped(groups)
        } else {
            val chapters = LinkedHashMap<String, String>(obj.size)
            obj.forEach { (eid, name) -> (name as? JsonPrimitive)?.let { chapters[eid] = it.content } }
            ComicChapters.Flat(chapters)
        }
    }
}
