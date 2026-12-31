/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.NoAgent
import dev.glassworks.manage.AgentAdbComputers
import dev.glassworks.manage.AppManage
import dev.glassworks.screen.PresenceSource
import java.io.File

/**
 * Direct (GitHub / Kiln) build factory: wires [DeviceFrameAgent] and Manage's USB / Network ADB & root-side
 * diagnostics on rooted `device` frames whose Kiln boot patch ships the shared `frame-agent/` root
 * helper (e.g. Mirror 1.1), and keeps [NoAgent] / empty [AppManage.Own] on normal tablets, phones,
 * and unrooted frames.
 */
internal object FrameAgentFactory {
    fun forFrame(frame: DeviceFrame?, filesDir: File? = null): FrameAgent =
        if (frame != null && frame.hasAgent) {
            DeviceFrameAgent(frame.id, requestDir = filesDir?.let { File(it, "agent") })
        } else {
            NoAgent
        }

    fun presenceFor(frame: DeviceFrame?): PresenceSource? =
        if (frame == DeviceFrame.META_PORTAL || frame == DeviceFrame.META_PORTAL_PLUS || frame == DeviceFrame.META_PORTAL_GO) {
            MetaPortalPresence()
        } else {
            null
        }

    fun manageOwn(agent: FrameAgent): AppManage.Own =
        if (agent is DeviceFrameAgent) {
            AppManage.Own(
                diagnostics = {
                    appendLine()
                    appendLine("Root side:")
                    for (k in listOf(
                        "ro.glassworks.frame.id", "ro.glassworks.frame.version",
                        "sys.glassworks.agent.version", "sys.glassworks.agent.source",
                        "sys.glassworks.adb.status", "sys.glassworks.adb.auth", "sys.glassworks.adb.network",
                        "ro.adb.secure", "service.adb.tcp.port",
                        "sys.glassworks.portal.status", "sys.glassworks.hotspot_name.status",
                        "sys.glassworks.timezone.status", "sys.glassworks.update.version",
                    )) appendLine("  $k = ${AppManage.prop(k)}")
                },
                usb = { context, dir, event ->
                    AgentAdbComputers(
                        File(AgentAdbComputers.PUB),
                        File(context.filesDir, AgentAdbComputers.REQUEST),
                        File(dir, "adb-notes.json"),
                        event,
                    )
                },
            )
        } else {
            AppManage.Own()
        }
}
