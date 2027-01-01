package com.github.gwx90.revenera.core.jsengine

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
    fun Any?.id() = this is String && isNotBlank()
    fun Any?.page() = when (this) {
        is Int -> this > 0
        is Long -> this in 1..Int.MAX_VALUE.toLong()
        else -> false
    }
    fun Any?.cursor() = this == null || this is String
    val valid = when (operation) {
        "search.load", "search.loadNext" ->
            args.size == 3 && args[0] is String && (args[1] as? List<*>)?.all { it is String } == true &&
                if (operation == "search.load") args[2].page() else args[2].cursor()
        "categoryComics.ranking.load" -> args.size == 2 && args[0].id() && args[1].page()
        "categoryComics.ranking.loadWithNext" -> args.size == 2 && args[0].id() && args[1].cursor()
        "comic.loadInfo" -> args.size == 1 && args[0].id()
        "comic.loadEp" -> args.size == 2 && args[0].id() && (args[1] == null || args[1].id())
        "account.login" -> args.size == 2 && args.all { it is String }
        "account.logout", "isLogged" -> args.isEmpty()
        else -> throw SourceRequestException(SourceError.UNSUPPORTED)
    }
    if (!valid) throw SourceRequestException(SourceError.INVALID_ARGUMENTS)
}
