package dev.glassworks.shellyxl.frame

import android.app.Application
import dev.glassworks.shellyxl.relay.InputEvent
import dev.glassworks.shellyxl.relay.InputEventDecoder
import dev.glassworks.shellyxl.relay.InputEventSource
import dev.glassworks.shellyxl.relay.LinuxInputReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The radar on `gpio_keys`: `KEY_F5` detected, `KEY_F6` cleared, from the kernel's 24-byte `input_event`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RadarPresenceTest {
    private fun key(code: Int, value: Int, ms: Long = 1) = InputEvent(ms * 1000, InputEvent.EV_KEY, code, value)

    @Test fun f5IsSomeoneAndF6IsNobody() {
        assertEquals(true, RadarPresence.reading(key(InputEvent.KEY_F5, InputEvent.DOWN)))
        assertEquals(false, RadarPresence.reading(key(InputEvent.KEY_F6, InputEvent.DOWN)))
        assertNull(RadarPresence.reading(key(InputEvent.KEY_F5, InputEvent.UP)))
        assertNull(RadarPresence.reading(key(InputEvent.KEY_F1, InputEvent.DOWN)))
        assertNull(RadarPresence.reading(InputEvent(1, InputEvent.EV_SYN, 0, 0)))
    }

    @Test fun aRawNodeBecomesReadings() {
        val stream = ByteArrayOutputStream().apply {
            for (e in listOf(key(InputEvent.KEY_F5, 1, 1), InputEvent(1000, 0, 0, 0), key(InputEvent.KEY_F5, 0, 2), key(InputEvent.KEY_F6, 1, 3))) {
                write(InputEventDecoder.encode(e, InputEventDecoder.RECORD_64))
            }
        }.toByteArray()
        var opens = 0
        val reader = LinuxInputReader("radar", { RadarPresence.NODE }, recordSize = 24, retryMs = 60_000, open = {
            if (opens++ > 0) throw IOException("gone") else ByteArrayInputStream(stream)
        })
        val got = CopyOnWriteArrayList<Pair<Boolean, Float>>()
        val done = CountDownLatch(2)
        val radar = RadarPresence(reader, exists = { true }, post = { it.run() })
        radar.start(RuntimeEnvironment.getApplication()) { near, raw -> got += near to raw; done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        radar.stop(RuntimeEnvironment.getApplication())
        assertEquals(listOf(true to 1f, false to 0f), got.toList())
    }

    @Test fun itIsBuiltInAndStopsItsSource() {
        var stopped = false
        val source = object : InputEventSource {
            override fun start(onEvent: (InputEvent) -> Unit) {}
            override fun stop() { stopped = true }
        }
        val radar = RadarPresence(source, exists = { false }, post = { it.run() })
        assertTrue(radar.builtIn)
        assertEquals(false, radar.available(RuntimeEnvironment.getApplication()))
        radar.stop(RuntimeEnvironment.getApplication())
        assertTrue(stopped)
    }
}
