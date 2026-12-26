/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyx2i

import android.app.Application
import android.os.Build
import android.util.Log
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.VitroSentinel
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.panel.panelEngine
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.shelly_x2i.BuildConfig
import dev.glassworks.shelly_x2i.R
import dev.glassworks.shellyx2i.frame.ShellyX2iFrame
import dev.glassworks.update.ReleaseLine

/** Glassworks for the Shelly Wall Display X2i: the core on the X2i's frame, as its own app. */
class ShellyX2iApp : Application(), GlassworksApp {

    val build = AppBuild(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD,
        product = PRODUCT, notificationIcon = R.drawable.ic_notification,
    )

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this, Build.DEVICE)
        Log.i(TAG, "Frame: ${frame.board} (${frame.hardware.manufacturer} ${frame.hardware.model})")
        runtime(frame, build, vitro = VitroSentinel.vitroAtStart(this))
    }

    companion object {
        const val PRODUCT = "Glassworks"
        const val TAG = "Glassworks"

        val RELEASES = ReleaseLine("glassworks-shelly-wall-display-x2i", "shelly-wall-display-x2i-", plainTags = false) { abi ->
            "glassworks-shelly-wall-display-x2i-${abi.id}"
        }

        fun frame(app: Application, device: String): Frame =
            ShellyX2iFrame.orElse(device, app, bootScaleFloor = BuildConfig.BOOT_SCALE_FLOOR) {
                GenericAndroid(app, presence = ProximityPresence("Glassworks.Screen"), light = AmbientLight("Glassworks.Screen"))
            }

        internal fun runtime(frame: Frame, build: AppBuild, vitro: Boolean = false): GlassworksRuntime =
            GlassworksRuntime(frame, build, panelEngine(build, vitro), ShellyX2iParts(), releases = RELEASES)
    }
}
