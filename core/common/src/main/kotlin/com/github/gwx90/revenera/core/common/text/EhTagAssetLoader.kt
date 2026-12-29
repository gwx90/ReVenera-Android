package com.github.gwx90.revenera.core.common.text

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async

@Singleton
class EhTagAssetLoader internal constructor(private val read: (TagVariant) -> String) {
    @Inject constructor(@ApplicationContext context: Context) : this({ variant ->
        context.assets.open(variant.assetName).bufferedReader().use { it.readText() }
    })

    private val cache = ConcurrentHashMap<TagVariant, EhTagTranslator>()

    /**
     * Cancellation stops the caller waiting. Once the shared blocking read starts,
     * it may still populate the cache for concurrent readers. Failures never publish.
     */
    fun prewarm(scope: CoroutineScope, variant: TagVariant) = scope.async(Dispatchers.IO) {
        try {
            Result.success(get(variant))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    /** Nonblocking, null before successful publication (including after failure). */
    fun peek(variant: TagVariant): EhTagTranslator? = cache[variant]

    /** Blocking compatibility entry for details' existing IO worker only. */
    fun get(variant: TagVariant): EhTagTranslator = cache.computeIfAbsent(variant) {
        EhTagTranslator.fromJson(read(it), it).also { tags ->
            require(tags.namespaces.any { tags.namespaceTable(it).isNotEmpty() }) { "Empty tag database" }
        }
    }
}
