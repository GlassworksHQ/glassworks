package dev.glassworks.nspanel120.frame

import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.FrameRelease
import dev.glassworks.frame.TimeZoneAgent
import java.util.concurrent.TimeUnit

/** Only the time zone is writable. A stale request on /data cannot announce the agent. */
class NsPanelAgent(
    private val read: (String) -> String = DeviceFrame::systemProperty,
    private val writeZone: (String) -> Unit = ::setZone,
) : FrameAgent, TimeZoneAgent {
    override val declared = setOf(AgentCapability.TIME_ZONE)
    override val timeZone: TimeZoneAgent get() = this

    override fun version(): Int? {
        if (read(FrameRelease.ID_PROP) != NsPanelFrame.ID || read(SERVICE) != "running") return null
        return read(VERSION).toIntOrNull()?.takeIf { it == 1 }
    }

    override fun offers(capability: AgentCapability) = capability in declared && version() != null
    override fun wanted() = read(ZONE)
    override fun current() = read("persist.sys.timezone")
    override fun status() = if (version() == null) "" else read(STATUS)
    override fun want(zone: String) {
        if (version() != null && zone != wanted()) writeZone(zone)
    }

    companion object {
        const val SERVICE = "init.svc.glassworks_agent"
        const val VERSION = "sys.glassworks.agent.version"
        const val ZONE = "persist.glassworks.timezone"
        const val STATUS = "sys.glassworks.timezone.status"

        private fun setZone(zone: String) {
            // Run as the application uid. The agent validates the value and reports the applied zone.
            try {
                val process = ProcessBuilder("/system/bin/setprop", ZONE, zone).start()
                if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroy()
            } catch (_: java.io.IOException) {
                // A stock device may deny the property write. The caller reads back the desired value.
            }
        }
    }
}
