/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyx1i.frame

import android.app.Application
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.AgentCapability.APP_UPDATES
import dev.glassworks.frame.AgentCapability.BLUETOOTH_ADDRESS
import dev.glassworks.frame.AgentCapability.FRAME_BUNDLE
import dev.glassworks.frame.AgentCapability.HOTSPOT_NAME
import dev.glassworks.frame.AgentCapability.HOTSPOT_PORTAL
import dev.glassworks.frame.AgentCapability.TIME_ZONE
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.FrameRelease
import dev.glassworks.shellyx1i.frame.ShellyX1iAgent.Names
import dev.glassworks.testing.FrameAgentContract
import java.io.File
import java.nio.file.Files
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The X1i's driver for the frame agent contract: its agent over fake properties, a fake bundle state file and Bluetooth file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShellyX1iAgentContractTest : FrameAgentContract("shelly-wall-display-x1i") {
    /** What the newest X1i root side shows. The address is a documentation one (RFC 7042). */
    private fun side(without: AgentCapability? = null, none: Boolean = false): FrameAgent {
        val p = HashMap<String, String>()
        if (!none) {
            p[Names.SERVICE_STATE] = "running"
            p[Names.VERSION] = "1"
            p[Names.UPDATE_VERSION] = "1"
            p[FrameRelease.ID_PROP] = ShellyX1iFrame.ID
            p[Names.PORTAL_STATUS] = "off"
            p[Names.HOTSPOT_NAME_STATUS] = "glassworks"
        }
        when (without) {
            TIME_ZONE -> p.remove(Names.SERVICE_STATE)
            APP_UPDATES -> p.remove(Names.UPDATE_VERSION)
            HOTSPOT_PORTAL -> p.remove(Names.PORTAL_STATUS)
            HOTSPOT_NAME -> p.remove(Names.HOTSPOT_NAME_STATUS)
            // An undo: the loader's marker is gone, the state file stays in /data.
            FRAME_BUNDLE -> p.remove(FrameRelease.ID_PROP)
            else -> Unit
        }
        val props = object : X1iProps {
            override fun get(name: String) = p[name] ?: ""
            override fun set(name: String, value: String) { p[name] = value }
        }
        val pub = Files.createTempDirectory("x1i-pub").toFile()
        val state = File(pub, "frame-bundle").apply { if (!none) writeText("ok 0.1.0 1000 -\n") }
        val bt = File(pub, "bluetooth-address")
        if (!none && without != BLUETOOTH_ADDRESS) bt.writeText("00:00:5E:00:53:01\n")
        return ShellyX1iAgent(props, bluetoothFile = bt, bundleState = state, ownerUid = { if (it.exists()) 0 else null })
    }

    override fun none() = side(none = true)
    override fun newest() = side()
    override fun without(capability: AgentCapability) = side(without = capability)
}
