/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A page reads what belongs to the main thread there, and never hangs on a busy one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MainReadTest {
    private val thread = HandlerThread("owner").apply { start() }
    private val owner = Handler(thread.looper)

    @After fun tearDown() { thread.quit() }

    @Test fun aReadRunsOnTheThreadThatOwnsIt() {
        val read = MainRead(owner, waitMs = 5_000)
        var on: Thread? = null
        assertTrue(read.run { on = Thread.currentThread() })
        assertEquals(thread, on)
        val nested = CountDownLatch(1)
        owner.post { if (read.run { }) nested.countDown() }
        assertTrue("at once on the thread itself, not waiting for it", nested.await(2, TimeUnit.SECONDS))
    }

    @Test fun aBusyThreadIsntWaitedForLongNorAgain() {
        val busy = CountDownLatch(1)
        owner.post { busy.await() }
        val read = MainRead(owner, waitMs = 200)
        assertFalse(read.run { })
        val since = System.nanoTime()
        repeat(20) { assertFalse(read.run { }) }
        assertTrue("20 more don't wait", (System.nanoTime() - since) / 1_000_000 < 200)
        busy.countDown()
        val end = System.nanoTime() + 5_000_000_000L
        while (!read.run { } && System.nanoTime() < end) Thread.sleep(5)
        assertTrue("and it reads again after", read.run { })
    }
}
