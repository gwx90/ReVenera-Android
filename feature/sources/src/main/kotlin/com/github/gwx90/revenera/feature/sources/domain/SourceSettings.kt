package com.github.gwx90.revenera.feature.sources.domain

import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef
import java.util.regex.PatternSyntaxException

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
        val regex = try {
            Regex(pattern)
        } catch (_: PatternSyntaxException) {
            // A third-party source must not be able to crash the settings screen.
            return "校验规则无效"
        }
        return if (regex.containsMatchIn(value)) null else "输入格式不正确"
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
    ): List<SourceSettingSpec> = settings.mapNotNull { (key, raw) ->
        val spec = raw as? Map<*, *> ?: return@mapNotNull null
        val title = label((spec["title"] as? String)?.takeIf { it.isNotBlank() } ?: key)
        when (spec["type"]?.toString()) {
            "select" -> {
                val options = (spec["options"] as? List<*>).orEmpty().mapNotNull { option ->
                    val item = option as? Map<*, *> ?: return@mapNotNull null
                    val value = item["value"] ?: return@mapNotNull null
                    SelectOption(value.toString(), label((item["text"] ?: value).toString()))
                }
                options.takeIf { it.isNotEmpty() }
                    ?.let { SelectSetting(key, title, it, spec["default"]?.toString()) }
            }
            "switch" -> SwitchSetting(key, title, spec["default"] == true)
            "input" -> InputSetting(
                key = key,
                title = title,
                defaultValue = spec["default"]?.toString().orEmpty(),
                validator = (spec["validator"] as? String)?.takeIf { it.isNotBlank() },
            )
            "callback" -> (spec["callback"] as? JsCallbackRef)?.let {
                CallbackSetting(key, title, (spec["buttonText"] as? String)?.takeIf(String::isNotBlank)?.let(label) ?: "执行", it)
            }
            else -> null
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
