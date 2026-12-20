package dev.glassworks.nspanel120

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.ThreadJoin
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
import dev.glassworks.nspanel120.frame.NsPanelAgent
import dev.glassworks.nspanel120.frame.NsPanelFrame
import java.io.File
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

class NsPanelParts(manage: AppManage.Own = NSPANEL_MANAGE) : PanelParts(manage) {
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
            // Read on every use: the agent may publish its version after the app starts (#2819).
            supportedModes = { NsPanelFrame.radioModes(runtime.frame.agent.version()) },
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
        /**
         * Manage page extras: the radio's Thread share link and the Thread join's QR pages (#2818, as on the S1), USB &
         * Network ADB (port 5556) through the frame agent, Radio/Time zone log labels, and root diagnostics.
         */
        internal fun manage(
            frame: NsPanelFrame? = null,
            prop: (String) -> String = AppManage::prop,
            pubDir: File = File(AgentAdbComputers.PUB),
        ) = AppManage.Own(
            paneLinks = { id -> if (id == "radio") listOf(THREAD_SHARE to ThreadJoin.PATH) else emptyList() },
            // Thread repeater's join for a panel user who isn't an administrator: the QR code opens these.
            qrPaths = setOf(ThreadJoin.PATH, SignInServer.THREAD_CONTINUE, ThreadJoin.CALLBACK),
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
                for (k in NsPanelAgent.DIAGNOSTICS) appendLine("  $k = ${prop(k)}")
            },
            logSource = { tag ->
                when {
                    tag.startsWith("Glassworks.Radio") -> LogSource.RADIO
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

        internal val NSPANEL_MANAGE = manage()

        /** The radio row's link on Manage to the Thread join page. */
        internal const val THREAD_SHARE = "Share Home Assistant's Thread network (start it on the panel first)"
    }
}

class NsPanelApp : Application(), GlassworksApp {
    private val build = AppBuild(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD,
        product = "Glassworks", notificationIcon = R.drawable.ic_notification,
    )

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this, Build.DEVICE, DeviceFrame.systemProperty("ro.product.version"))
        val parts = if (frame is NsPanelFrame) NsPanelParts(NsPanelParts.manage(frame)) else NsPanelParts(AppManage.Own())
        GlassworksRuntime(frame, build, panelEngine(build, VitroSentinel.vitroAtStart(this)), parts, releases = RELEASES)
    }

    companion object {
        // Never offer an APK from the generic app or another panel.
        val RELEASES = ReleaseLine("glassworks-${NsPanelFrame.ID}", "${NsPanelFrame.ID}-", plainTags = false) { abi ->
            "glassworks-${NsPanelFrame.ID}-${abi.id}"
        }

        fun frame(app: Application, device: String, productVersion: String): Frame =
            if (NsPanelFrame.matches(device, productVersion)) NsPanelFrame(bootScaleFloor = BuildConfig.BOOT_SCALE_FLOOR)
            else GenericAndroid(app, presence = ProximityPresence("Glassworks.Screen"), light = AmbientLight("Glassworks.Screen"))
    }
}
