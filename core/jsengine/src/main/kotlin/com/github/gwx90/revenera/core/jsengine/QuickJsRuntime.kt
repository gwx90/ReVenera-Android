package com.github.gwx90.revenera.core.jsengine

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One context, one executor. Pending JS results suspend the caller without blocking the VM. */
class QuickJsRuntime(
    private val context: Context,
    internal val dispatcherBridge: JsMessageDispatcher,
    private val appVersion: String = ComicSourceParser.DEFAULT_APP_VERSION,
    threadName: String = "revenera-quickjs",
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, threadName).apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val closed = AtomicBoolean(false)
    private class Pending {
        val ready = CompletableDeferred<Unit>()
        var value: Any? = null
    }
    // Only the VM thread touches the maps. Cancellation must reach IO even while the VM is busy.
    private class Invocation(
        var response: Pending?, parent: Job, val access: SourceAccess?, val language: String,
    ) {
        val signal = Job(parent)
        val tasks = mutableMapOf<Long, Job>()
    }
    private val calls = mutableMapOf<Long, Invocation>()
    private var sequence = 0L
    private var nativeHandle = 0L
    private var ownerThread: Thread? = null
    internal val html = HtmlDocumentStore()
    internal var imageFrame: ImageFrame? = null
        private set

    // Only one processImage call is admitted by the pool. The VM owns the pending result and
    // cancellation hook until we take the bytes or cancel, without exporting callback handles.
    internal suspend fun processImage(runner: String, bytes: ByteArray): ByteArray {
        val language = dispatcherBridge.configuredLanguage()
        return onOwner {
            val limit = QuickJsWorkerPool.MAX_PROCESS_IMAGE_BYTES
            var cancelled = false
            var output: ByteArray? = null
            try {
                execute(language = language) { token ->
                    QuickJsNative.nativeProcessImage(nativeHandle, token, runner, bytes, limit)
                }
            } catch (failure: CancellationException) {
                cancelled = true
                throw failure
            } finally {
                if (nativeHandle != 0L) output = QuickJsNative.nativeFinishImage(nativeHandle, cancelled, limit)
            }
            checkNotNull(output) { "processImage returned no bytes" }
        }
    }

    internal suspend fun modifyImage(script: String, input: Long): Long =
        ImageFrame(dispatcherBridge.imageBridge).use { frame ->
            val job = currentCoroutineContext().job
            val result = evaluate { token ->
                imageFrame = frame
                try {
                    QuickJsNative.nativeEval(nativeHandle, token, script, "<modifyImage>")
                } finally {
                    imageFrame = null
                }
                job.ensureActive()
            }
            if (result !is Long) {
                releaseCallbacks(result)
                error("Expected an image handle")
            }
            // Keep ownership in the frame until dispatch back to the caller has succeeded.
            check(result == input || frame.transfer(result)) { "Unexpected image handle" }
            result
        }

    suspend fun eval(source: String, filename: String = "<eval>"): Any? = evaluate { token ->
        QuickJsNative.nativeEval(nativeHandle, token, source, filename)
    }

    suspend fun call(functionSource: String, args: List<Any?> = emptyList()): Any? {
        val script = """
            (() => {
                const fn = eval("(" + ${JsValueCodec.encode(functionSource)} + "\n)");
                return fn(...__revenera_decode(JSON.parse(${JsValueCodec.encode(JsValueCodec.encode(args))})));
            })()
        """.trimIndent()
        return eval(script, "<function>")
    }

    suspend fun invokeCallback(handle: JsCallbackRef, args: List<Any?> = emptyList()): Any? {
        require(handle.owner === this) { "Callback belongs to another QuickJS runtime" }
        val encoded = JsValueCodec.encode(args)
        return evaluate { token ->
            QuickJsNative.nativeInvokeCallback(nativeHandle, token, handle.id, encoded)
        }
    }

    private suspend fun evaluate(start: (Long) -> Unit): Any? {
        val response = Pending()
        try {
            // A synchronous APP.locale callback must never wait for DataStore on the VM thread.
            val language = dispatcherBridge.configuredLanguage()
            return onOwner { execute(response, language, start) }
        } catch (error: Throwable) {
            // Cancellation can win after JS settled, even on dispatch back to the caller.
            if (response.value != null) releaseCallbacks(response.value)
            throw error
        }
    }

    internal suspend fun callbackCount(): Int = onOwner { QuickJsNative.nativeCallbackCount(nativeHandle) }

    suspend fun releaseCallback(handle: JsCallbackRef) {
        require(handle.owner === this) { "Callback belongs to another QuickJS runtime" }
        releaseCallbacks(handle)
    }

    /** Release nested callback handles returned to a client such as the image loader. */
    suspend fun releaseCallbacks(value: Any?) {
        if (closed.get()) return
        withContext(NonCancellable) {
            try {
                withContext(dispatcher) { if (!closed.get()) releaseOnOwner(value) }
            } catch (failure: CancellationException) {
                // Concurrent close drains the entire native list before shutting down the executor.
                if (!closed.get()) throw failure
            }
        }
    }

    internal fun releaseOnOwner(value: Any?, except: JsCallbackRef? = null) {
        check(Thread.currentThread() === ownerThread)
        value.forEachCallback {
            if (it !== except && it.owner === this && nativeHandle != 0L) {
                QuickJsNative.nativeReleaseCallback(nativeHandle, it.id)
            }
        }
    }

    fun registerSourceSettings(key: String, settings: Map<String, Any?>) =
        dispatcherBridge.registerSourceSettings(key, settings)

    // JNI entry points called synchronously from this executor only.
    // A suspended image script shares its VM with unrelated jobs, including their continuations.
    fun isClosing(callId: Long): Boolean = closed.get() || calls[callId]?.let {
        it.signal.isCancelled && it.response?.ready?.isActive == true
    } == true

    private fun activeCall(id: Long) = calls[id]?.takeUnless { closed.get() || it.signal.isCancelled }

    fun onSyncMessage(encoded: String, callId: Long): String {
        val call = calls[callId]
        return dispatcherBridge.dispatchScoped(encoded, this, activeCall(callId) != null, call?.access, call?.language ?: "system")
    }

    @OptIn(DelicateCoroutinesApi::class)
    fun onAsyncMessage(encoded: String, token: Long, callId: Long): Boolean {
        val call = activeCall(callId) ?: return false
        // Once JS transfers handles, even an immediately cancelled job must enter dispatchAsync's finally.
        call.tasks[token] = scope.launch(ioDispatcher + (call.access ?: kotlin.coroutines.EmptyCoroutineContext), start = CoroutineStart.ATOMIC) {
            val task = coroutineContext.job
            val link = call.signal.invokeOnCompletion { if (it != null) task.cancel() }
            val result = try {
                runCatching { dispatcherBridge.dispatchAsync(encoded, this@QuickJsRuntime) }
            } finally {
                link.dispose()
            }
            withContext(dispatcher) {
                if (closed.get() || call.signal.isCancelled) return@withContext
                val error = when (val failure = result.exceptionOrNull()) {
                    is CancellationException -> {
                        // Invalidate before rejection can run a stale catch/finally on this VM.
                        call.signal.cancel(failure)
                        call.response?.ready?.cancel(failure)
                        null
                    }
                    null -> null
                    else -> failure.message ?: failure.toString()
                }
                QuickJsNative.nativeCompletePromise(nativeHandle, callId, token, result.getOrNull(), error)
                // Completing a Promise can enqueue the next await or re-arm a timer.
                call.tasks.remove(token)
                if (call.response == null && call.tasks.isEmpty()) calls.remove(callId)
            }
        }
        return true
    }

    // A false acknowledgement leaves ownership with the JS encoder for rollback.
    fun onNativePromise(token: Long, encoded: String?, error: String?): Boolean {
        val call = calls[token] ?: return false
        val response = call.response?.takeIf { it.ready.isActive && !call.signal.isCancelled } ?: return false
        if (error != null) return response.ready.completeExceptionally(JavaScriptRuntimeException(error))
        return try {
            response.value = JsValueCodec.decode(encoded ?: "null", this)
            response.ready.complete(Unit)
        } catch (failure: Throwable) {
            response.ready.completeExceptionally(failure)
            false
        }
    }

    private suspend fun execute(
        response: Pending = Pending(), language: String = "system", start: (Long) -> Unit,
    ): Any? {
        val token = ++sequence
        val access = currentCoroutineContext()[SourceAccess]
        access?.let { dispatcherBridge.checkAccess(it) }
        val call = Invocation(response, currentCoroutineContext().job, access, language)
        calls[token] = call
        return try {
            // A synchronously fulfilled Promise can settle inside this very call.
            start(token)
            response.ready.await()
            // A successful script may leave independent timers running without retaining its result.
            if (!call.signal.complete()) call.signal.ensureActive()
            call.response = null
            if (call.tasks.isEmpty()) calls.remove(token)
            response.value
        } catch (failure: Throwable) {
            calls.remove(token)
            call.signal.cancel()
            if (!closed.get()) {
                for (promise in call.tasks.keys) {
                    QuickJsNative.nativeCompletePromise(nativeHandle, token, promise, null, null)
                }
            }
            // Callback release may itself need the VM thread.
            withContext(NonCancellable) { call.tasks.values.joinAll() }
            throw failure
        }
    }

    private suspend fun <T> onOwner(action: suspend () -> T): T {
        check(!closed.get()) { "QuickJsRuntime is closed" }
        return withContext(dispatcher) {
            check(!closed.get()) { "QuickJsRuntime is closed" }
            if (nativeHandle == 0L) initialize()
            action()
        }
    }

    private suspend fun initialize() {
        ownerThread = Thread.currentThread()
        fun asset(path: String) = context.assets.open(path).bufferedReader().use { it.readText() }
        val script = "globalThis.appVersion = ${JsValueCodec.encode(appVersion)};\n" + asset("init.js")
        nativeHandle = QuickJsNative.nativeCreateRuntime(this, asset("revenera-bridge.js"))
        check(nativeHandle != 0L) { "Unable to create QuickJS-NG runtime" }
        try {
            execute { token -> QuickJsNative.nativeEval(nativeHandle, token, script, "assets/init.js") }
        } catch (error: Throwable) {
            QuickJsNative.nativeDestroyRuntime(nativeHandle)
            nativeHandle = 0L
            throw error
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        scope.cancel()
        dispatcherBridge.detach(this)
        // Queue destruction even when close is requested in a synchronous UI hook.
        // The active native call must return before we release its context.
        val done = executor.submit {
            calls.values.forEach { it.response?.ready?.cancel() }
            calls.clear()
            if (nativeHandle != 0L) {
                QuickJsNative.nativeDestroyRuntime(nativeHandle)
                nativeHandle = 0L
            }
            html.clear()
            try {
                dispatcherBridge.uiBridge.detach(this)
            } finally {
                dispatcher.close()
            }
        }
        if (Thread.currentThread() !== ownerThread) done.get()
    }
}

class JavaScriptRuntimeException(message: String) : RuntimeException(message)
