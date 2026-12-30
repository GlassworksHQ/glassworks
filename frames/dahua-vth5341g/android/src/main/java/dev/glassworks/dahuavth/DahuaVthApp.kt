/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dahuavth

import android.app.Application
import android.util.Log
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.VitroSentinel
import dev.glassworks.dahua_vth5341g.BuildConfig
import dev.glassworks.dahua_vth5341g.R
import dev.glassworks.dahuavth.frame.DahuaVthFrame
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.panel.panelEngine
import dev.glassworks.platform.AppBuild
import dev.glassworks.update.ReleaseLine

/** Glassworks for the Dahua VTH5341G-W: the core on the VTH5341G-W's frame, as its own app. */
class DahuaVthApp : Application(), GlassworksApp {

    val build = AppBuild(
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD,
        product = PRODUCT, notificationIcon = R.drawable.ic_notification,
    )

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this)
        Log.i(TAG, "Frame: ${frame.board} (${frame.hardware.manufacturer} ${frame.hardware.model})")
        runtime(frame, build, vitro = VitroSentinel.vitroAtStart(this))
    }

    companion object {
        const val PRODUCT = "Glassworks"
        const val TAG = "Glassworks"

        val RELEASES = ReleaseLine("glassworks-dahua-vth5341g", "dahua-vth5341g-", plainTags = false) { abi ->
            "glassworks-dahua-vth5341g-${abi.id}"
        }

        fun frame(app: Application, prop: (String) -> String = DeviceFrame::systemProperty): Frame =
            DahuaVthFrame.orElse(prop, app, bootScaleFloor = BuildConfig.BOOT_SCALE_FLOOR) {
                GenericAndroid(app)
            }

        internal fun runtime(frame: Frame, build: AppBuild, vitro: Boolean = false): GlassworksRuntime =
            GlassworksRuntime(frame, build, panelEngine(build, vitro), DahuaVthParts(), releases = RELEASES)
    }
}
