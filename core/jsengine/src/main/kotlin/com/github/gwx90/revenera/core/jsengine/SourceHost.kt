package com.github.gwx90.revenera.core.jsengine

import com.github.gwx90.revenera.core.rustbridge.sourceRequestError

/**
 * One mounted source, addressed separately from the comic id.
 * See protocol/source/v1. Arguments and results are JSON values (List, Map, scalar or null).
 * Cancelling the caller cancels the request, never a successful empty page.
 */
interface SourceHost {
    val key: String
    suspend fun sourceRequest(operation: String, args: List<Any?> = emptyList()): Any?
}

enum class SourceError(val code: String, internal val description: String) {
    INVALID_ARGUMENTS("invalid_arguments", "漫画源参数无效"),
    UNSUPPORTED("unsupported", "漫画源不支持此操作"),
    LOGIN_REQUIRED("login_required", "请先登录漫画源"),
    SOURCE_ERROR("source_error", "漫画源请求失败"),
}

/** Do not forward script error text: it can contain credentials, cookies or request URLs. */
class SourceRequestException(val error: SourceError) : RuntimeException(error.description)

internal fun checkSourceRequest(operation: String, args: List<Any?>) {
    val encoded = try {
        JsValueCodec.plainJson(args)
    } catch (_: Exception) {
        throw SourceRequestException(SourceError.INVALID_ARGUMENTS)
    }
    val error = sourceRequestError(operation, encoded) ?: return
    throw SourceRequestException(if (error == "unsupported") SourceError.UNSUPPORTED else SourceError.INVALID_ARGUMENTS)
}
