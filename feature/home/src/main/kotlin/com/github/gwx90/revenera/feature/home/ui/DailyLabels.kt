package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.feature.details.data.categoryData
import com.github.gwx90.revenera.feature.details.data.tagVariantFor
import com.github.gwx90.revenera.feature.details.data.translatesTags

/** Keep the source of each filter label without changing DailySelection's raw, deduplicated tags. */
class DailyLabels internal constructor(
    installed: List<ComicSource>,
    private val language: String,
) {
    private val sources = installed.associateBy { it.key }
    private val variant = if (translatesTags(language)) tagVariantFor(language) else null
    internal val preload = variant?.takeIf { installed.any { it.translatesTags() } }
    private val categories = installed.asSequence().flatMap { source ->
        source.categoryData()?.parts.orEmpty().asSequence().flatMap { part ->
            part.items.asSequence().map { it.label to (source to part.name) }
        }
    }.distinctBy { it.first }.take(60).toMap()
    val tags = categories.keys.toList()

    fun sourceName(key: String, name: String): String = sources[key]?.translate(name, language) ?: name

    fun filter(raw: String, selected: List<String>, translator: EhTagTranslator?): String {
        val category = categories[raw]
        val source = category?.first?.takeIf { selected.isEmpty() || it.key in selected }
            ?: selected.singleOrNull()?.let(sources::get) ?: sources.values.singleOrNull()
        return label(raw, source, category?.takeIf { it.first == source }?.second.orEmpty(), translator)
    }

    fun poster(raw: String, key: String, translator: EhTagTranslator?): String =
        label(raw, sources[key], "", translator)

    private fun label(raw: String, source: ComicSource?, group: String, translator: EhTagTranslator?): String {
        fun local(text: String) = source?.translate(text, language) ?: text
        local(raw).takeIf { it != raw }?.let { return it }
        val variant = variant ?: return raw
        fun heading(text: String) = local(text).takeIf { it != text }
            ?: translator?.takeIf { it.variant == variant }?.translateCategory(text)
            ?: EhTagTranslator.translateCategory(text, variant)
        val namespace = raw.substringBefore(':', "").trim()
        val value = if (namespace.isEmpty()) raw else raw.substringAfter(':').trim()
        val table = translator?.takeIf { it.variant == variant && source?.translatesTags() == true }
        val name = namespace.ifEmpty { group }
        val localized = if (namespace.isEmpty()) value else local(value)
        val translated = when {
            localized != value -> localized
            table == null -> value
            name.isEmpty() -> table.translateTag(value)
            else -> table.translationTagWithNamespace(value, name).takeUnless { it.equals(value, true) } ?: value
        }
        return if (namespace.isNotEmpty()) "${heading(namespace)}:$translated"
            else if (translated == raw) heading(raw) else translated
    }
}
