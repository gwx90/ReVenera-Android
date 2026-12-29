package com.github.gwx90.revenera.core.jsengine

import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

private data class HtmlDocumentEntry(
    val document: Document,
    val elements: MutableList<Element> = mutableListOf(),
    val nodes: MutableList<Node> = mutableListOf(),
)

internal class HtmlDocumentStore {
    private val documents = object : LinkedHashMap<Long, HtmlDocumentEntry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, HtmlDocumentEntry>?): Boolean = size > 8
    }

    fun clear() = documents.clear()

    fun parse(key: Long, html: String) {
        documents[key] = HtmlDocumentEntry(Jsoup.parse(html).also { it.outputSettings().prettyPrint(false) })
    }

    fun dispose(key: Long) {
        documents.remove(key)
    }

    fun call(function: String, message: Map<*, *>): Any? {
        val docKey = (message["doc"] ?: message["key"]) as? Number ?: return null
        val entry = documents[docKey.toLong()]
        if (entry == null) {
            return when (function) {
                "querySelectorAll", "dom_querySelectorAll", "getChildren", "getNodes" -> emptyList<Int>()
                else -> null
            }
        }
        val elementKey = (message["key"] as? Number)?.toInt()
        fun element(): Element? = elementKey?.let { entry.elements.getOrNull(it) }
        fun remember(value: Element?): Int? = value?.let { entry.elements.add(it); entry.elements.lastIndex }
        fun rememberAll(values: Collection<Element>): List<Int> = values.mapNotNull(::remember)
        return when (function) {
            "querySelector" -> remember(entry.document.select(message["query"]?.toString().orEmpty()).firstOrNull())
            "querySelectorAll" -> rememberAll(entry.document.select(message["query"]?.toString().orEmpty()))
            "getElementById" -> remember(entry.document.getElementById(message["id"]?.toString().orEmpty()))
            "getText" -> element()?.wholeText()
            "getAttributes" -> element()?.attributes()?.associate { it.key to it.value }
            "dom_querySelector" -> remember(element()?.let { root -> root.select(message["query"].toString()).firstOrNull { it !== root } })
            "dom_querySelectorAll" -> rememberAll(element()?.let { root -> root.select(message["query"].toString()).filter { it !== root } }.orEmpty())
            "getChildren" -> rememberAll(element()?.children().orEmpty())
            "getNodes" -> element()?.childNodes()?.map { entry.nodes += it; entry.nodes.lastIndex }
            "getInnerHTML" -> element()?.html()
            "getParent" -> remember(element()?.parent())
            "getClassNames" -> element()?.classNames()?.toList()
            "getId" -> element()?.id()
            "getLocalName" -> element()?.tagName()
            "getPreviousSibling" -> remember(element()?.previousElementSibling())
            "getNextSibling" -> remember(element()?.nextElementSibling())
            "node_text" -> (message["key"] as? Number)?.toInt()?.let { nodeText(entry.nodes.getOrNull(it)) }
            "node_type" -> (message["key"] as? Number)?.toInt()?.let { nodeType(entry.nodes.getOrNull(it)) }
            "node_toElement" -> (message["key"] as? Number)?.toInt()?.let { remember(entry.nodes.getOrNull(it) as? Element) }
            else -> null
        }
    }

    private fun nodeType(node: Node?): String = when (node) {
        is Document -> "document"
        is Element -> "element"
        is TextNode -> "text"
        is Comment -> "comment"
        null -> "unknown"
        else -> "unknown"
    }

    private fun nodeText(node: Node?): String? = when (node) {
        is TextNode -> node.wholeText
        is Element -> node.wholeText()
        is Comment -> node.data
        else -> node?.toString()
    }
}
