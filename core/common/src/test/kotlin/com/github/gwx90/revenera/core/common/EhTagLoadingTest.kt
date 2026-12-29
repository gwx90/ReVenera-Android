package com.github.gwx90.revenera.core.common

import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.common.text.TagVariant
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.Assert.*
import org.junit.Test

class EhTagLoadingTest {
    @Test
    fun headingsDoNotRequireAnAssetOrAnIndex() {
        for (variant in TagVariant.entries) {
            val traditional = variant == TagVariant.TRADITIONAL
            assertEquals(if (traditional) "畫師" else "画师", EhTagTranslator.translateCategory("aRTists", variant))
            assertEquals("原作", EhTagTranslator.translateCategory("PARODIES", variant))
            assertEquals(if (traditional) "狀態" else "状态", EhTagTranslator.translateCategory("Status", variant))
            assertEquals("作者", EhTagTranslator.translateCategory("Authors", variant))
            assertEquals("Unmapped", EhTagTranslator.translateCategory("Unmapped", variant))
        }
    }

    @Test
    fun coldStartDoesNotWaitAndConcurrentReadersShareIndex() = runBlocking {
        val caller = Thread.currentThread()
        val reads = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val loader = EhTagAssetLoader {
            assertNotSame(caller, Thread.currentThread())
            reads.incrementAndGet()
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            """{"artist":{"Green Dragon":"青龙"},"other":{"dragon":"龙"}}"""
        }
        val variant = TagVariant.SIMPLIFIED
        assertEquals(0, reads.get())
        val pending = loader.prewarm(this, variant)
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val second = loader.prewarm(this, variant)
        assertNull(loader.peek(variant))
        release.countDown()
        val tags = pending.await().getOrThrow()
        assertSame(tags, second.await().getOrThrow())
        assertSame(tags, loader.peek(variant))
        assertEquals(1, reads.get())
        assertEquals(2, tags.search("Rag").size)
        assertEquals("Green Dragon", tags.search("龙","artist").single().key)
        assertEquals("dragon", tags.suggest("龙").single().key)
    }

    @Test
    fun failedLoadCanRetry() = runBlocking {
        supervisorScope {
            var attempts = 0
            val loader = EhTagAssetLoader {
                if (++attempts == 1) throw IOException()
                """{"other":{"dragon":"龍"}}"""
            }
            val variant = TagVariant.TRADITIONAL
            assertTrue(loader.prewarm(this, variant).await().exceptionOrNull() is IOException)
            assertNull(loader.peek(variant))
            assertEquals("龍", loader.prewarm(this, variant).await().getOrThrow().suggest("dr").single().translation)
        }
    }

    @Test
    fun emptyAndInvalidRowsNeverPublish() = runBlocking {
        val responses = listOf("""{"other":{}}""", """{"other":{"bad":null," ":" "}}""",
            """{"other":{"book":"書"}}""").iterator()
        val loader = EhTagAssetLoader { responses.next() }
        val variant = TagVariant.TRADITIONAL
        repeat(2) {
            assertTrue(loader.prewarm(this, variant).await().isFailure)
            assertNull(loader.peek(variant))
        }
        assertEquals("書", loader.prewarm(this, variant).await().getOrThrow().suggest("bo").single().translation)
    }

    @Test
    fun cancelledWaiterDoesNotDiscardSharedLoad() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        val loader = EhTagAssetLoader {
            reads.incrementAndGet()
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            """{"other":{"book":"书"}}"""
        }
        val variant = TagVariant.SIMPLIFIED
        val first = loader.prewarm(this, variant)
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val second = loader.prewarm(this, variant)
        first.cancel()
        release.countDown()
        first.join()
        assertTrue(first.isCancelled)
        assertSame(second.await().getOrThrow(), loader.peek(variant))
        assertEquals(1, reads.get())
    }
}
