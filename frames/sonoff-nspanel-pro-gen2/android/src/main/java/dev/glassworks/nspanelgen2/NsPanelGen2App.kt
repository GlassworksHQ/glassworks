/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.nspanelgen2

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.PaneFiles
import dev.glassworks.VitroSentinel
import dev.glassworks.device.DeviceHost
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.RadioStatus
import dev.glassworks.manage.AgentAdbComputers
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.LogSource
import dev.glassworks.nspanel_pro_gen2.BuildConfig
import dev.glassworks.nspanel_pro_gen2.R
import dev.glassworks.nspanelgen2.frame.NsPanelGen2Agent
import dev.glassworks.nspanelgen2.frame.NsPanelGen2Frame
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.panel.PanelParts
import dev.glassworks.panel.panelEngine
import dev.glassworks.platform.AppBuild
import dev.glassworks.platform.PanelAddress
import dev.glassworks.radio.RadioDefinition
import dev.glassworks.radio.RadioPrefs
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.setup.SetupState
import dev.glassworks.update.ReleaseLine
import java.io.File

class NsPanelGen2Parts(manage: AppManage.Own = NSPANEL_GEN2_MANAGE) : PanelParts(manage) {
    override fun paneFile(context: Context, namespace: String): SharedPreferences = when (namespace) {
        RADIO -> PaneFiles.open(context, namespace)
        RELAY -> NsPanelGen2Frame.relayFile(context)
        else -> super.paneFile(context, namespace)
    }

    override fun paneDefinitions(
        context: Context,
        runtime: GlassworksRuntime,
        frameDefinitions: List<PaneDefinition>,
    ): List<PaneDefinition> {
        val prefs = KioskPrefs(context)
        val radio = RadioDefinition.app(
            RadioPrefs(paneFile(context, RADIO)),
            setUpBefore = { SetupState.setUpBefore(prefs.haBase != null, prefs.haSeen, prefs.apiEncryption, prefs.haSetupSkipped) },
            agent = runtime.frame.agent,
            panelIp = { PanelAddress.now(context) },
            // Gen 2 ships at CONTRACT = 2: Off and Zigbee coordinator over TCP only.
            supportedModes = { NsPanelGen2Frame.radioModes(runtime.frame.agent.version()) },
        ) { prefs.haBase }
        return super.paneDefinitions(context, runtime, listOf(radio) + frameDefinitions)
    }

    override fun devicePanes(runtime: GlassworksRuntime, host: DeviceHost): List<Pane> {
        val ctx = host.paneContext.context
        val radio = runtime.paneDefinitions(ctx).filterIsInstance<RadioDefinition>()
            .map { it.pane(host.paneContext, panelIp = host::ipAddress) }
        return super.devicePanes(runtime, host) + radio
    }

    companion object {
        const val LAUNCHER = "dev.glassworks.nspanelgen2.Launcher"
        const val RADIO = "radio"
        const val RELAY = "relay"
        val PANES = PanelParts.PANES + RELAY

        /**
         * Manage page extras: USB & Network ADB (port 5556) through the frame agent, Radio/Relay/Time zone log
         * labels, and root diagnostics.
         */
        internal fun manage(
            frame: NsPanelGen2Frame? = null,
            prop: (String) -> String = AppManage::prop,
            pubDir: File = File(AgentAdbComputers.PUB),
        ) = AppManage.Own(
            diagnostics = {
                if (frame != null) {
                    appendLine("Frame agent: ${frame.agent.version() ?: "unavailable"}")
                    if (frame.agent.version() != null) {
                        appendLine("Time zone: ${frame.agent.status()}")
                        val rs = frame.agent.radio.status(RadioStatus.MODE)
                        if (rs.isNotEmpty()) appendLine("Radio: $rs")
                    }
                }
                appendLine()
                appendLine("Root side:")
                for (k in NsPanelGen2Agent.DIAGNOSTICS) appendLine("  $k = ${prop(k)}")
            },
            logSource = { tag ->
                when {
                    tag.startsWith("Glassworks.Radio") -> LogSource.RADIO
                    tag.startsWith("Glassworks.Relay") -> LogSource.RELAY
                    tag.startsWith("Glassworks.TimeZone") -> LogSource.TIME_ZONE
                    else -> null
                }
            },
            usb = { context, dir, event ->
                AgentAdbComputers(
                    pubDir,
                    File(context.filesDir, AgentAdbComputers.REQUEST),
                    File(dir, "adb-notes.json"),
                    event,
                    authStatus = { prop(AgentAdbComputers.AUTH) },
                    agentStatus = { prop(AgentAdbComputers.STATUS) },
                    netStatus = { prop(AgentAdbComputers.NETWORK) },
                )
            },
        )

        internal val NSPANEL_GEN2_MANAGE = manage()
    }
}

/** Glassworks for the SONOFF NSPanel Pro (Gen 2): the core on Gen 2's frame, as its own app. */
class NsPanelGen2App : Application(), GlassworksApp {
    private val build = AppBuild(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD,
        product = PRODUCT, notificationIcon = R.drawable.ic_notification,
    )

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this, Build.DEVICE, DeviceFrame.systemProperty("ro.product.version"))
        val parts = if (frame is NsPanelGen2Frame) NsPanelGen2Parts(NsPanelGen2Parts.manage(frame)) else NsPanelGen2Parts(AppManage.Own())
        // 2 GB RAM: keep the default Web (GeckoView) engine; do not force defaultVitroEnabled().
        GlassworksRuntime(frame, build, panelEngine(build, VitroSentinel.vitroAtStart(this)), parts, releases = RELEASES)
    }

    companion object {
        const val PRODUCT = "Glassworks"

        // Never offer an APK from the generic app or another panel.
        val RELEASES = ReleaseLine("glassworks-${NsPanelGen2Frame.ID}", "${NsPanelGen2Frame.ID}-", plainTags = false) { abi ->
            "glassworks-${NsPanelGen2Frame.ID}-${abi.id}"
        }

        fun frame(app: Application, device: String, productVersion: String): Frame =
            if (NsPanelGen2Frame.matches(device, productVersion)) {
                NsPanelGen2Frame(app.applicationContext ?: app, bootScaleFloor = BuildConfig.BOOT_SCALE_FLOOR)
            } else {
                GenericAndroid(app, presence = ProximityPresence("Glassworks.Screen"), light = AmbientLight("Glassworks.Screen"))
            }
    }
}
