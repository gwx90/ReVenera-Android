package com.github.gwx90.revenera.feature.details.data

import com.github.gwx90.revenera.core.jsengine.JsValues
import com.github.gwx90.revenera.core.rustbridge.browseJump

/**
 * A jump target decoded from a source. Sources answer three shapes (mirrors
 * PageJumpTarget.parse in v1): {page, attributes}, the old {action, keyword,
 * param} map, and the old "search:x" / "category:x@param" string.
 */
data class TagJump(
    val kind: Kind,
    val keyword: String,
    val param: String? = null,
    val options: List<String> = emptyList(),
) {
    enum class Kind { CATEGORY, SEARCH }
}

fun parsePageJump(raw: Any?, fallbackKeyword: String = ""): TagJump {
    val result = browseJump(JsValues.toSourceJson(raw), fallbackKeyword)
    val kind = if (result.category) TagJump.Kind.CATEGORY else TagJump.Kind.SEARCH
    return TagJump(kind, result.keyword, result.param, result.options)
}
