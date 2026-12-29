package com.github.gwx90.revenera.feature.reader

import android.content.Context
import android.graphics.Point
import android.net.Uri
import android.os.Looper
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TileTasksTest {
    private val context = RuntimeEnvironment.getApplication()
    private val events = mutableListOf<String>()
    private val page = PageLease { events += "file" }
    private val view = object : SubsamplingScaleImageView(context) {
        override fun recycle() {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            events += "view"
            super.recycle()
        }
    }

    @Test
    fun queuedAndLateTasksCannotRunAfterDetachOrAffectTheReplacement() {
        val queue = mutableListOf<Runnable>()
        val tasks = TileTasks(page, view, null) { queue.add(it) }
        tasks.execute { error("Queued task started after unbind") }
        tasks.close()
        tasks.close()
        tasks.execute { error("Late callback restarted decoding") }
        queue.single().run()
        assertTrue(events.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("view"), events)
        // Even with the page still open, the old admission gate stays closed.
        val replacement = TileTasks(page, SubsamplingScaleImageView(context), null) { it.run() }
        replacement.execute { events += "new" }
        replacement.close()
        page.close()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("view", "new", "file"), events)
    }

    @Test
    fun unbindDoesNotWaitForInitOrExifAndRecyclesAfterBothWorkersFinish() {
        val entered = CountDownLatch(2)
        val init = CountDownLatch(1)
        val exif = CountDownLatch(1)
        val decoder = LeasedRegionDecoder(page, object : SkiaImageRegionDecoder() {
            override fun init(context: Context, uri: Uri): Point {
                entered.countDown()
                check(init.await(5, TimeUnit.SECONDS))
                return Point(20, 20)
            }
            override fun recycle() { events += "region" }
        })
        val pool = Executors.newFixedThreadPool(2)
        val queue = mutableListOf<Runnable>()
        val tasks = TileTasks(page, view, decoder) { queue.add(it) }
        try {
            tasks.execute { decoder.init(context, Uri.EMPTY) }
            tasks.execute {
                entered.countDown()
                check(exif.await(5, TimeUnit.SECONDS))
            }
            val workers = queue.map { pool.submit(it) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            tasks.close()
            page.close()
            // Main must be free to release the workers. Neither has completed yet.
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(events.isEmpty())
            init.countDown()
            workers.first().get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(events.isEmpty())
            exif.countDown()
            workers.last().get(5, TimeUnit.SECONDS)
            assertTrue(events.isEmpty())
            shadowOf(Looper.getMainLooper()).idle()
            decoder.recycle()
            tasks.close()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("view", "region", "file"), events)
        } finally {
            init.countDown()
            exif.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun workerFailureStillReturnsBothLeases() {
        val tasks = TileTasks(page, view, null) { it.run() }
        assertThrows(IllegalStateException::class.java) {
            tasks.execute {
                tasks.close()
                page.close()
                // The decoder may be done, but SSIV can still reopen this file for EXIF.
                assertTrue(events.isEmpty())
                error("Decode failed")
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("file", "view"), events)
    }
}
