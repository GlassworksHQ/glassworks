/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import android.app.Application
import java.util.LinkedList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** One test's end must not stop the page storage's writer for all that come after it in the process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PageWritesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val queuedWork = Class.forName("android.app.QueuedWork")

    private fun until(what: String, met: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!met() && System.nanoTime() < end) Thread.sleep(5)
        assertTrue(what, met())
    }

    @Test fun aWriteThatAResetThrewAwayHoldsNobodyUp() {
        // Android's queue is busy, as on a slow machine, and the writer waits for it with its own write in there.
        val busy = CountDownLatch(1)
        val go = CountDownLatch(1)
        queuedWork.getDeclaredMethod("queue", Runnable::class.java, java.lang.Boolean.TYPE)
            .invoke(null, Runnable { busy.countDown(); go.await(20, TimeUnit.SECONDS) }, false)
        assertTrue(busy.await(10, TimeUnit.SECONDS))
        HaPageStorage.forget(app, "gone")
        val work = queuedWork.getDeclaredField("sWork").apply { isAccessible = true }
        until("its write waits") { Thread.getAllStackTraces().any { (t, f) -> t.name == "ha-page-storage" && f.any { it.methodName.endsWith("waitToFinish") } } }
        // What Robolectric's reset between two tests does to the queue (ShadowQueuedWork), just after the writer said that it waits.
        (work.get(null) as LinkedList<*>).clear()
        go.countDown()

        finishPageWrites()
        HaPageStorage.putLater(app, HOME, """{"tab":"next"}""")
        finishPageWrites()
        assertEquals("the next test's report", "next", HaPageStorage.of(app).items(HOME)?.optString("tab"))
    }

    private companion object { const val HOME = "http://192.0.2.10:8123" }
}
