/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.nspanelgen2

import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.FrameRelease
import dev.glassworks.nspanelgen2.frame.NsPanelGen2Agent
import dev.glassworks.nspanelgen2.frame.NsPanelGen2Frame
import dev.glassworks.nspanelgen2.frame.NsPanelGen2RootUpdates
import dev.glassworks.radio.RadioMode
import dev.glassworks.testing.FrameAgentContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NsPanelGen2AgentContractTest : FrameAgentContract("sonoff-nspanel-pro-gen2") {
    private val pub: File = Files.createTempDirectory("nspanel-gen2-pub").toFile()
    private val bluetooth = File(pub, "bluetooth-address")
    private val bundle = File(pub, "frame-bundle")

    private fun props() = mutableMapOf(
        FrameRelease.ID_PROP to NsPanelGen2Frame.ID,
        NsPanelGen2Agent.SERVICE to "running",
        NsPanelGen2Agent.VERSION to "2",
        NsPanelGen2Agent.PORTAL_STATUS to "off",
        NsPanelGen2Agent.HOTSPOT_NAME_STATUS to "glassworks",
        NsPanelGen2Agent.UPDATE_VERSION to "1",
    )

    /** Documentation MAC (RFC 7042), never a real adapter's. */
    private fun files(bt: Boolean = true, state: Boolean = true) {
        bluetooth.delete()
        bundle.delete()
        if (bt) bluetooth.writeText("00:00:5E:00:53:01\n")
        if (state) bundle.writeText("ok 0.1.0 0.1.0 -\n")
    }

    private fun agent(map: MutableMap<String, String>, owner: Int? = 0) =
        NsPanelGen2Agent(
            read = { map[it].orEmpty() },
            write = { k, v -> map[k] = v },
            bluetoothFile = bluetooth,
            bundleState = bundle,
            ownerUid = { owner },
            writeZone = { map[NsPanelGen2Agent.ZONE] = it },
        )

    override fun none() = agent(mutableMapOf()).also { files(bt = false, state = false) }
    override fun newest() = agent(props()).also { files() }
    override fun without(capability: AgentCapability): NsPanelGen2Agent {
        files(bt = capability != AgentCapability.BLUETOOTH_ADDRESS, state = capability != AgentCapability.FRAME_BUNDLE)
        return agent(props().apply {
            when (capability) {
                AgentCapability.TIME_ZONE -> remove(NsPanelGen2Agent.VERSION)
                AgentCapability.HOTSPOT_PORTAL -> remove(NsPanelGen2Agent.PORTAL_STATUS)
                AgentCapability.HOTSPOT_NAME -> remove(NsPanelGen2Agent.HOTSPOT_NAME_STATUS)
                AgentCapability.RADIO_MODE -> put(NsPanelGen2Agent.VERSION, "1")
                AgentCapability.RADIO_FIREWALL -> put(NsPanelGen2Agent.VERSION, "1")
                AgentCapability.APP_UPDATES -> remove(NsPanelGen2Agent.UPDATE_VERSION)
                else -> Unit
            }
        })
    }

    @Test fun contract2ExposesOnlyOffAndZigbeeTcp() {
        val map = props()
        val agent = agent(map)
        assertEquals(2, agent.version())
        assertTrue(agent.offers(AgentCapability.RADIO_MODE))
        assertTrue(agent.offers(AgentCapability.RADIO_FIREWALL))
        assertFalse(agent.offers(AgentCapability.RADIO_FIRMWARE))
        assertEquals(setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP), NsPanelGen2Frame.radioModes(agent.version()))
    }

    @Test fun stalePropertiesCannotEnableTheServiceOrChangeTheZone() {
        files(bt = false, state = false)
        for ((key, value) in listOf(
            FrameRelease.ID_PROP to "unknown",
            NsPanelGen2Agent.SERVICE to "stopped",
            NsPanelGen2Agent.VERSION to "0",
            NsPanelGen2Agent.VERSION to "invalid",
        )) {
            val map = props().apply { put(key, value); put(NsPanelGen2Agent.STATUS, "ok Etc/UTC") }
            val agent = agent(map)
            assertNull(agent.version())
            assertFalse(agent.offers(AgentCapability.TIME_ZONE))
            assertFalse(agent.offers(AgentCapability.HOTSPOT_PORTAL))
            assertFalse(agent.offers(AgentCapability.HOTSPOT_NAME))
            assertFalse(agent.offers(AgentCapability.RADIO_MODE))
            assertFalse(agent.offers(AgentCapability.RADIO_FIREWALL))
            assertEquals("", agent.status())
            agent.want("Etc/UTC")
            assertFalse(map.containsKey(NsPanelGen2Agent.ZONE))
        }
    }

    @Test fun repeatedZoneRequestsAreIdempotentAndCanBeReleased() {
        val map = props()
        val writes = mutableListOf<String>()
        val agent = NsPanelGen2Agent({ map[it].orEmpty() }, { k, v -> map[k] = v }, bluetooth, bundle, { 0 }) {
            writes += it
            map[NsPanelGen2Agent.ZONE] = it
        }
        agent.want("Etc/UTC")
        agent.want("Etc/UTC")
        agent.want("(off)")
        assertEquals(listOf("Etc/UTC", "(off)"), writes)
    }

    @Test fun anotherFramesStampOrAnAppOwnedFileOffersNoUpdatesOrBundles() {
        files()
        val foreign = agent(props().apply { put(FrameRelease.ID_PROP, "sonoff-nspanel-pro-120") })
        assertFalse(foreign.offers(AgentCapability.APP_UPDATES))
        assertFalse(foreign.offers(AgentCapability.FRAME_BUNDLE))
        assertNull(agent(props(), owner = 10_123).bundle.state())
        assertFalse(agent(props(), owner = 10_123).offers(AgentCapability.FRAME_BUNDLE))
    }

    @Test fun aBundleRequestStartsTheLoadersInstallService() {
        val map = props()
        agent(map).bundle.request()
        assertEquals("requested", map[NsPanelGen2Agent.BUNDLE_STATUS])
        assertEquals(NsPanelGen2Agent.BUNDLE_SERVICE, map["ctl.start"])
    }

    @Test fun onlyAWellFormedBluetoothAddressIsOffered() {
        val agent = agent(props())
        for (bad in listOf("garbage\n", "00:00:5E:00:53\n", "00:00:5E:00:53:0G\n")) {
            bluetooth.writeText(bad)
            assertNull(bad, agent.bluetoothAddress())
            assertFalse(bad, agent.offers(AgentCapability.BLUETOOTH_ADDRESS))
        }
        bluetooth.writeText("00:00:5e:00:53:01\n")
        assertEquals("00:00:5E:00:53:01", agent.bluetoothAddress())
    }

    @Test fun anInterruptedUpdateWaitIsNotASuccess() {
        val map = props()
        val updates = NsPanelGen2RootUpdates(
            read = { map[it].orEmpty() },
            write = { k, v -> map[k] = v },
            now = { 0L },
            sleep = { throw InterruptedException() },
        )
        try {
            assertNotNull(updates.install("0.1.0", {}) { false })
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun anAppUpdateFollowsTheServiceUntilItEnds() {
        val map = props()
        val seen = ArrayDeque(listOf("running", "ok"))
        val updates = NsPanelGen2RootUpdates(
            read = {
                if (it == NsPanelGen2Agent.UPDATE_STATUS && map[it] == "requested") seen.removeFirstOrNull() ?: "ok"
                else map[it].orEmpty()
            },
            write = { k, v -> map[k] = v },
            now = { 0L },
            sleep = {},
        )
        assertNull(updates.install("0.1.0", {}) { false })
        assertEquals(NsPanelGen2Agent.UPDATE_SERVICE, map["ctl.start"])
        map[NsPanelGen2Agent.UPDATE_STATUS] = "error: not an update of this app"
        assertEquals("not an update of this app", updates.lastFailure())
    }

    @Test fun diagnosticsListIncludesAdbNetworkAndRootAgentProperties() {
        for (prop in listOf(
            FrameRelease.ID_PROP, FrameRelease.VERSION_PROP,
            NsPanelGen2Agent.VERSION, NsPanelGen2Agent.AGENT_SOURCE,
            NsPanelGen2Agent.ADB_STATUS, NsPanelGen2Agent.ADB_AUTH, NsPanelGen2Agent.ADB_NETWORK,
            "ro.adb.secure", "service.adb.tcp.port",
            NsPanelGen2Agent.RADIO_STATUS,
        )) assertTrue("missing $prop", prop in NsPanelGen2Agent.DIAGNOSTICS)
    }
}
