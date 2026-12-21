/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyx1i

import android.app.Application
import android.os.Build
import android.util.Log
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.VitroSentinel
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.panel.panelEngine
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.shelly_x1i.BuildConfig
import dev.glassworks.shelly_x1i.R
import dev.glassworks.shellyx1i.frame.ShellyX1iFrame
import dev.glassworks.update.ReleaseLine

/** Glassworks for the Shelly Wall Display X1i: the core on the X1i's frame, as its own app. */
class ShellyX1iApp : Application(), GlassworksApp {

    val build = AppBuild(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD,
        product = PRODUCT, notificationIcon = R.drawable.ic_notification,
    )

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this, Build.DEVICE)
        Log.i(TAG, "Frame: ${frame.board} (${frame.hardware.manufacturer} ${frame.hardware.model})")
        // 1 GB RAM on Android 11: default to Vitro on fresh X1i installs; users and VitroSentinel can still switch back.
        if (frame is ShellyX1iFrame) KioskPrefs(this).defaultVitroEnabled()
        runtime(frame, build, vitro = VitroSentinel.vitroAtStart(this))
    }

    companion object {
        const val PRODUCT = "Glassworks"
        const val TAG = "Glassworks"

        val RELEASES = ReleaseLine("glassworks-shelly-wall-display-x1i", "shelly-wall-display-x1i-", plainTags = false) { abi ->
            "glassworks-shelly-wall-display-x1i-${abi.id}"
        }

        fun frame(app: Application, device: String): Frame =
            ShellyX1iFrame.orElse(device, app, bootScaleFloor = BuildConfig.BOOT_SCALE_FLOOR) {
                GenericAndroid(app, presence = ProximityPresence("Glassworks.Screen"), light = AmbientLight("Glassworks.Screen"))
            }

        internal fun runtime(frame: Frame, build: AppBuild, vitro: Boolean = false): GlassworksRuntime =
            GlassworksRuntime(frame, build, panelEngine(build, vitro), ShellyX1iParts(), releases = RELEASES)
    }
}
