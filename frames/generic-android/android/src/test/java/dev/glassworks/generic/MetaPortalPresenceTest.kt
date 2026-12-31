/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.app.Application
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class MetaPortalPresenceTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private class FakeLineStream : MetaPortalPresence.LineStream {
        var starts = 0
        var stops = 0
        var onLine: ((String) -> Unit)? = null
        override fun start(onLine: (String) -> Unit) {
            starts++
            this.onLine = onLine
        }
        override fun stop() {
            stops++
            onLine = null
        }
        fun emit(line: String) { onLine?.invoke(line) }
    }

    private class FakeScheduler : MetaPortalPresence.Scheduler {
        var nowMs = 0L
        private val pending = ArrayList<Pair<Long, Runnable>>()
        override fun post(task: Runnable) { task.run() }
        override fun postDelayed(task: Runnable, delayMs: Long) { pending += (nowMs + delayMs) to task }
        override fun cancel(task: Runnable) { pending.removeAll { it.second === task } }
        fun advanceBy(ms: Long) {
            nowMs += ms
            while (true) {
                val due = pending.filter { it.first <= nowMs }.minByOrNull { it.first } ?: break
                pending.remove(due)
                due.second.run()
            }
        }
        val scheduledCount: Int get() = pending.size
    }

    @Test fun lateProcessFromAPreviousStartCannotReplaceTheNewReader() {
        class LogProcess : Process() {
            val reading = CountDownLatch(1)
            val destroyed = CompletableFuture<Unit>()
            override fun getInputStream() = object : InputStream() {
                override fun read(): Int {
                    reading.countDown()
                    destroyed.join()
                    return -1
                }
            }
            override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
            override fun getErrorStream(): InputStream = InputStream.nullInputStream()
            override fun waitFor() = 0
            override fun exitValue() = 0
            override fun destroy() { destroyed.complete(Unit) }
        }
        val first = LogProcess()
        val second = LogProcess()
        val starting = CountDownLatch(1)
        val finishStarting = CompletableFuture<Unit>()
        val launches = AtomicInteger()
        val stream = MetaPortalPresence.LogcatLineStream(launch = {
            if (launches.incrementAndGet() == 1) {
                starting.countDown()
                finishStarting.join() // Process creation can finish after stop interrupts the worker.
                first
            } else second
        })
        try {
            stream.start {}
            assertTrue(starting.await(5, TimeUnit.SECONDS))
            stream.start {}
            assertTrue(second.reading.await(5, TimeUnit.SECONDS))
            finishStarting.complete(Unit)
            first.destroyed.get(5, TimeUnit.SECONDS)
            assertEquals(1L, first.reading.count)
            assertFalse(second.destroyed.isDone)
            stream.stop()
            second.destroyed.get(5, TimeUnit.SECONDS)
            assertEquals(2, launches.get())
        } finally {
            finishStarting.complete(Unit)
            stream.stop()
            first.destroy()
            second.destroy()
        }
    }

    @Test fun classifiesPresenceHeartbeatsAndFastTrackLinesOnly() {
        assertTrue(MetaPortalPresence.classifyLine("1700000000.123  1200  1250 I PresenceManager: Notify people presence: true"))
        assertTrue(MetaPortalPresence.classifyLine("1700000030.456  1200  1250 I PresenceManager: onNotifyPresence presence updated"))
        assertTrue(MetaPortalPresence.classifyLine("1700000031.000  1200  1300 I aloha.CameraServiceController: Forcing fast track movement"))
        assertTrue(MetaPortalPresence.classifyLine("1700000031.010  1200  1300 I aloha.TrackAndHoldAiDirectorDefaultNudgeMovement: Forcing fast track movement"))

        assertFalse(MetaPortalPresence.classifyLine("--------- beginning of main"))
        assertFalse(MetaPortalPresence.classifyLine("1700000032.000  1200  1300 I aloha.TrackAndHoldAiDirectorDefaultNudgeMovement: Forcing brake movement"))
        assertFalse(MetaPortalPresence.classifyLine("1700000032.500  1200  1250 I PresenceManager: state idle"))
        assertFalse(MetaPortalPresence.classifyLine("1700000032.600  1200  1250 I PresenceManager: Notify people presence: false"))
        assertFalse(MetaPortalPresence.classifyLine("1700000032.700  1200  1250 I PresenceManager: onNotifyPresence presence updated=false"))
        assertFalse(MetaPortalPresence.classifyLine("1700000033.000  1200  1250 I OtherTag: Notify people presence"))
    }

    @Test fun unavailableWithoutReadLogsAndStartsNoStream() {
        val stream = FakeLineStream()
        val presence = MetaPortalPresence(stream = stream, scheduler = FakeScheduler(), hasPermission = { false })
        assertFalse(presence.builtIn)
        assertFalse(presence.ranged)
        assertTrue(presence.seesRoom)
        assertFalse(presence.available(app))

        val readings = ArrayList<Pair<Boolean, Float>>()
        presence.start(app) { near, raw -> readings += near to raw }
        assertEquals(0, stream.starts)
        assertTrue(readings.isEmpty())
    }

    @Test fun presenceLineReportsNearRefreshesTimerAndClearsAfterIdleWindow() {
        val stream = FakeLineStream()
        val scheduler = FakeScheduler()
        val presence = MetaPortalPresence(
            stream = stream,
            scheduler = scheduler,
            hasPermission = { true },
            clearAfterMs = 60_000L,
        )
        assertTrue(presence.available(app))

        val readings = ArrayList<Pair<Boolean, Float>>()
        presence.start(app) { near, raw -> readings += near to raw }
        assertEquals(1, stream.starts)

        stream.emit("1700000000.000 100 101 I aloha.TrackAndHoldAiDirectorDefaultNudgeMovement: Forcing fast track movement")
        assertEquals(listOf(true to 1f), readings)

        // Heartbeat at 30 s extends the 60 s clear window to t = 90 s.
        scheduler.advanceBy(30_000L)
        stream.emit("1700000030.000 100 101 I PresenceManager: Notify people presence")
        assertEquals(listOf(true to 1f, true to 1f), readings)

        // Still present at t = 89 s (59 s after last heartbeat).
        scheduler.advanceBy(59_000L)
        assertEquals(2, readings.size)

        // Clears at t = 90 s (60 s after last heartbeat).
        scheduler.advanceBy(1_000L)
        assertEquals(listOf(true to 1f, true to 1f, false to 0f), readings)

        // Unrelated log lines do not re-trigger near.
        stream.emit("1700000095.000 100 101 I aloha.TrackAndHoldAiDirectorDefaultNudgeMovement: Forcing brake movement")
        assertEquals(3, readings.size)
    }

    @Test fun stopCancelsClearTimerAndDropsLateCallbacks() {
        val stream = FakeLineStream()
        val deferred = ArrayList<Runnable>()
        val scheduler = object : MetaPortalPresence.Scheduler {
            val delayed = ArrayList<Runnable>()
            override fun post(task: Runnable) { deferred += task }
            override fun postDelayed(task: Runnable, delayMs: Long) { delayed += task }
            override fun cancel(task: Runnable) { delayed.remove(task) }
        }
        val presence = MetaPortalPresence(stream = stream, scheduler = scheduler, hasPermission = { true })
        val readings = ArrayList<Pair<Boolean, Float>>()

        presence.start(app) { near, raw -> readings += near to raw }
        stream.emit("1700000000.000 100 101 I PresenceManager: Notify people presence")
        assertEquals(1, deferred.size)
        deferred.removeAt(0).run()
        assertEquals(listOf(true to 1f), readings)
        assertEquals(1, scheduler.delayed.size)

        // Queue one more line, then stop before main thread runs it.
        stream.emit("1700000010.000 100 101 I PresenceManager: onNotifyPresence presence updated")
        presence.stop(app)
        assertEquals(1, stream.stops)
        assertTrue("clear timer cancelled on stop", scheduler.delayed.isEmpty())

        deferred.forEach(Runnable::run)
        assertEquals("late callback ignored after stop", 1, readings.size)
    }

    @Test fun logcatStartsAtTheNewReaderTimestampWithTagFiltersOnly() {
        assertEquals(
            listOf(
                "logcat", "-T", "1700000000.007", "-v", "epoch", "-s",
                "PresenceManager:I",
                "aloha.CameraServiceController:I",
                "aloha.TrackAndHoldAiDirectorDefaultNudgeMovement:I",
            ),
            MetaPortalPresence.logcatCommand(1_700_000_000_007L),
        )
        assertEquals("1700000005.000", MetaPortalPresence.logcatCommand(1_700_000_005_000L)[2])
    }
}
