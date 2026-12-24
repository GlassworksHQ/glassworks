/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyxl

import android.content.Context
import android.content.SharedPreferences
import dev.glassworks.manage.AgentAdbComputers
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.LogSource
import dev.glassworks.panel.PanelParts
import dev.glassworks.shellyxl.frame.ShellyXlFrame
import java.io.File

class ShellyXlParts : PanelParts(XL_MANAGE) {
    override fun paneFile(context: Context, namespace: String): SharedPreferences =
        if (namespace == RELAY) ShellyXlFrame.relayFile(context) else super.paneFile(context, namespace)

    companion object {
        /** The launcher's and home screen's way in (AndroidManifest.xml): an alias of MainActivity with no permission. */
        const val LAUNCHER = "dev.glassworks.shellyxl.Launcher"

        /** The relay pane's id (frames/shelly-wall-display-xl/panes/relay). */
        const val RELAY = "relay"

        /** The panes this app has settings for. */
        val PANES = PanelParts.PANES + RELAY

        /** Manage page extras: USB ADB computer management through the frame agent, Relay log label, and root diagnostics. */
        internal val XL_MANAGE = AppManage.Own(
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
            logSource = { tag -> if (tag == "Glassworks.Relay") LogSource.RELAY else null },
            usb = { context, dir, event ->
                AgentAdbComputers(File(AgentAdbComputers.PUB), File(context.filesDir, AgentAdbComputers.REQUEST), File(dir, "adb-notes.json"), event)
            },
        )
    }
}
