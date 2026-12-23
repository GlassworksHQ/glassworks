/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.nspanelgen2

import android.app.Application
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.nspanelgen2.relay.NsPanelGen2RelayDefinition
import dev.glassworks.nspanelgen2.relay.NsPanelGen2RelayPane
import dev.glassworks.nspanelgen2.relay.SysfsGen2RelayDriver
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsItem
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
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class NsPanelGen2RelayPaneTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun context(publish: () -> Unit): PaneContext = PaneContext(
        context = app,
        prefs = { app.getSharedPreferences("gen2-relay-test-$it", 0) },
        device = DeviceIdentity(
            name = "gen2-test", friendlyName = "Gen 2 Test", macAddress = "02:00:00:00:00:01",
            esphomeVersion = "1", compilationTime = "now", manufacturer = "SONOFF", model = "NSPanel Pro (Gen 2)",
            voiceFeatures = 0,
        ),
        publishStates = publish,
        emit = {},
        entitiesChanged = {},
        sendEvent = { _, _ -> },
        build = AppBuild("0.1.0", 1, debug = true),
    )

    @Test fun readsInitialStateWithoutWritingOnStartOrStop() {
        val dir = Files.createTempDirectory("gen2-relays").toFile()
        val f1 = File(dir, "relay1").apply { writeText("1\n") }
        val f2 = File(dir, "relay2").apply { writeText("0\n") }
        val writes = mutableListOf<String>()
        val d1 = SysfsGen2RelayDriver(f1, writer = { f, v -> writes += "${f.name}=$v"; f.writeText(v) })
        val d2 = SysfsGen2RelayDriver(f2, writer = { f, v -> writes += "${f.name}=$v"; f.writeText(v) })
        var published = 0
        val pane = NsPanelGen2RelayPane(context { published++ }, listOf(d1, d2), poll = null)

        assertEquals(listOf("relay_1", "relay_2", "relay_1_name", "relay_2_name"), pane.entities().map { it.objectId })
        pane.start()
        assertEquals(true, pane.relayOn(1))
        assertEquals(false, pane.relayOn(2))
        assertTrue("start must not write sysfs", writes.isEmpty())
        assertEquals(1, published)

        pane.stop()
        assertTrue("stop must not write sysfs", writes.isEmpty())
    }

    @Test fun togglesRelay1AndRelay2IndependentlyActiveHigh() {
        val dir = Files.createTempDirectory("gen2-relays-toggle").toFile()
        val f1 = File(dir, "relay1").apply { writeText("0\n") }
        val f2 = File(dir, "relay2").apply { writeText("0\n") }
        var published = 0
        val pane = NsPanelGen2RelayPane(context { published++ }, SysfsGen2RelayDriver.forDir(dir), poll = null)
        pane.start()
        val s1 = pane.entities()[0] as SwitchEntity
        val s2 = pane.entities()[1] as SwitchEntity
        fun SwitchEntity.send(on: Boolean) = command(ProtoMessage(ProtoWriter().bool(2, on).toByteArray()))

        assertEquals("Off", s1.shownState())
        assertEquals("Off", s2.shownState())

        s1.send(true)
        assertEquals("1", f1.readText().trim())
        assertEquals("0", f2.readText().trim())
        assertEquals("On", s1.shownState())
        assertEquals("Off", s2.shownState())

        s2.send(true)
        assertEquals("1", f1.readText().trim())
        assertEquals("1", f2.readText().trim())
        assertEquals("On", s1.shownState())
        assertEquals("On", s2.shownState())

        s1.send(false)
        assertEquals("0", f1.readText().trim())
        assertEquals("1", f2.readText().trim())
        assertEquals("Off", s1.shownState())
        assertEquals("On", s2.shownState())
    }

    @Test fun pollsExternalStateChangesAndStopsCleanly() {
        val dir = Files.createTempDirectory("gen2-relays-poll").toFile()
        val f1 = File(dir, "relay1").apply { writeText("0\n") }
        val f2 = File(dir, "relay2").apply { writeText("0\n") }
        var published = 0
        val exec = Executors.newSingleThreadScheduledExecutor()
        try {
            val pane = NsPanelGen2RelayPane(context { published++ }, SysfsGen2RelayDriver.forDir(dir), poll = exec, pollMs = 20L)
            pane.start()
            val afterStart = published
            assertEquals(false, pane.relayOn(2))

            f2.writeText("1\n")
            val deadline = System.currentTimeMillis() + 2_000L
            while (pane.relayOn(2) != true && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(true, pane.relayOn(2))
            assertTrue("expected publish on external change", published > afterStart)

            pane.stop()
            val afterStop = published
            f1.writeText("1\n")
            Thread.sleep(80)
            assertEquals(false, pane.relayOn(1))
            assertEquals(afterStop, published)
        } finally {
            exec.shutdownNow()
            exec.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    @Test fun handlesMissingUnreadableAndRefusedSysfsGracefully() {
        val dir = Files.createTempDirectory("gen2-relays-missing").toFile()
        val missing = File(dir, "does-not-exist")
        val bad = File(dir, "relay2").apply { writeText("garbage\n") }
        val unreadable = SysfsGen2RelayDriver(
            file = File(dir, "relay1"),
            reader = { throw IOException("EACCES") },
            writer = { _, _ -> throw IOException("EROFS") },
        )
        val pane = NsPanelGen2RelayPane(context {}, listOf(unreadable, SysfsGen2RelayDriver(missing)), poll = null)
        pane.start()
        assertNull(pane.relayOn(1))
        assertNull(pane.relayOn(2))

        // Failed write must not crash or pretend the relay turned on.
        pane.setRelay(1, true)
        assertNull(pane.relayOn(1))

        assertNull(SysfsGen2RelayDriver(bad).read())
    }

    @Test fun previouslyOnRelayBecomingUnreadableReportsUnknown() {
        val dir = Files.createTempDirectory("gen2-relays-unreadable").toFile()
        var failRead = false
        val d1 = SysfsGen2RelayDriver(
            file = File(dir, "relay1"),
            reader = { if (failRead) throw IOException("EACCES") else "1\n" },
        )
        val d2 = SysfsGen2RelayDriver(
            file = File(dir, "relay2"),
            reader = { "0\n" },
        )
        var published = 0
        val prefs = app.getSharedPreferences("gen2-relay-unreadable", 0)
        val def = NsPanelGen2RelayDefinition(prefs, listOf(d1, d2))
        val pane = NsPanelGen2RelayPane(context { published++ }, listOf(d1, d2), poll = null)
        pane.start()
        assertEquals(true, pane.relayOn(1))
        assertEquals(false, pane.relayOn(2))
        val afterStart = published

        failRead = true
        pane.refresh()
        assertNull(pane.relayOn(1))
        assertEquals(false, pane.relayOn(2))
        assertEquals(afterStart + 1, published)
        val rows = def.settings(pane).single().items.filterIsInstance<SettingsItem.Switch>()
        assertEquals("Unknown", rows[0].detail)
        assertEquals("", rows[1].detail)
        assertEquals(listOf(null, false), pane.localRelays.map { it.on() })
    }

    /** The settings page's toggle switches on a thread of its own. */
    private fun SettingsItem.Switch.switchTo(on: Boolean) {
        val done = CountDownLatch(1)
        save(on) { why -> assertNull(why); done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test fun definitionExposesPaneSwitchAndLiveSettingsRows() {
        val dir = Files.createTempDirectory("gen2-relays-def").toFile()
        File(dir, "relay1").writeText("1\n")
        File(dir, "relay2").writeText("0\n")
        val prefs = app.getSharedPreferences("gen2-relay-def", 0)
        val def = NsPanelGen2RelayDefinition(prefs, SysfsGen2RelayDriver.forDir(dir))
        assertEquals("relay", def.id)
        assertEquals("relay_pane", def.switch.objectId)
        assertTrue(def.switch.default)
        assertTrue(def.switch.inSetup)

        val pane = def.pane(context {}, Executors.newSingleThreadScheduledExecutor())
        pane.start()
        val section = def.settings(pane).single()
        assertEquals(setOf("relay_1", "relay_2", "relay_1_name", "relay_2_name"), section.covers)
        val rows = section.items.filterIsInstance<SettingsItem.Switch>()
        assertEquals(listOf("Relay 1" to true, "Relay 2" to false), rows.map { it.title to it.value() })
        assertTrue("copying another panel's settings never switches this one's relays", rows.all { it.perPanel })
        rows[1].switchTo(true)
        assertEquals("1", File(dir, "relay2").readText().trim())
        assertEquals("relay 1 is left alone", "1", File(dir, "relay1").readText().trim())
        pane.localRelays[0].set(false)
        assertEquals("0", File(dir, "relay1").readText().trim())
        assertEquals(listOf(1, 2), pane.localRelays.map { it.number })
        pane.names[2] = "Hall"
        assertEquals("the names the outage screen shows", listOf(null, "Hall"), pane.localRelays.map { it.name() })
    }
}
