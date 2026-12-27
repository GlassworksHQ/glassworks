/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dahuavth.frame

import android.app.Application
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.AgentCapability.APP_UPDATES
import dev.glassworks.frame.AgentCapability.FRAME_BUNDLE
import dev.glassworks.frame.AgentCapability.HOTSPOT_NAME
import dev.glassworks.frame.AgentCapability.HOTSPOT_PORTAL
import dev.glassworks.frame.AgentCapability.TIME_ZONE
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.FrameRelease
import dev.glassworks.dahuavth.frame.DahuaVthAgent.Names
import dev.glassworks.testing.FrameAgentContract
import java.io.File
import java.nio.file.Files
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The VTH5341G-W's driver for the frame agent contract over fake properties and bundle state file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DahuaVthAgentContractTest : FrameAgentContract("dahua-vth5341g") {
    private fun side(without: AgentCapability? = null, none: Boolean = false): FrameAgent {
        val p = HashMap<String, String>()
        if (!none) {
            p[Names.SERVICE_STATE] = "running"
            p[Names.VERSION] = "1"
            p[Names.UPDATE_VERSION] = "1"
            p[FrameRelease.ID_PROP] = DahuaVthFrame.ID
            p[Names.PORTAL_STATUS] = "off"
            p[Names.HOTSPOT_NAME_STATUS] = "glassworks"
        }
        when (without) {
            TIME_ZONE -> p.remove(Names.SERVICE_STATE)
            APP_UPDATES -> p.remove(Names.UPDATE_VERSION)
            HOTSPOT_PORTAL -> p.remove(Names.PORTAL_STATUS)
            HOTSPOT_NAME -> p.remove(Names.HOTSPOT_NAME_STATUS)
            FRAME_BUNDLE -> p.remove(FrameRelease.ID_PROP)
            else -> Unit
        }
        val props = object : VthProps {
            override fun get(name: String) = p[name] ?: ""
            override fun set(name: String, value: String) { p[name] = value }
        }
        val pub = Files.createTempDirectory("vth-pub").toFile()
        val state = File(pub, "frame-bundle").apply { if (!none) writeText("ok 1.0.0 1000 -\n") }
        return DahuaVthAgent(props, bundleState = state, ownerUid = { if (it.exists()) 0 else null })
    }

    override fun none() = side(none = true)
    override fun newest() = side()
    override fun without(capability: AgentCapability) = side(without = capability)
}
