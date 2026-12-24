package dev.glassworks.nspanel120

import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.FrameRelease
import dev.glassworks.nspanel120.frame.NsPanelAgent
import dev.glassworks.nspanel120.frame.NsPanelFrame
import dev.glassworks.nspanel120.frame.NsPanelRootUpdates
import dev.glassworks.testing.FrameAgentContract
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NsPanelAgentContractTest : FrameAgentContract("sonoff-nspanel-pro-120") {
    private val pub: File = Files.createTempDirectory("nspanel-pub").toFile()
    private val bluetooth = File(pub, "bluetooth-address")
    private val bundle = File(pub, "frame-bundle")

    private fun props() = mutableMapOf(
        FrameRelease.ID_PROP to NsPanelFrame.ID,
        NsPanelAgent.SERVICE to "running",
        NsPanelAgent.VERSION to "2",
        NsPanelAgent.PORTAL_STATUS to "off",
        NsPanelAgent.HOTSPOT_NAME_STATUS to "glassworks",
        NsPanelAgent.UPDATE_VERSION to "1",
    )

    /** The root side's files as the agent and loader write them (a documentation address, not a real adapter's). */
    private fun files(bt: Boolean = true, state: Boolean = true) {
        bluetooth.delete(); bundle.delete()
        if (bt) bluetooth.writeText("AA:BB:CC:DD:EE:01\n")
        if (state) bundle.writeText("ok 0.2.0 0.2.0 -\n")
    }

    /** [owner]: who owns the bundle state file and its directory (the loader's are root's, uid 0). */
    private fun agent(map: MutableMap<String, String>, owner: Int? = 0) =
        NsPanelAgent({ map[it].orEmpty() }, { k, v -> map[k] = v }, bluetooth, bundle, { owner }) { map[NsPanelAgent.ZONE] = it }

    override fun none() = agent(mutableMapOf()).also { files(bt = false, state = false) }
    override fun newest() = agent(props()).also { files() }
    override fun without(capability: AgentCapability): NsPanelAgent {
        files(bt = capability != AgentCapability.BLUETOOTH_ADDRESS, state = capability != AgentCapability.FRAME_BUNDLE)
        return agent(props().apply {
            when (capability) {
                AgentCapability.TIME_ZONE -> remove(NsPanelAgent.VERSION)
                AgentCapability.HOTSPOT_PORTAL -> remove(NsPanelAgent.PORTAL_STATUS)
                AgentCapability.HOTSPOT_NAME -> remove(NsPanelAgent.HOTSPOT_NAME_STATUS)
                AgentCapability.RADIO_MODE -> put(NsPanelAgent.VERSION, "1")
                AgentCapability.RADIO_FIREWALL -> put(NsPanelAgent.VERSION, "1")
                AgentCapability.APP_UPDATES -> remove(NsPanelAgent.UPDATE_VERSION)
                else -> Unit
            }
        })
    }

    @Test fun stalePropertiesCannotEnableTheServiceOrChangeTheZone() {
        files(bt = false, state = false)
        for ((key, value) in listOf(FrameRelease.ID_PROP to "unknown", NsPanelAgent.SERVICE to "stopped",
            NsPanelAgent.VERSION to "0", NsPanelAgent.VERSION to "invalid")) {
            val map = props().apply { put(key, value); put(NsPanelAgent.STATUS, "ok Etc/UTC") }
            val agent = agent(map)
            assertNull(agent.version())
            assertFalse(agent.offers(AgentCapability.TIME_ZONE))
            assertFalse(agent.offers(AgentCapability.HOTSPOT_PORTAL))
            assertFalse(agent.offers(AgentCapability.HOTSPOT_NAME))
            assertEquals("", agent.status())
            agent.want("Etc/UTC")
            assertFalse(map.containsKey(NsPanelAgent.ZONE))
        }
    }

    @Test fun repeatedRequestsAreIdempotentAndCanBeReleased() {
        val map = props()
        val writes = mutableListOf<String>()
        val agent = NsPanelAgent({ map[it].orEmpty() }, { k, v -> map[k] = v }, bluetooth, bundle, { 0 }) {
            writes += it; map[NsPanelAgent.ZONE] = it
        }
        agent.want("Etc/UTC")
        agent.want("Etc/UTC")
        agent.want("(off)")
        assertEquals(listOf("Etc/UTC", "(off)"), writes)
    }

    @Test fun anotherFramesStampOrAnAppOwnedFileOffersNoUpdatesOrBundles() {
        files()
        val foreign = agent(props().apply { put(FrameRelease.ID_PROP, "shelly-wall-display-xl") })
        assertFalse(foreign.offers(AgentCapability.APP_UPDATES))
        assertFalse(foreign.offers(AgentCapability.FRAME_BUNDLE))
        // a state file the app could have written itself is not the loader's
        assertNull(agent(props(), owner = 10_123).bundle.state())
        assertFalse(agent(props(), owner = 10_123).offers(AgentCapability.FRAME_BUNDLE))
    }

    @Test fun aBundleRequestStartsTheLoadersInstallService() {
        val map = props()
        agent(map).bundle.request()
        assertEquals("requested", map[NsPanelAgent.BUNDLE_STATUS])
        assertEquals(NsPanelAgent.BUNDLE_SERVICE, map["ctl.start"])
    }

    @Test fun onlyAWellFormedBluetoothAddressIsOffered() {
        val agent = agent(props())
        for (bad in listOf("garbage\n", "AA:BB:CC:DD:EE\n", "AA:BB:CC:DD:EE:0G\n")) {
            bluetooth.writeText(bad)
            assertNull(bad, agent.bluetoothAddress())
            assertFalse(bad, agent.offers(AgentCapability.BLUETOOTH_ADDRESS))
        }
        bluetooth.writeText("aa:bb:cc:dd:ee:01\n")
        assertEquals("AA:BB:CC:DD:EE:01", agent.bluetoothAddress())
    }

    @Test fun anInterruptedUpdateWaitIsNotASuccess() {
        val map = props()
        val updates = NsPanelRootUpdates({ map[it].orEmpty() }, { k, v -> map[k] = v }, now = { 0L }, sleep = { throw InterruptedException() })
        try {
            assertNotNull(updates.install("0.2.0", {}) { false })
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted() // clear it for the next test
        }
    }

    @Test fun anAppUpdateFollowsTheServiceUntilItEnds() {
        val map = props()
        // the service picks the request up, runs, then reports how it ended
        val seen = ArrayDeque(listOf("running", "ok"))
        val updates = NsPanelRootUpdates(
            { if (it == NsPanelAgent.UPDATE_STATUS && map[it] == "requested") seen.removeFirstOrNull() ?: "ok" else map[it].orEmpty() },
            { k, v -> map[k] = v }, now = { 0L }, sleep = {},
        )
        assertNull(updates.install("0.2.0", {}) { false })
        assertEquals(NsPanelAgent.UPDATE_SERVICE, map["ctl.start"])
        // a failure the service left while this process was replaced reads back at the next start
        map[NsPanelAgent.UPDATE_STATUS] = "error: not an update of this app"
        assertEquals("not an update of this app", updates.lastFailure())
    }

    @Test fun diagnosticsListIncludesAdbNetworkAndRootAgentProperties() {
        for (prop in listOf(
            FrameRelease.ID_PROP, FrameRelease.VERSION_PROP,
            NsPanelAgent.VERSION, NsPanelAgent.AGENT_SOURCE,
            NsPanelAgent.ADB_STATUS, NsPanelAgent.ADB_AUTH, NsPanelAgent.ADB_NETWORK,
            "ro.adb.secure", "service.adb.tcp.port",
            NsPanelAgent.RADIO_STATUS,
        )) assertTrue("missing $prop", prop in NsPanelAgent.DIAGNOSTICS)
    }
}
