package dev.glassworks.nspanel120

import android.app.Application
import android.os.Build
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.VitroSentinel
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.manage.AppManage
import dev.glassworks.nspanel120.frame.NsPanelFrame
import dev.glassworks.nspanel_pro_120.BuildConfig
import dev.glassworks.nspanel_pro_120.R
import dev.glassworks.panel.PanelParts
import dev.glassworks.panel.panelEngine
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.update.ReleaseLine

class NsPanelApp : Application(), GlassworksApp {
    private val build = AppBuild(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD,
        product = "Glassworks", notificationIcon = R.drawable.ic_notification,
    )

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this, Build.DEVICE, DeviceFrame.systemProperty("ro.product.version"))
        val parts = PanelParts(AppManage.Own(diagnostics = {
            if (frame is NsPanelFrame) {
                appendLine("Frame agent: ${frame.agent.version() ?: "unavailable"}")
                if (frame.agent.version() != null) appendLine("Time zone: ${frame.agent.status()}")
            }
        }))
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
