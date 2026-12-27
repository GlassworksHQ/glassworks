/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dahuavth.io

import android.app.Application
import dev.glassworks.dahuavth.frame.DahuaVthFrame
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.pane.PaneContext
import dev.glassworks.platform.AppBuild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DahuaVthIoPaneTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private class FakeOutput(var state: Boolean? = false, var allowWrite: Boolean = true, var failRead: Boolean = false) : VthOutputDriver {
        var writes = 0
        override fun read() = if (failRead) null else state
        override fun write(on: Boolean): Boolean {
            writes++
            if (!allowWrite) return false
            state = on
            return true
        }
    }

    private class FakeInput(var triggered: Boolean? = false) : VthInputDriver {
        override fun read() = triggered
    }

    private fun ctx(onPublish: () -> Unit = {}): PaneContext = PaneContext(
        context = app,
        prefs = { DahuaVthFrame.relayFile(app) },
        device = DeviceIdentity("dahua-vth5341g", "Dahua VTH5341G-W", "00:00:5E:00:53:01", "x", "x", "Dahua", "VTH5341G-W", 0),
        publishStates = onPublish,
        emit = {},
        entitiesChanged = {},
        sendEvent = { _, _ -> },
        build = AppBuild("0.1.0", 1, debug = true),
    )

    @Test fun readsWithoutWritingOnStartAndSwitchesOutputs() {
        val out1 = FakeOutput(false)
        val out2 = FakeOutput(true)
        val inputs = List(8) { FakeInput(it == 2) }
        val tamper = FakeInput(false)
        var publishes = 0
        val pane = DahuaVthIoPane(ctx { publishes++ }, listOf(out1, out2), inputs, tamper, poll = null)

        assertEquals(2 + 8 + 1 + 2, pane.entities().size)
        pane.start()
        assertEquals(0, out1.writes)
        assertEquals(0, out2.writes)
        assertEquals(false, pane.relayOn(1))
        assertEquals(true, pane.relayOn(2))
        assertEquals(true, pane.alarmTriggered(3))
        assertEquals(false, pane.alarmTriggered(1))
        assertEquals(false, pane.tamperTriggered())
        assertTrue(publishes >= 1)

        pane.setRelay(1, true)
        assertEquals(1, out1.writes)
        assertEquals(true, pane.relayOn(1))

        out1.failRead = true
        pane.setRelay(1, false)
        assertNull(pane.relayOn(1))
        out1.failRead = false
        pane.refresh()
        assertEquals(false, pane.relayOn(1))

        inputs[0].triggered = true
        tamper.triggered = true
        pane.refresh()
        assertEquals(true, pane.alarmTriggered(1))
        assertEquals(true, pane.tamperTriggered())
        pane.stop()
    }

    @Test fun sysfsDriversParseActiveHighOutputActiveLowInputAndSaradcTamper() {
        val dir = Files.createTempDirectory("vth-sysfs").toFile()
        val g13 = File(dir, "gpio13/value").apply { parentFile.mkdirs(); writeText("0\n") }
        val g99 = File(dir, "gpio99/value").apply { parentFile.mkdirs(); writeText("1\n") }
        val adc = File(dir, "in_voltage1_raw").apply { writeText("1023\n") }

        val out = SysfsGpioOutput(g13)
        assertFalse(out.read()!!)
        assertTrue(out.write(true))
        assertTrue(out.read()!!)

        val inp = SysfsGpioInput(g99)
        assertFalse(inp.read()!!) // 1 = open/clear
        g99.writeText("0\n")
        assertTrue(inp.read()!!)  // 0 = grounded/triggered

        val tamper = SaradcTamperInput(adc)
        assertFalse(tamper.read()!!) // 1023 >= 512
        adc.writeText("102\n")
        assertTrue(tamper.read()!!)  // 102 < 512
        adc.writeText("bad\n")
        assertNull(tamper.read())
    }
}
