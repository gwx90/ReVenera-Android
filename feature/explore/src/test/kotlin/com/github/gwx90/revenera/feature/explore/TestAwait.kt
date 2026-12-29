package com.github.gwx90.revenera.feature.explore

import org.junit.Assert.assertTrue

/** Polls until the asynchronous engine work lands, failing the test on timeout. */
fun awaitUntil(timeoutMs: Long = 4_000, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline && !condition()) {
        Thread.sleep(20)
    }
    assertTrue("condition not met within " + timeoutMs + "ms", condition())
}
