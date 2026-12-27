/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyxl.frame

import android.app.Application
import android.content.Context
import android.os.Looper
import dev.glassworks.screen.LightSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Stk3a5xLightTest {
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private val values = mutableListOf<Float>()
    private val ambient = object : LightSource {
        var present = true
        var listener: ((Float) -> Unit)? = null
        override fun available(context: Context) = present
        override fun start(context: Context, onLux: (Float) -> Unit) { listener = onLux }
        override fun stop(context: Context) { listener = null }
    }
    private val workers = LinkedBlockingQueue<Thread>()
    private fun sample(raw: Int) = FakeProcess(status = 0, output =
        """
        add device 1: /dev/input/event8
          name:     "lightsensor-level"
          events:
            ABS (0003): 001c  : value 0, min 10, max 255, fuzz 0, flat 0, resolution 0
                        0028  : value $raw, min 100, max 65535, fuzz 0, flat 0, resolution 0
        """.trimIndent())
    private var getEvent: () -> Process = { sample(0) }
    // A made-up conversion makes it visible if a raw value leaks through past toLux.
    private var convert: (Int) -> Float? = { if (it >= 0) it * 2f else null }
    private val source = Stk3a5xLight(
        ambient,
        logTag = "Glassworks.Screen",
        toLux = { convert(it) },
        findDevice = { if (it == "lightsensor-level") "/dev/input/event8" else null },
        getEvent = { node ->
            check(node == "/dev/input/event8")
            workers.add(Thread.currentThread())
            getEvent()
        },
    )

    @Before fun clearLogs() = ShadowLog.clear()

    private fun start() = source.start(app) {
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        values.add(it)
    }

    private fun beginRead(): Thread {
        main.idleFor(350, TimeUnit.MILLISECONDS)
        return checkNotNull(workers.poll(5, TimeUnit.SECONDS))
    }

    private fun finish(worker: Thread) {
        worker.join(5000)
        assertFalse(worker.isAlive)
    }

    // Hold the fake getevent until idleFor(350 ms) has returned, then join the worker without
    // draining main so its posted result stays queued on the main looper.
    private fun queueRead(raw: Int) {
        val gate = CountDownLatch(1)
        var released = false
        getEvent = {
            released = gate.await(5, TimeUnit.SECONDS)
            sample(raw)
        }
        start()
        val worker = beginRead()
        gate.countDown()
        finish(worker)
        assertTrue(released)
    }

    @After fun stop() = source.stop(app)

    @Test fun silentSensorReportsZeroOnceAndThenFollowsAndroid() {
        start()
        finish(beginRead())
        main.idleFor(5, TimeUnit.SECONDS)
        assertEquals(listOf(0f), values)
        assertTrue(workers.isEmpty())
        ambient.listener!!(12f)
        ambient.listener!!(8f)
        assertEquals(listOf(0f, 12f, 8f), values)
    }

    @Test fun aRealReadingOrStopBeforeTheDelayAvoidsTheRead() {
        start()
        main.idleFor(349, TimeUnit.MILLISECONDS)
        ambient.listener!!(17f)
        main.idleFor(1, TimeUnit.SECONDS)
        assertNull(workers.poll(100, TimeUnit.MILLISECONDS))
        stop()
        start()
        stop()
        main.idleFor(1, TimeUnit.SECONDS)
        assertNull(workers.poll(100, TimeUnit.MILLISECONDS))
        assertEquals(listOf(17f), values)

        // With neither cancellation, the very same lookup and command must actually run.
        getEvent = { sample(21) }
        start()
        finish(beginRead())
        main.idle()
        assertEquals(listOf(17f, 42f), values)
    }

    @Test fun eventDuringReadWinsEvenWhenTheWorkerReturnsAValue() {
        getEvent = {
            try { CountDownLatch(1).await() } catch (_: InterruptedException) {}
            sample(19)
        }
        start()
        val worker = beginRead()
        ambient.listener!!(2f)
        finish(worker)
        main.idle()
        assertEquals(listOf(2f), values)
    }

    @Test fun stopInterruptsTheProcessAndRestartIgnoresOldEvents() {
        val process = FakeProcess(block = true)
        getEvent = { process }
        start()
        val late = ambient.listener!!
        val worker = beginRead()
        assertTrue(process.waiting.await(5, TimeUnit.SECONDS))
        stop()
        assertNull(ambient.listener)
        getEvent = { sample(7) }
        start()
        late(42f)
        finish(worker)
        assertTrue(process.killed)
        finish(beginRead())
        main.idle()
        assertEquals(listOf(14f), values)
    }

    @Test fun restartDiscardsAnAlreadyQueuedResult() {
        getEvent = { sample(11) }
        start()
        finish(beginRead())
        main.idle()
        assertEquals(listOf(22f), values)
        stop()

        // Queue another successful result, then restart before the main looper can deliver it.
        queueRead(33)
        stop()
        getEvent = { sample(44) }
        start()
        main.idle()
        assertEquals(listOf(22f), values)
        finish(beginRead())
        main.idle()
        assertEquals(listOf(22f, 88f), values)
    }

    @Test fun unknownUnitsCannotSetBrightnessEvenInLowLight() {
        convert = { null }
        getEvent = { sample(7) }
        start()
        finish(beginRead())
        main.idle()
        assertTrue(values.isEmpty())
        ambient.listener!!(400f)
        assertEquals(listOf(400f), values)
    }

    @Test fun unavailableSensorOrMissingToolLeavesAndroidInCharge() {
        ambient.present = false
        assertFalse(source.available(app))
        start()
        assertNull(ambient.listener)
        ambient.present = true
        getEvent = { throw IOException("no tool") }
        start()
        finish(beginRead())
        main.idle()
        assertTrue(values.isEmpty())
        ambient.listener!!(6f)
        assertEquals(listOf(6f), values)
    }

    @Test fun onlyNonnegativeAbsMiscFromTheNamedDeviceCounts() {
        val sample = """
            add device 1: /dev/input/event8
              name:     "lightsensor-level"
              events:
                ABS (0003): 001c  : value 92, min 10, max 255
                            0028  : value 0, min 100, max 65535
        """.trimIndent()
        assertEquals(0, Stk3a5xLight.parseAbsMisc(sample))
        assertEquals(123, Stk3a5xLight.parseAbsMisc(sample.replace("value 0", "value 123")))
        assertEquals(92, Stk3a5xLight.parseAbsMisc(sample.replace("001c", "0028")))
        for (bad in listOf("", sample.replace("0028", "001c"), sample.replace("ABS (0003)", "KEY (0001)"),
            sample.replace("lightsensor-level", "other"), sample.replace("value 0", "value -1"),
            sample.replace("value 0", "value 0x20"), sample.replace("value 0", "value 999999999999"))) {
            assertNull(Stk3a5xLight.parseAbsMisc(bad))
        }
    }

    @Test fun timeoutKillsTheProcessAndPublishesNothing() {
        val process = FakeProcess()
        assertNull(Stk3a5xLight.readAxis(process))
        assertTrue(process.killed)
    }

    @Test fun eventBeforeMainDrainsQueuedReadStillWins() {
        queueRead(25)
        // Worker has posted its result to main, but a live Android event arrives before main runs it.
        ambient.listener!!(9f)
        main.idle()
        assertEquals(listOf(9f), values)
        assertTrue(ShadowLog.getLogsForTag("Glassworks.Screen").none { it.msg.contains("initial read") })
    }

    @Test fun defaultConversionMatchesMeasuredXlDaylightOneToOne() {
        val measuredLevels = listOf(
            0, 1, 5, 6, 13, 14, 19, 20, 34, 35, 44, 45, 55, 56, 68, 75, 82, 83,
            96, 106, 107, 117, 132, 145, 146, 147, 165, 166, 167, 168, 169, 173, 174, 175, 176, 177, 178, 65535,
        )
        var currentRaw = 0
        val defaultSource = Stk3a5xLight(
            ambient,
            logTag = "Glassworks.Screen",
            findDevice = { if (it == "lightsensor-level") "/dev/input/event2" else null },
            getEvent = {
                workers.add(Thread.currentThread())
                sample(currentRaw)
            },
        )
        for (raw in measuredLevels) {
            currentRaw = raw
            values.clear()
            ShadowLog.clear()
            defaultSource.start(app) { values.add(it) }
            finish(beginRead())
            main.idle()
            assertEquals("raw=$raw should seed exact 1:1 lux", listOf(raw.toFloat()), values)
            assertTrue(ShadowLog.getLogsForTag("Glassworks.Screen").any {
                it.msg == "light: initial read ${raw.toFloat()} lx (raw=$raw)"
            })
            defaultSource.stop(app)
        }
    }

    @Test fun multiDeviceGeteventOutputUsesOnlyLightsensorLevel() {
        val multi = """
            add device 1: /dev/input/event1
              name:     "goodix-ts"
              events:
                ABS (0003): 0028  : value 999, min 0, max 4095
            add device 2: /dev/input/event2
              name:     "lightsensor-level"
              events:
                ABS (0003): 001c  : value 92, min 10, max 255, fuzz 0, flat 0, resolution 0
                            0028  : value 47, min 100, max 65535, fuzz 0, flat 0, resolution 0
              input props:
                <none>
            add device 3: /dev/input/event4
              name:     "gpio-keys"
              events:
                ABS (0003): 0028  : value 777, min 0, max 65535
        """.trimIndent()
        assertEquals(47, Stk3a5xLight.parseAbsMisc(multi))
    }

    @Test fun failedCommandCannotSupplyAReadingEvenWithValidOutput() {
        val output = "name: \"lightsensor-level\"\nABS (0003): 0028 : value 16, min 0"
        assertNull(Stk3a5xLight.readAxis(FakeProcess(status = 1, output = output)))
        assertEquals(16, Stk3a5xLight.readAxis(FakeProcess(status = 0, output = output)))
    }

    private class FakeProcess(
        val block: Boolean = false,
        val status: Int? = null,
        val output: String = "",
    ) : Process() {
        val waiting = CountDownLatch(1)
        var killed = false
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            assertEquals(2000, unit.toMillis(timeout))
            waiting.countDown()
            if (block) CountDownLatch(1).await()
            return status != null
        }
        override fun waitFor(): Int = error("unbounded wait")
        override fun exitValue(): Int = status ?: throw IllegalThreadStateException()
        override fun destroy() { killed = true }
        override fun getInputStream() = output.byteInputStream()
        override fun getErrorStream() = "".byteInputStream()
        override fun getOutputStream() = ByteArrayOutputStream()
    }
}
