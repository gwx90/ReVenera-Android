package com.github.gwx90.revenera.core.common.text

/**
 * Rune level Simplified <-> Traditional converter backed by `assets/opencc.txt`
 * (3,980 one-to-one character pairs, same table the Flutter build ships).
 *
 * Upstream bug fixed here: `lib/utils/opencc.dart -> hasChineseSimplified` returns
 * `false` for every input except the literal "监禁" because of an inverted
 * guard. This implementation actually scans the text, so any simplified
 * character is detected ("监禁", "汉语", "简体" all work).
 */
class OpenCcConverter internal constructor(
    private val s2t: Map<Int, Int>,
    private val t2s: Map<Int, Int>,
    private val aliases: Map<Int, Int>,
) {
    val tableSize: Int get() = s2t.size

    fun forEachTraditionalMapping(action: (Int, Int) -> Unit) = t2s.forEach(action)

    // Display conversion keeps the dictionary preference. Search also folds shared variants.
    fun normalizeSearch(text: String): String = convert(traditionalToSimplified(text), aliases)

    fun forEachSearchAlias(action: (Int, Int) -> Unit) = aliases.forEach(action)

    fun simplifiedToTraditional(text: String): String = convert(text, s2t)

    fun traditionalToSimplified(text: String): String = convert(text, t2s)

    /** True when [text] contains at least one character that has a simplified form mapping. */
    fun hasChineseSimplified(text: String): Boolean =
        text.codePoints().anyMatch { s2t.containsKey(it) }

    /** True when [text] contains at least one character that has a traditional form mapping. */
    fun hasChineseTraditional(text: String): Boolean =
        text.codePoints().anyMatch { t2s.containsKey(it) }

    /** Direction hint used by the tag translator; null when the text has no CJK mapping at all. */
    fun detectDirection(text: String): TextDirection? = when {
        hasChineseSimplified(text) -> TextDirection.SIMPLIFIED
        hasChineseTraditional(text) -> TextDirection.TRADITIONAL
        else -> null
    }

    private fun convert(text: String, table: Map<Int, Int>): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val mapped = table[cp]
            if (mapped != null) {
                out.appendCodePoint(mapped)
            } else {
                out.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    enum class TextDirection { SIMPLIFIED, TRADITIONAL }

    companion object {
        private const val ASSET_NAME = "opencc.txt"

        val ASSET: String get() = ASSET_NAME

        /** Parses the OpenCC table. Malformed / comment lines are ignored, as upstream. */
        fun fromTable(table: String): OpenCcConverter {
            val s2t = HashMap<Int, Int>(4096)
            val t2s = HashMap<Int, Int>(4096)
            val parents = mutableMapOf<Int, Int>()
            fun root(cp: Int): Int {
                var current = cp
                while (true) current = parents[current] ?: return current
            }
            table.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                if (line.codePointCount(0, line.length) != 2) return@forEach
                val s = line.codePointAt(0)
                val t = line.codePointAt(Character.charCount(s))
                val traditional = root(t)
                val simplified = root(s)
                if (traditional != simplified) parents[traditional] = simplified
                s2t[s] = t
                t2s[t] = s
            }
            val aliases = s2t.keys.filter { it in parents }.associateWith(::root)
            return OpenCcConverter(s2t, t2s, aliases)
        }
    }
}
