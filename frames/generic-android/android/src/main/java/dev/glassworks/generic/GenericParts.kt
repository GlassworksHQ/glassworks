/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.content.Context
import android.content.SharedPreferences
import dev.glassworks.AdminReceiver
import dev.glassworks.AppComponents
import dev.glassworks.AppParts
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.OverlayHost
import dev.glassworks.PaneFiles
import dev.glassworks.PaneOverlay
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.SignInServer
import dev.glassworks.device.DeviceHost
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.ManagePage
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.update.UpdateInstallReceiver

/** The slim app's parts: no panes and no overlays, only the core's dashboard, sign-in, Manage page and updater. */
class GenericParts : AppParts {

    override fun paneDefinitions(context: Context, runtime: GlassworksRuntime, frameDefinitions: List<PaneDefinition>): List<PaneDefinition> =
        frameDefinitions

    override fun overlays(runtime: GlassworksRuntime, host: OverlayHost): List<PaneOverlay> = emptyList()

    override val components = AppComponents(MainActivity::class.java, KioskService::class.java, AdminReceiver::class.java, UpdateInstallReceiver::class.java)

    override fun serviceStarted(context: Context, runtime: GlassworksRuntime) {
        runtime.voiceState = "off"
    }

    override fun paneFile(context: Context, namespace: String): SharedPreferences {
        require(namespace in PANES) { "No settings file for pane '$namespace'" }
        return PaneFiles.open(context, namespace)
    }

    override fun managePage(context: Context, runtime: GlassworksRuntime, signIn: SignInServer, tokens: HaTokenClient, prefs: KioskPrefs): ManagePage =
        AppManage(context, runtime, signIn, tokens, prefs, own = FrameAgentFactory.manageOwn(runtime.frame.agent))

    override fun devicePanes(runtime: GlassworksRuntime, host: DeviceHost): List<Pane> =
        runtime.frame.panes(host.paneContext, host.exec)

    companion object {
        /** The launcher's and home screen's way in (AndroidManifest.xml): an alias of MainActivity with no permission. */
        const val LAUNCHER = "dev.glassworks.generic.Launcher"

        /** Kept as upstream has it, so any core code that opens a pane's settings file still finds one. */
        val PANES = setOf("assist", "sendspin", "timers", "notifications", "video", "bluetooth-proxy", "camera", "diagnostics")
    }
}