package com.github.gwx90.revenera.core.common.text

import com.github.gwx90.revenera.core.rustbridge.SourceTag
import com.github.gwx90.revenera.core.rustbridge.TagDictionary
import com.github.gwx90.revenera.core.rustbridge.sourceTagCategory
import com.github.gwx90.revenera.core.rustbridge.tagDictionary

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

/** Android owns asset loading. The shared dictionary keeps its index across requests. */
class EhTagTranslator private constructor(
    private val dictionary: TagDictionary,
    val variant: TagVariant,
) {
    val namespaces: Set<String> get() = dictionary.namespaces().toSet()
    val translationNamespaces: List<String> get() = dictionary.translationNamespaces()
    val categoryLabels: Map<String, String> get() = dictionary.categoryLabels()
    internal fun hasTags() = dictionary.hasTags()
    fun namespaceTable(namespace: String) = dictionary.namespaceTable(namespace)
    fun translateTag(tag: String) = dictionary.translate(tag)
    fun translationTagWithNamespace(text: String, namespace: String) = dictionary.translateIn(text, namespace)
    fun translateCategory(category: String) = dictionary.category(category)

    private fun List<SourceTag>.suggestions() = map { TagSuggestion(it.namespace, it.key, it.translation) }

    fun suggest(prefix: String, namespace: String? = null, limit: Int = 100): List<TagSuggestion> =
        dictionary.lookup(prefix, namespace, limit, true).suggestions()

    fun search(fragment: String, namespace: String? = null, limit: Int = 200): List<TagSuggestion> =
        dictionary.lookup(fragment, namespace, limit, false).suggestions()

    fun matches(token: String): List<TagSuggestion> = dictionary.matches(token).suggestions()

    companion object {
        fun translateCategory(category: String, variant: TagVariant): String =
            sourceTagCategory(category, variant == TagVariant.TRADITIONAL)

        fun fromJson(jsonText: String, variant: TagVariant = TagVariant.SIMPLIFIED): EhTagTranslator =
            EhTagTranslator(requireNotNull(tagDictionary(jsonText, variant == TagVariant.TRADITIONAL)) {
                "Invalid tag database"
            }, variant)
    }
}
