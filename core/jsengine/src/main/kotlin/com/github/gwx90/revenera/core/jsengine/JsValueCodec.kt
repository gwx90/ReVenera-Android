package com.github.gwx90.revenera.core.jsengine

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** A retained function is usable only through the originating VM. */
class JsCallbackRef internal constructor(val id: Long, internal val owner: QuickJsRuntime) {
    suspend fun invoke(vararg args: Any?): Any? = owner.invokeCallback(this, args.toList())
    suspend fun release() = owner.releaseCallback(this)
}

object JsValues {
    /** Data only. Never make native handles accessible through a script-supplied target. */
    fun toSourceJson(value: Any?): String = JsValueCodec.plainJson(value.sourceData())

    /** Call in finally for results of eval, source calls and callback invocations. */
    suspend fun releaseAll(value: Any?) {
        val handles = mutableMapOf<QuickJsRuntime, MutableList<JsCallbackRef>>()
        value.forEachCallback { handles.getOrPut(it.owner) { mutableListOf() }.add(it) }
        // Native callbacks are pushed at the head of a per-VM list.
        handles.forEach { (owner, refs) -> owner.releaseCallbacks(refs.asReversed()) }
    }
}

// The richer Android API below still supports callbacks. Portable calls expose only data.
internal fun Any?.sourceData(): Any? = when (this) {
    is JsCallbackRef, is ByteArray -> null
    is List<*> -> map { it.sourceData() }
    is Map<*, *> -> buildMap {
        for ((field, member) in this@sourceData) {
            if (member !is JsCallbackRef && member !is ByteArray) put(field, member.sourceData())
        }
    }
    else -> this
}

internal fun Any?.forEachCallback(action: (JsCallbackRef) -> Unit) {
    when (this) {
        is JsCallbackRef -> action(this)
        is Map<*, *> -> values.forEach { it.forEachCallback(action) }
        is Iterable<*> -> forEach { it.forEachCallback(action) }
        is Array<*> -> forEach { it.forEachCallback(action) }
    }
}

/** Only the JNI wire format contains function references. Never persist handles. */
internal object JsValueCodec {
    fun encode(value: Any?): String = toJsonElement(value, wire = true).toString()
    fun plainJson(value: Any?): String = toJsonElement(value, wire = false).toString()

    fun decode(encoded: String, owner: QuickJsRuntime? = null): Any? =
        fromJsonElement(Json.parseToJsonElement(encoded), owner)

    private fun toJsonElement(value: Any?, wire: Boolean): JsonElement = when (value) {
        null, Unit -> JsonNull
        is JsonElement -> value
        is ByteArray -> JsonObject(mapOf("__reveneraBytes" to JsonPrimitive(Base64.getEncoder().encodeToString(value))))
        is JsCallbackRef -> error("Cannot transfer a JS callback across runtimes or store it on disk")
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> -> {
            val obj = JsonObject(value.entries.associate { it.key.toString() to toJsonElement(it.value, wire) })
            if (wire && obj.keys.any { it.startsWith("__revenera") }) JsonObject(mapOf("__reveneraObject" to obj))
            else obj
        }
        is Iterable<*> -> JsonArray(value.map { toJsonElement(it, wire) })
        is Array<*> -> JsonArray(value.map { toJsonElement(it, wire) })
        else -> error("Unsupported JS value: ${value.javaClass.name}")
    }

    private fun fromJsonElement(element: JsonElement, owner: QuickJsRuntime?): Any? = when (element) {
        JsonNull -> null
        is JsonArray -> element.map { fromJsonElement(it, owner) }
        is JsonObject -> {
            val literal = element["__reveneraObject"] as? JsonObject
            val bytes = element["__reveneraBytes"] as? JsonPrimitive
            val callback = (element["__reveneraCallback"] as? JsonPrimitive)?.longOrNull
            when {
                element.size == 1 && literal != null -> literal.mapValues { fromJsonElement(it.value, owner) }
                element.size == 1 && bytes?.isString == true -> Base64.getDecoder().decode(bytes.content)
                element.size == 1 && callback != null && owner != null -> JsCallbackRef(callback, owner)
                else -> element.mapValues { fromJsonElement(it.value, owner) }
            }
        }
        is JsonPrimitive -> if (element.isString) element.content else {
            element.booleanOrNull ?: element.longOrNull ?: element.doubleOrNull ?: element.content
        }
    }
}
