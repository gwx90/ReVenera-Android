package com.github.gwx90.revenera.feature.details.data

import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.common.text.TagVariant
import java.util.Locale

/** One tag chip: [value] is what the source understands, [label] is what the user reads. */
data class TagChip(val namespace: String, val value: String, val label: String) {
    val raw: String get() = if (namespace.isBlank()) value else namespace + ":" + value
}

/** Tags of one namespace with its translated heading. */
data class TagGroup(val namespace: String, val title: String, val tags: List<TagChip>)

/**
 * v1 translates tags only for Chinese readers of a source that opts in with
 * comic.enableTagsTranslate, and picks the traditional table for zh-TW/HK/MO.
 */
fun translatesTags(language: String, locale: Locale = Locale.getDefault()): Boolean =
    effectiveLanguage(language, locale).startsWith("zh")

fun tagVariantFor(language: String, locale: Locale = Locale.getDefault()): TagVariant {
    val code = Locale.forLanguageTag(effectiveLanguage(language, locale))
    val traditional = code.language == "zh" &&
        (code.script == "Hant" || (code.script != "Hans" && code.country in setOf("TW", "HK", "MO")))
    return if (traditional) TagVariant.TRADITIONAL else TagVariant.SIMPLIFIED
}

/** The configured app language, or the platform locale when it follows the system. */
fun effectiveLanguage(configured: String, locale: Locale = Locale.getDefault()): String {
    val normalized = configured.trim().lowercase().replace('_', '-')
    return if (normalized.isEmpty() || normalized == "system") locale.toLanguageTag().lowercase() else normalized
}

/** Pre-translates the detail page tags for the Compose layer. */
fun buildTagGroups(
    tags: Map<String, List<String>>,
    translator: EhTagTranslator?,
    variant: TagVariant? = translator?.variant,
    translateHeading: (String) -> String = { it },
): List<TagGroup> =
    tags.map { (namespace, values) ->
        val heading = translateHeading(namespace)
        TagGroup(
            namespace = namespace,
            title = when {
                heading != namespace -> heading
                translator != null -> translator.translateCategory(namespace)
                variant != null -> EhTagTranslator.translateCategory(namespace, variant)
                else -> namespace
            },
            tags = values.map { value ->
                TagChip(
                    namespace = namespace,
                    value = value,
                    label = translator?.translationTagWithNamespace(value, namespace.lowercase()) ?: value,
                )
            },
        )
    }
