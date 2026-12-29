package com.github.gwx90.revenera.core.model

/**
 * Daily recommendation selection stored under the `dailyRecommendations` setting
 * as `{enabled, sources, tags}`.
 */
data class DailySelection(
    val enabled: Boolean = true,
    val sources: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
) {
    val isActive: Boolean get() = enabled && sources.isNotEmpty()

    companion object {
        val DEFAULT: DailySelection = DailySelection()
    }
}

/** Daily recommendation disk cache, keyed by the full signature. */
data class DailyFeedCache(
    val signature: String,
    val comics: List<Comic> = emptyList(),
)
