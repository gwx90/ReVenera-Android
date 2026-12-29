package com.github.gwx90.revenera.core.jsengine

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Independent VMs, selected by load. A suspended JS promise does not occupy its executor. */
class QuickJsWorkerPool(
    private val context: Context,
    private val bridge: JsMessageDispatcher,
    workerCount: Int = 4,
) : AutoCloseable {
    companion object {
        const val MAX_PROCESS_IMAGE_BYTES = 8 * 1024 * 1024
    }

    private val imageLock = Mutex()
    private val workers = arrayOfNulls<QuickJsRuntime>(workerCount.also { require(it in 1..4) })
    private val pending = IntArray(workers.size)
    private var cursor = 0
    private var closed = false

    // JSPool.execute forwards the list to JSInvokable.invoke as positional arguments.
    suspend fun compute(functionSource: String, args: List<Any?> = emptyList()): Any? =
        withWorker { it.call(functionSource, args) }

    private suspend fun <T> withWorker(block: suspend (QuickJsRuntime) -> T): T {
        val (index, worker) = synchronized(this) {
            check(!closed) { "Worker pool is closed" }
            val index = pending.indices.map { (it + cursor) % workers.size }.minBy { pending[it] }
            cursor = (index + 1) % workers.size
            pending[index]++
            val worker = workers[index] ?: QuickJsRuntime(context, bridge, threadName = "revenera-worker-$index")
                .also { workers[index] = it }
            index to worker
        }
        return try {
            block(worker)
        } finally {
            synchronized(this) { pending[index]-- }
        }
    }

    /** Encoded page bytes only. Keep the original page if the script fails or exceeds the limit. */
    suspend fun processImage(
        script: String,
        bytes: ByteArray,
        cid: String,
        eid: String,
        page: Int,
        sourceKey: String?,
    ): ByteArray {
        require(bytes.size in 1..MAX_PROCESS_IMAGE_BYTES) { "Invalid processImage input size" }
        return imageLock.withLock {
            val args = JsValueCodec.plainJson(listOf(cid, eid, page, sourceKey))
            val runner = "(input => {\n$script\nreturn processImage(input, ...$args);\n})"
            withTimeoutOrNull(30_000) { withWorker { it.processImage(runner, bytes) } }
                ?: throw JavaScriptRuntimeException("processImage timed out")
        }
    }

    suspend fun modifyImage(functionSource: String, imageHandle: Long): Long {
        val runner = """
            (key => {
                $functionSource
                const output = modifyImage(new Image(key));
                if (!(output instanceof Image) || !Number.isSafeInteger(output.key)) throw new TypeError("modifyImage must return an Image");
                return output.key;
            })($imageHandle)
        """.trimIndent()
        return withWorker { it.modifyImage(runner, imageHandle) }
    }

    override fun close() {
        val active = synchronized(this) {
            if (closed) return
            closed = true
            workers.filterNotNull()
        }
        active.forEach { it.close() }
    }
}
