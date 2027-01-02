package com.github.gwx90.revenera.feature.sources.domain

import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef
import com.github.gwx90.revenera.core.jsengine.JsValues
import com.github.gwx90.revenera.core.model.ContentRules
import com.github.gwx90.revenera.core.rustbridge.sourceSettings

/** One dynamic settings entry declared by a comic source. */
sealed interface SourceSettingSpec {
    val key: String
    val title: String
}

data class SelectOption(val value: String, val text: String)

data class SelectSetting(
    override val key: String,
    override val title: String,
    val options: List<SelectOption>,
    val defaultValue: String?,
) : SourceSettingSpec

data class SwitchSetting(
    override val key: String,
    override val title: String,
    val defaultValue: Boolean,
) : SourceSettingSpec

data class InputSetting(
    override val key: String,
    override val title: String,
    val defaultValue: String,
    val validator: String?,
) : SourceSettingSpec {
    /** Mirrors RegExp.hasMatch in the reference dialog: a partial match is accepted. */
    fun validationError(value: String): String? {
        val pattern = validator ?: return null
        return when (ContentRules.validSourceInput(pattern, value)) {
            true -> null
            false -> "输入格式不正确"
            null -> "校验规则无效"
        }
    }
}

data class CallbackSetting(
    override val key: String,
    override val title: String,
    val buttonText: String,
    val callback: JsCallbackRef,
) : SourceSettingSpec

object SourceSettingSpecs {
    /** Skips malformed entries so one bad declaration cannot hide the rest of the form. */
    fun parse(
        settings: Map<String, Any?>,
        label: (String) -> String = { it },
    ): List<SourceSettingSpec> {
        // Pass data only. Keep the actual button callbacks in the declaring VM.
        fun callback(key: String) = (settings[key] as? Map<*, *>)?.get("callback") as? JsCallbackRef
        val entries = settings.map { (key, raw) ->
            mapOf("key" to key, "spec" to raw, "callback" to (callback(key) != null))
        }
        return sourceSettings(JsValues.toSourceJson(entries)).mapNotNull { field ->
            val title = label(field.title)
            when (field.kind) {
                "select" -> SelectSetting(
                    field.key, title, field.options.map { SelectOption(it.id, label(it.title)) }, field.value,
                )
                "switch" -> SwitchSetting(field.key, title, field.value == "true")
                "input" -> InputSetting(field.key, title, field.value, field.validator)
                "callback" -> callback(field.key)?.let {
                    CallbackSetting(field.key, title, label(field.buttonText), it)
                }
                else -> null
            }
        }
    }
}

fun ComicSource.settingsSpecs(language: String = "system"): List<SourceSettingSpec> {
    val declared = metadata["settings"] as? Map<*, *> ?: return emptyList()
    return SourceSettingSpecs.parse(declared.entries.associate { it.key.toString() to it.value }) { translate(it, language) }
}

/** Values the user already saved for this source, empty when nothing was changed yet. */
suspend fun ComicSource.storedSettings(): Map<String, Any?> {
    val stored = loadData("settings") as? Map<*, *> ?: return emptyMap()
    return stored.entries.associate { it.key.toString() to it.value }
}

/** Persists one value next to the other saved settings, replacing the whole map atomically. */
suspend fun ComicSource.persistSetting(key: String, value: Any?) {
    saveData("settings", storedSettings() + (key to value))
}

fun SourceSettingSpec.initialValue(stored: Map<String, Any?>): Any? = when (this) {
    is SelectSetting -> stored[key]?.toString() ?: defaultValue
    is SwitchSetting -> (stored[key] as? Boolean) ?: defaultValue
    is InputSetting -> stored[key]?.toString() ?: defaultValue
    is CallbackSetting -> null
}

/** Text shown on a select row for the current value. */
fun SelectSetting.textOf(value: Any?): String {
    val current = value?.toString()
    return options.firstOrNull { it.value == current }?.text ?: current ?: options.first().text
}
