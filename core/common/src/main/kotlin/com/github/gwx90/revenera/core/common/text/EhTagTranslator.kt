package com.github.gwx90.revenera.core.common.text

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Which shipped tag database is loaded. */
enum class TagVariant(val assetName: String) {
    SIMPLIFIED("tags.json"),
    TRADITIONAL("tags_tw.json"),
}

/** One bilingual suggestion row for the tag autocomplete UI. */
data class TagSuggestion(
    val namespace: String?,
    val key: String,
    val translation: String,
) {
    val raw: String get() = if (namespace == null) key else "$namespace:$key"
}

/**
 * EhTagTranslation database (from EhTagTranslation/Database), mirroring
 * `lib/utils/tags_translation.dart`.
 *
 * The JSON has 12 top-level keys: the 10 tag namespaces used by the Flutter
 * switch (`male`, `female`, `mixed`, `other`, `parody`, `character`, `group`,
 * `cosplayer`, `reclass`, `language`), plus `artist` (supported by the
 * namespace switch but absent from `enTagsTranslations`) and `rows` (the
 * localized category header names).
 */
class EhTagTranslator internal constructor(
    private val data: Map<String, Map<String, String>>,
    private val categories: Map<String, String>,
    val variant: TagVariant,
) {
    val namespaces: Set<String> get() = data.keys

    /** The 10 namespaces the reference translator switches on. */
    val translationNamespaces: List<String> get() = NAMESPACES

    val categoryLabels: Map<String, String> get() = categories

    // Match aliases without rewriting the source keys returned to search callbacks.
    private val namespaceByKey = data.keys.associateBy { namespaceKey(it) }
    private fun rawNamespace(name: String): String = namespaceByKey[namespaceKey(name)] ?: name

    fun namespaceTable(namespace: String): Map<String, String> = data[rawNamespace(namespace)].orEmpty()

    /** Namespace aware single tag translation; unknown input is returned verbatim. */
    fun translateTag(tag: String): String {
        if (tag.contains('|')) {
            val splits = tag.split('|')
            return enTagsTranslation(splits[0].trim())
                ?: enTagsTranslation(splits[1].trim())
                ?: tag
        }
        if (tag.contains(':')) {
            // Reference behaviour: once the first segment is a known namespace the
            // second segment is translated, even when the tag carries extra colons.
            val splits = tag.split(':')
            val table = data[rawNamespace(splits[0])] ?: return tag
            return translateInTable(splits[1], table)
        }
        return enTagsTranslation(tag) ?: tag
    }

    /**
     * Translates [text] inside [namespace].
     *
     * Upstream quirk: the "$.endsWith('s')" stem strip result was thrown away,
     * so plural keys only matched literally. We keep the literal match first and
     * fall back to the stripped stem, which preserves both old and intended hits.
     */
    fun translationTagWithNamespace(text: String, namespace: String): String =
        translateInTable(text, namespaceTable(namespace))

    private fun translateInTable(text: String, table: Map<String, String>): String {
        val original = text.lowercase()
        table[original]?.let { return it }
        if (original != "reclass" && original.length > 1 && original.endsWith('s')) {
            table[original.dropLast(1)]?.let { return it }
        }
        return enTagsTranslation(original) ?: original
    }

    /** Category header label, e.g. "Languages" -> "语言". */
    fun translateCategory(category: String): String =
        categoryLabel(category, variant) ?: categories[category.lowercase()] ?: category

    /**
     * Prefix completion over English keys and Chinese translations.
     * The Flutter picker caps prefix suggestions at 100.
     */
    fun suggest(prefix: String, namespace: String? = null, limit: Int = 100): List<TagSuggestion> =
        lookup(prefix, namespace, limit, prefixOnly = true)

    /**
     * Substring completion over English keys and Chinese translations.
     * The Flutter picker caps substring suggestions at 200.
     */
    fun search(fragment: String, namespace: String? = null, limit: Int = 200): List<TagSuggestion> =
        lookup(fragment, namespace, limit, prefixOnly = false)

    // Stable posting order matches the asset, including duplicates in different namespaces.
    private val postings = HashMap<Char, MutableList<TagSuggestion>>().apply {
        for ((ns, table) in data) for ((key, value) in table) {
            val row = TagSuggestion(ns, key, value)
            for (ch in (key + value).lowercase().toSet()) getOrPut(ch) { ArrayList() }.add(row)
        }
    }

    private fun lookup(
        needle: String,
        namespace: String?,
        limit: Int,
        prefixOnly: Boolean,
    ): List<TagSuggestion> {
        if (needle.isBlank() || limit <= 0) return emptyList()
        val query = needle.lowercase()
        val filter = namespace?.let { rawNamespace(it) }
        val result = ArrayList<TagSuggestion>(minOf(limit, 32))
        val candidates = query.map { postings[it] ?: return emptyList() }.minBy { it.size }
        for (row in candidates) {
            if (filter != null && filter != row.namespace) continue
            fun matches(value: String) = if (prefixOnly) value.startsWith(query, ignoreCase = true)
                else value.contains(query, ignoreCase = true)
            if (matches(row.key) || matches(row.translation)) result.add(row)
            if (result.size >= limit) break
        }
        return result
    }

    /** Mirrors `enTagsTranslations`: male/female/language/parody/character/other/mixed. */
    private fun enTagsTranslation(text: String): String? {
        EN_NAMESPACES.forEach { ns ->
            namespaceTable(ns)[text]?.let { return it }
        }
        return null
    }

    companion object {
        private val NAMESPACES = listOf(
            "male", "female", "mixed", "other", "parody",
            "character", "group", "cosplayer", "reclass", "language",
        )

        private val EN_NAMESPACES = listOf(
            "male", "female", "language", "parody", "character", "other", "mixed",
        )

        // Source headings often use plurals. Only fold known aliases, never arbitrary tag values.
        private fun namespaceKey(name: String): String = when (val key = name.lowercase()) {
            "languages" -> "language"
            "artists" -> "artist"
            "characters" -> "character"
            "groups" -> "group"
            "cosplayers" -> "cosplayer"
            "parodies" -> "parody"
            "tags" -> "tag"
            "categories" -> "category"
            "authors" -> "author"
            else -> key
        }

        /** Available before the large tag asset or its search index has loaded. */
        fun translateCategory(category: String, variant: TagVariant): String =
            categoryLabel(category, variant) ?: category

        private fun categoryLabel(category: String, variant: TagVariant): String? {
            val traditional = variant == TagVariant.TRADITIONAL
            return when (namespaceKey(category)) {
                "language" -> if (traditional) "語言" else "语言"
                "artist" -> if (traditional) "畫師" else "画师"
                "male" -> "男性"
                "female" -> "女性"
                "mixed" -> "混合"
                "other" -> if (traditional) "其他" else "其它"
                "parody" -> "原作"
                "character" -> "角色"
                "group" -> if (traditional) "團隊" else "团队"
                "cosplayer" -> "Coser"
                "reclass" -> if (traditional) "重新分類" else "重新分类"
                "tag" -> if (traditional) "標籤" else "标签"
                "category" -> if (traditional) "分類" else "分类"
                "author" -> "作者"
                "status" -> if (traditional) "狀態" else "状态"
                "time" -> if (traditional) "時間" else "时间"
                else -> null
            }
        }

        private val json = Json { ignoreUnknownKeys = true }

        fun fromJson(jsonText: String, variant: TagVariant = TagVariant.SIMPLIFIED): EhTagTranslator {
            val root = json.parseToJsonElement(jsonText) as JsonObject
            val data = LinkedHashMap<String, Map<String, String>>(16)
            var categories: Map<String, String> = emptyMap()
            root.forEach { (key, value) ->
                val obj = value as? JsonObject ?: return@forEach
                val table = LinkedHashMap<String, String>(obj.size)
                obj.forEach { (k, v) ->
                    val primitive = v as? kotlinx.serialization.json.JsonPrimitive
                    if (k.isNotBlank() && primitive?.isString == true && primitive.content.isNotBlank()) {
                        table[k] = primitive.content
                    }
                }
                if (key.equals("rows", ignoreCase = true)) categories = table.mapKeys { it.key.lowercase() }
                else data[key] = table
            }
            return EhTagTranslator(data, categories, variant)
        }
    }
}
