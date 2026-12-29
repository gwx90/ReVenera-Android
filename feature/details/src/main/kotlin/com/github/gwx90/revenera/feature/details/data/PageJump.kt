package com.github.gwx90.revenera.feature.details.data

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
    val map = raw as? Map<*, *>
    if (map != null) {
        val attributes = map["attributes"] as? Map<*, *>
        val page = (map["page"] ?: map["action"])?.toString()
        val keyword = (attributes?.get("category")
            ?: attributes?.get("text")
            ?: attributes?.get("keyword")
            ?: map["keyword"])
            ?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: fallbackKeyword
        val param = (attributes?.get("param") ?: map["param"])?.toString()?.takeIf { it.isNotBlank() }
        val options = (attributes?.get("options") ?: map["options"]).stringList()
        return when (page) {
            "category" -> TagJump(TagJump.Kind.CATEGORY, keyword, param, options)
            else -> TagJump(TagJump.Kind.SEARCH, keyword, null, options)
        }
    }
    val text = raw as? String ?: return TagJump(TagJump.Kind.SEARCH, fallbackKeyword)
    // Legacy string encoding: "search:keyword", "category:keyword" or "category:keyword@param".
    val separator = text.indexOf(':')
    if (separator <= 0) return TagJump(TagJump.Kind.SEARCH, fallbackKeyword)
    val page = text.substring(0, separator)
    val rest = text.substring(separator + 1)
    return when (page) {
        "category" -> {
            val at = rest.indexOf('@')
            if (at > 0) {
                TagJump(TagJump.Kind.CATEGORY, rest.substring(0, at), rest.substring(at + 1))
            } else {
                TagJump(TagJump.Kind.CATEGORY, rest)
            }
        }
        "search" -> TagJump(TagJump.Kind.SEARCH, rest)
        else -> TagJump(TagJump.Kind.SEARCH, fallbackKeyword)
    }
}

/** Option slots keep their positions; a blank slot is passed through unchanged. */
private fun Any?.stringList(): List<String> =
    (this as? List<*>)?.map { it?.toString().orEmpty() }.orEmpty()