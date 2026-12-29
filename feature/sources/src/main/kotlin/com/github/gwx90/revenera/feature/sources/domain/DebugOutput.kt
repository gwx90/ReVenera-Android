package com.github.gwx90.revenera.feature.sources.domain

private const val MAX_DEPTH = 6
private const val MAX_ITEMS = 200

/** Renders a QuickJS value for the debug evaluator result pane. */
fun formatDebugResult(value: Any?): String = buildString { appendValue(this, value, 0) }

private fun appendValue(out: StringBuilder, value: Any?, depth: Int) {
    when (value) {
        null -> out.append("null")
        is String -> out.append(value)
        is Boolean -> out.append(value)
        is ByteArray -> out.append("ArrayBuffer(").append(value.size).append(" 字节)")
        is Map<*, *> -> appendMap(out, value, depth)
        is Iterable<*> -> appendList(out, value.toList(), depth)
        is Array<*> -> appendList(out, value.toList(), depth)
        else -> out.append(value.toString())
    }
}

private fun appendMap(out: StringBuilder, value: Map<*, *>, depth: Int) {
    if (value.isEmpty()) {
        out.append("{}")
        return
    }
    if (depth >= MAX_DEPTH) {
        out.append("{... ").append(value.size).append(" 个字段}")
        return
    }
    out.append("{\n")
    value.entries.take(MAX_ITEMS).forEachIndexed { index, entry ->
        if (index > 0) out.append(",\n")
        indent(out, depth + 1).append(entry.key.toString()).append(": ")
        appendValue(out, entry.value, depth + 1)
    }
    if (value.size > MAX_ITEMS) {
        out.append(",\n")
        indent(out, depth + 1).append("… 另有 ").append(value.size - MAX_ITEMS).append(" 项")
    }
    out.append("\n")
    indent(out, depth).append("}")
}

private fun appendList(out: StringBuilder, value: List<*>, depth: Int) {
    if (value.isEmpty()) {
        out.append("[]")
        return
    }
    if (depth >= MAX_DEPTH) {
        out.append("[... ").append(value.size).append(" 项]")
        return
    }
    out.append("[\n")
    value.take(MAX_ITEMS).forEachIndexed { index, item ->
        if (index > 0) out.append(",\n")
        indent(out, depth + 1)
        appendValue(out, item, depth + 1)
    }
    if (value.size > MAX_ITEMS) {
        out.append(",\n")
        indent(out, depth + 1).append("… 另有 ").append(value.size - MAX_ITEMS).append(" 项")
    }
    out.append("\n")
    indent(out, depth).append("]")
}

private fun indent(out: StringBuilder, depth: Int): StringBuilder {
    repeat(depth) { out.append("  ") }
    return out
}
