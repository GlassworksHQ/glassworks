/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameRelease
import dev.glassworks.testing.FrameAgentContract
import java.io.File
import java.nio.file.Files

class Mirror11AgentContractTest : FrameAgentContract("lululemon-mirror-1.1") {
    private val pub: File = Files.createTempDirectory("mirror11-pub").toFile()
    private val bluetooth = File(pub, "bluetooth-address")
    private val bundle = File(pub, "frame-bundle")

    private fun props() = mutableMapOf(
        FrameRelease.ID_PROP to DeviceFrame.LULULEMON_MIRROR_1_1.id,
        DeviceFrameAgent.Names.SERVICE_STATE to "running",
        DeviceFrameAgent.Names.VERSION to "1",
        DeviceFrameAgent.Names.PORTAL_STATUS to "off",
        DeviceFrameAgent.Names.HOTSPOT_NAME_STATUS to "glassworks",
        DeviceFrameAgent.Names.UPDATE_VERSION to "1",
    )

    private fun files(bt: Boolean = true, state: Boolean = true) {
        bluetooth.delete()
        bundle.delete()
        if (bt) bluetooth.writeText("AA:BB:CC:DD:EE:01\n")
        if (state) bundle.writeText("ok 0.1.0 0.1.0 -\n")
    }

    private fun agent(map: MutableMap<String, String>) = DeviceFrameAgent(
        frameId = DeviceFrame.LULULEMON_MIRROR_1_1.id,
        props = object : AgentProps {
            override fun get(name: String) = map[name].orEmpty()
            override fun set(name: String, value: String) { map[name] = value }
            override fun sleep(ms: Long) {}
        },
        bluetoothFile = bluetooth,
        bundleState = bundle,
        ownerUid = { 0 },
    )

    override fun none() = agent(mutableMapOf()).also { files(bt = false, state = false) }

    override fun newest() = agent(props()).also { files() }

    override fun without(capability: AgentCapability): DeviceFrameAgent {
        files(bt = capability != AgentCapability.BLUETOOTH_ADDRESS, state = capability != AgentCapability.FRAME_BUNDLE)
        return agent(props().apply {
            when (capability) {
                AgentCapability.TIME_ZONE -> remove(DeviceFrameAgent.Names.SERVICE_STATE)
                AgentCapability.HOTSPOT_PORTAL -> remove(DeviceFrameAgent.Names.PORTAL_STATUS)
                AgentCapability.HOTSPOT_NAME -> remove(DeviceFrameAgent.Names.HOTSPOT_NAME_STATUS)
                AgentCapability.APP_UPDATES -> remove(DeviceFrameAgent.Names.UPDATE_VERSION)
                else -> Unit
            }
        })
    }
}
