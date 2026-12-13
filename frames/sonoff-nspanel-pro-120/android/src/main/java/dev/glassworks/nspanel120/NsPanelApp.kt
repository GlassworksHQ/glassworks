package dev.glassworks.nspanel120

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
import java.io.File
import dev.glassworks.nspanel120.frame.NsPanelFrame
import dev.glassworks.nspanel_pro_120.BuildConfig
import dev.glassworks.nspanel_pro_120.R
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

class NsPanelParts(manage: AppManage.Own = AppManage.Own()) : PanelParts(manage) {
    override fun paneFile(context: Context, namespace: String): SharedPreferences =
        if (namespace == "radio") PaneFiles.open(context, namespace) else super.paneFile(context, namespace)

    override fun paneDefinitions(
        context: Context,
        runtime: GlassworksRuntime,
        frameDefinitions: List<PaneDefinition>,
    ): List<PaneDefinition> {
        val prefs = KioskPrefs(context)
        val radio = RadioDefinition.app(
            RadioPrefs(paneFile(context, "radio")),
            setUpBefore = { SetupState.setUpBefore(prefs.haBase != null, prefs.haSeen, prefs.apiEncryption, prefs.haSetupSkipped) },
            agent = runtime.frame.agent,
            panelIp = { PanelAddress.now(context) },
            supportedModes = NsPanelFrame.RADIO_MODES,
        ) { prefs.haBase }
        return super.paneDefinitions(context, runtime, listOf(radio) + frameDefinitions)
    }

    override fun devicePanes(runtime: GlassworksRuntime, host: DeviceHost): List<Pane> {
        val ctx = host.paneContext.context
        val radio = runtime.paneDefinitions(ctx).filterIsInstance<RadioDefinition>()
            .map { it.pane(host.paneContext, panelIp = host::ipAddress) }
        return super.devicePanes(runtime, host) + radio
    }
}

class NsPanelApp : Application(), GlassworksApp {
    private val build = AppBuild(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD,
        product = "Glassworks", notificationIcon = R.drawable.ic_notification,
    )

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this, Build.DEVICE, DeviceFrame.systemProperty("ro.product.version"))
        val parts = NsPanelParts(AppManage.Own(
            diagnostics = {
                if (frame is NsPanelFrame) {
                    appendLine("Frame agent: ${frame.agent.version() ?: "unavailable"}")
                    if (frame.agent.version() != null) {
                        appendLine("Time zone: ${frame.agent.status()}")
                        val rs = frame.agent.radio.status(RadioStatus.MODE)
                        if (rs.isNotEmpty()) appendLine("Radio: $rs")
                    }
                    appendLine("Root side:")
                    for (k in listOf(
                        "ro.glassworks.frame.id", "ro.glassworks.frame.version",
                        "sys.glassworks.agent.version", "sys.glassworks.agent.source",
                        "sys.glassworks.adb.status", "sys.glassworks.adb.auth", "sys.glassworks.adb.network",
                        "ro.adb.secure", "service.adb.tcp.port",
                    )) appendLine("  $k = ${AppManage.prop(k)}")
                }
            },
            usb = if (frame is NsPanelFrame) { context, dir, event ->
                AgentAdbComputers(
                    File(AgentAdbComputers.PUB),
                    File(context.filesDir, AgentAdbComputers.REQUEST),
                    File(dir, "adb-notes.json"),
                    event,
                )
            } else null,
        ))
        GlassworksRuntime(frame, build, panelEngine(build, VitroSentinel.vitroAtStart(this)), parts, releases = RELEASES)
    }

    companion object {
        // Never offer an APK from the generic app or another panel.
        val RELEASES = ReleaseLine("glassworks-${NsPanelFrame.ID}", "${NsPanelFrame.ID}-", plainTags = false) { abi ->
            "glassworks-${NsPanelFrame.ID}-${abi.id}"
        }

        fun frame(app: Application, device: String, productVersion: String): Frame =
            if (NsPanelFrame.matches(device, productVersion)) NsPanelFrame()
            else GenericAndroid(app, presence = ProximityPresence("Glassworks.Screen"), light = AmbientLight("Glassworks.Screen"))
    }
}
