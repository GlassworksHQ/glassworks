/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyx1i

import android.content.Context
import android.content.SharedPreferences
import dev.glassworks.manage.AgentAdbComputers
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.LogSource
import dev.glassworks.panel.PanelParts
import dev.glassworks.shellyx1i.frame.ShellyX1iFrame
import dev.glassworks.shellyxl.relay.BaseReport
import java.io.File

class ShellyX1iParts : PanelParts(X1I_MANAGE) {
    override fun paneFile(context: Context, namespace: String): SharedPreferences =
        if (namespace == RELAY) ShellyX1iFrame.relayFile(context) else super.paneFile(context, namespace)

    companion object {
        const val LAUNCHER = "dev.glassworks.shellyx1i.Launcher"
        const val RELAY = "relay"
        val PANES = PanelParts.PANES + RELAY

        internal val X1I_MANAGE = AppManage.Own(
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
                    BaseReport.PROPERTY, BaseReport.STATUS,
                )) appendLine("  $k = ${AppManage.prop(k)}")
            },
            logSource = { tag -> if (tag == "Glassworks.Relay") LogSource.RELAY else null },
            usb = { context, dir, event ->
                AgentAdbComputers(File(AgentAdbComputers.PUB), File(context.filesDir, AgentAdbComputers.REQUEST), File(dir, "adb-notes.json"), event)
            },
        )
    }
}
