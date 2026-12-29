package com.github.gwx90.revenera.feature.reader

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PageLeaseTest {
    @Test
    fun failedDecoderInitReleasesItsPinWithoutWaitingForViewDisposal() {
        var releases = 0
        val page = PageLease { releases++ }
        val session = DecoderSession(page)
        assertThrows(IOException::class.java) {
            session.open<Unit>({ throw IOException("invalid image") }, { error("No decoder to recycle") })
        }
        page.close()
        assertEquals(1, releases)
        session.close()
        assertEquals(1, releases)
    }

    @Test
    fun concurrentReadersCanFinishButCannotReopenOrDoubleRelease() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(50) {
                val closed = AtomicInteger()
                val lease = PageLease { closed.incrementAndGet() }
                val ready = CountDownLatch(8)
                val finish = CountDownLatch(1)
                val readers = List(8) {
                    pool.submit {
                        val token = checkNotNull(lease.acquire())
                        ready.countDown()
                        check(finish.await(5, TimeUnit.SECONDS))
                        token.close()
                        token.close()
                    }
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                lease.close()
                lease.close()
                assertNull(lease.acquire())
                assertEquals(0, closed.get())
                finish.countDown()
                readers.forEach { it.get(5, TimeUnit.SECONDS) }
                assertEquals(1, closed.get())
                assertNull(lease.acquire())
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
