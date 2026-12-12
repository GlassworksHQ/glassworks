package dev.glassworks.nspanel120

import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.FrameRelease
import dev.glassworks.nspanel120.frame.NsPanelAgent
import dev.glassworks.nspanel120.frame.NsPanelFrame
import dev.glassworks.testing.FrameAgentContract
import org.junit.Assert.*
import org.junit.Test

class NsPanelAgentContractTest : FrameAgentContract("sonoff-nspanel-pro-120") {
    private fun props() = mutableMapOf(
        FrameRelease.ID_PROP to NsPanelFrame.ID,
        NsPanelAgent.SERVICE to "running",
        NsPanelAgent.VERSION to "1",
    )

    private fun agent(map: MutableMap<String, String>) =
        NsPanelAgent({ map[it].orEmpty() }) { map[NsPanelAgent.ZONE] = it }

    override fun none() = agent(mutableMapOf())
    override fun newest() = agent(props())
    override fun without(capability: AgentCapability) = agent(props().apply { remove(NsPanelAgent.VERSION) })

    @Test fun stalePropertiesCannotEnableTheServiceOrChangeTheZone() {
        for ((key, value) in listOf(FrameRelease.ID_PROP to "unknown", NsPanelAgent.SERVICE to "stopped",
            NsPanelAgent.VERSION to "0", NsPanelAgent.VERSION to "invalid")) {
            val map = props().apply { put(key, value); put(NsPanelAgent.STATUS, "ok Etc/UTC") }
            val agent = agent(map)
            assertNull(agent.version())
            assertFalse(agent.offers(AgentCapability.TIME_ZONE))
            assertEquals("", agent.status())
            agent.want("Etc/UTC")
            assertFalse(map.containsKey(NsPanelAgent.ZONE))
        }
    }

    @Test fun repeatedRequestsAreIdempotentAndCanBeReleased() {
        val map = props()
        val writes = mutableListOf<String>()
        val agent = NsPanelAgent({ map[it].orEmpty() }) { writes += it; map[NsPanelAgent.ZONE] = it }
        agent.want("Etc/UTC")
        agent.want("Etc/UTC")
        agent.want("(off)")
        assertEquals(listOf("Etc/UTC", "(off)"), writes)
    }
}
