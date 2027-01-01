/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyx1i.frame

import android.app.Application
import android.app.admin.DeviceAdminReceiver
import android.content.Intent
import dev.glassworks.AdminReceiver
import dev.glassworks.KioskPrefs
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.frame.Capability
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.shellyx1i.ShellyX1iApp
import dev.glassworks.shellyxl.relay.RelayPane
import dev.glassworks.shellyxl.relay.SysfsRelayDriver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ShellyX1iFrameTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun frameJson(): JSONObject {
        val f = File("../design/frame.json")
        return JSONObject(f.readText())
    }

    @Test fun matchesOnlyCally() {
        assertTrue(ShellyX1iApp.frame(app, "Cally") is ShellyX1iFrame)
        assertFalse(ShellyX1iApp.frame(app, "Blake") is ShellyX1iFrame)
        assertFalse(ShellyX1iApp.frame(app, "Jenna") is ShellyX1iFrame)
    }

    @Test fun deviceAdminEnabledReachesTheAdminReceiver() {
        val intent = Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED).setPackage(app.packageName)
        val receivers = app.packageManager.queryBroadcastReceivers(intent, 0)
        assertTrue(receivers.any { it.activityInfo.name == AdminReceiver::class.java.name })
    }

    @Test fun onlyAPanelShellyNeverNamedGetsItsNodeNameAsHostName() {
        val p = mutableMapOf<String, String>()
        val props = object : X1iProps {
            override fun get(name: String) = p[name] ?: ""
            override fun set(name: String, value: String) { p[name] = value }
        }
        val frame = ShellyX1iFrame(app, agent = ShellyX1iAgent(props))
        frame.onNodeName("shelly-wall-display-x1i-a1b2c3")
        assertEquals("shelly-wall-display-x1i-a1b2c3", p["persist.mdns.hostname"])

        p["persist.mdns.hostname"] = "ShellyWallDisplay-A1B2C3"
        frame.onNodeName("shelly-wall-display-x1i-a1b2c3")
        assertEquals("ShellyWallDisplay-A1B2C3", p["persist.mdns.hostname"])
    }

    @Test fun providesAndAgentMatchFrameJson() {
        val json = frameJson()
        val frame = ShellyX1iFrame(app)
        assertEquals(json.getString("id"), frame.board)
        assertEquals(json.getString("name"), frame.displayName)

        val wantProvides = json.getJSONArray("provides").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        val gotProvides = frame.provides.map {
            when (it) {
                Capability.MICROPHONE -> "microphone"
                Capability.SPEAKER -> "speaker"
                Capability.BLUETOOTH_LE -> "bluetooth-le"
                Capability.RELAY -> "relay"
                else -> it.name.lowercase()
            }
        }.toSet()
        assertEquals(wantProvides, gotProvides)

        val wantCaps = json.getJSONObject("agent").getJSONArray("capabilities")
            .let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        val gotCaps = frame.agent.declared.map { it.id }.toSet()
        assertEquals(wantCaps, gotCaps)
        assertEquals(ShellyX1iAgent.DECLARED, frame.agent.declared)
    }

    @Test fun activeHighRelayAndNoBezelButtons() {
        val tmp = File.createTempFile("x1i-relay", ".txt").apply { deleteOnExit(); writeText("0\n") }
        val drv = SysfsRelayDriver(tmp, onValue = SysfsRelayDriver.ACTIVE_HIGH_ON, offValue = SysfsRelayDriver.ACTIVE_HIGH_OFF)
        assertEquals(false, drv.read())
        assertTrue(drv.write(true))
        assertEquals("1", tmp.readText().trim())
        assertEquals(true, drv.read())
        assertTrue(drv.write(false))
        assertEquals("0", tmp.readText().trim())

        val frame = ShellyX1iFrame(app)
        val defs = frame.paneDefinitions(app)
        assertEquals(1, defs.size)
        val ctx = PaneContext(
            app, { error("no prefs") },
            DeviceIdentity("x1i", "X1i", "02:00:00:00:00:01", "x", "x", "Shelly", "Wall Display X1i", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("0.1.0", 1, debug = true),
        )
        val pane = frame.panes(ctx, java.util.concurrent.Executors.newSingleThreadScheduledExecutor()).single() as RelayPane
        val entities = pane.entities()
        assertEquals(
            listOf(RelayPane.RELAY_1, RelayPane.RELAY_2, RelayPane.SWITCH_INPUT_1, RelayPane.WALL_SWITCH_LINK, "relay_1_name", "relay_2_name"),
            entities.map { it.objectId },
        )
        assertEquals("Relay 1", entities[0].name)
        assertEquals("Relay 2", entities[1].name)
        val section = defs.single().settings(pane).single()
        assertEquals(
            setOf(RelayPane.RELAY_1, RelayPane.RELAY_2, RelayPane.SWITCH_INPUT_1, RelayPane.WALL_SWITCH_LINK, "relay_1_name", "relay_2_name"),
            section.covers,
        )
    }

    /** What the firmware says about the base decides the relays; the host has no relay nodes, which count as "can't be read". */
    @Test fun theWallBaseComesFromTheFirmware() {
        val ctx = PaneContext(
            app, { error("no prefs") },
            DeviceIdentity("x1i", "X1i", "02:00:00:00:00:01", "x", "x", "Shelly", "Wall Display X1i", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("0.1.0", 1, debug = true),
        )
        val device = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        fun row(number: String): String {
            val frame = ShellyX1iFrame(app, prop = { if (it == "ro.hardware.power.board.mv") number else "" })
            val page = frame.paneDefinitions(app).single().settings(frame.panes(ctx, device).single()).single()
            return page.items.filterIsInstance<SettingsItem.Info>().first { it.title() == "Wall base" }.detail()
        }
        try {
            assertEquals(
                listOf("One output", "Two outputs", "Dimmer", "None", "Not detected"),
                listOf("166", "300", "400", "3300", "").map(::row),
            )
        } finally {
            device.shutdownNow()
        }
    }

    @Test fun defaultVitroEnabledRespectsExplicitChoice() {
        val prefs = KioskPrefs(app)
        assertFalse(prefs.vitroEnabled)

        prefs.defaultVitroEnabled()
        assertTrue(prefs.vitroEnabled)

        prefs.vitroEnabled = false
        prefs.defaultVitroEnabled()
        assertFalse(prefs.vitroEnabled)
    }
}
