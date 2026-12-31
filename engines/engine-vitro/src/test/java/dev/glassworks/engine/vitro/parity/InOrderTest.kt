/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InOrderTest {
    @Test fun theResultsKeepTheItemsOrderWhicheverEndsFirst() {
        val lastEnded = CountDownLatch(1)
        val got = InOrder.map(listOf(0, 1, 2), 3) { i ->
            if (i == 2) lastEnded.countDown() else assertTrue(lastEnded.await(10, TimeUnit.SECONDS))
            "item $i"
        }
        assertEquals(listOf("item 0", "item 1", "item 2"), got.map { it.getOrThrow() })
    }

    @Test fun aFailureStaysInItsPlaceAndTheOthersGoOn() {
        val got = InOrder.map((0..9).toList(), 3) { i ->
            if (i == 4) throw OutOfMemoryError("item 4")
            i
        }
        assertEquals("item 4", got[4].exceptionOrNull()?.message)
        assertEquals((0..9).toList() - 4, got.mapNotNull { it.getOrNull() })
    }

    @Test fun neverMoreAtOnceThanAsked() {
        val now = AtomicInteger()
        val most = AtomicInteger()
        InOrder.map((0..29).toList(), 3) {
            most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
            Thread.sleep(5)
            now.decrementAndGet()
        }.forEach { it.getOrThrow() }
        assertTrue("${most.get()} at once", most.get() <= 3)
    }
}
