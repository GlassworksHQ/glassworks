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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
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
        "name: \"lightsensor-level\"\nABS (0003): 0028 : value $raw, min 0")
    private var getEvent: () -> Process = { sample(0) }
    // A made-up conversion makes it visible if a raw value leaks through as lux.
    private var convert: (Int) -> Float? = { it * 2f }
    private val source = Stk3a5xLight(
        ambient,
        toLux = { convert(it) },
        findDevice = { if (it == "lightsensor-level") "/dev/input/event8" else null },
        getEvent = { node ->
            check(node == "/dev/input/event8")
            workers.add(Thread.currentThread())
            getEvent()
        },
    )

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
        getEvent = { sample(33) }
        start()
        finish(beginRead())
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
