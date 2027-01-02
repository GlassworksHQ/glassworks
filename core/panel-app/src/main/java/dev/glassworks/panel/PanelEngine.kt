/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.panel

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.DashboardCompatibility
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.VitroCompatibility
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.scripts.engine.VitroScripts
import dev.glassworks.engine.vitro.webrtc.VitroWebRtc
import dev.glassworks.platform.AppBuild

/** What the engine starts with, from the settings, read once at the first open: as the generic app's. */
private fun engineSettings(context: Context, build: AppBuild): EngineSettings =
    KioskPrefs(context).run { EngineSettings(secureHosts(), zoom, remoteDebugging(build.debug), dashboard = url.ifEmpty { null }, cardScripts = cardScripts) }

/**
 * GeckoView with the kiosk's helper extension: the same engine, extension and page API as the other apps'. With
 * [vitro] on at process start, Vitro wraps it and draws Lovelace dashboards natively, falling back to GeckoView.
 */
fun panelEngine(build: AppBuild, vitro: Boolean = false): Engine {
    DashboardCompatibility.planner = VitroCompatibility
    val gecko = GeckoEngine(
        settings = { context -> engineSettings(context, build) },
        extension = GeckoEngine.Extension("resource://android/assets/extension/", "helper@s1kiosk.edm.sh", nativeApp = "glassworks"),
        logTag = "Glassworks",
        generatedBy = "Glassworks",
    )
    if (!vitro) return gecko
    // Its cameras play over WebRTC first, as HA's frontend does, then HLS and MJPEG.
    VitroWebRtc.register()
    // The JavaScript in its cards, once the setting is on.
    VitroScripts.register()
    return VitroEngine(
        fallback = gecko,
        settings = { context -> engineSettings(context, build) },
        tokenProvider = HaToken.panel,
    )
}
