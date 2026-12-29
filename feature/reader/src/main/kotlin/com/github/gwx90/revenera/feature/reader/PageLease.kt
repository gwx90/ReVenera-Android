package com.github.gwx90.revenera.feature.reader

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException

/** Closing the owner stops admission. The last reader releases the underlying resource. */
internal class PageLease(private val release: () -> Unit) : Closeable {
    private var users = 1
    private var closed = false

    @Synchronized
    private fun enter(): Boolean {
        if (closed) return false
        users++
        return true
    }

    private fun leave() {
        if (synchronized(this) { --users == 0 }) release()
    }

    fun acquire(): Closeable? {
        if (!enter()) return null
        val returned = AtomicBoolean()
        return Closeable { if (returned.compareAndSet(false, true)) leave() }
    }

    // Keep bounded reads allocation-free, including one call per tile.
    inline fun <T> read(onClosed: () -> T = { throw IOException("Page released") }, block: () -> T): T {
        if (!enter()) return onClosed()
        return try {
            block()
        } finally {
            leave()
        }
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        leave()
    }
}

/** Both canvases may dispose a decoder while its factory or one of its tiles is still running. */
internal class DecoderSession(private val page: PageLease) : Closeable {
    private val started = AtomicBoolean()
    private var dispose: (() -> Unit)? = null
    private val calls = PageLease { dispose?.invoke() }

    inline fun <T> open(create: () -> T, crossinline recycle: (T) -> Unit): T = calls.read {
        check(started.compareAndSet(false, true))
        val pin = page.acquire() ?: throw IOException("Page released")
        try {
            val result = create()
            dispose = { pin.use { recycle(result) } }
            result
        } catch (failure: Throwable) {
            pin.close()
            throw failure
        }
    }

    inline fun <T> read(block: () -> T) =
        calls.read(onClosed = { throw CancellationException("Decoder disposed") }, block = block)

    override fun close() = calls.close()
}
