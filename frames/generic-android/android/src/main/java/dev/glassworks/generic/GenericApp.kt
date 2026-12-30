/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.app.Application
import android.content.Context
import android.util.Log
import dev.glassworks.dashboard.DashboardCompatibility
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.VitroCompatibility
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.clarity.MirrorCameraTrial
import dev.glassworks.engine.vitro.webrtc.VitroWebRtc
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.generic_android.BuildConfig
import dev.glassworks.generic_android.R
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.screen.TestHold
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.VitroSentinel
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketMode
import dev.glassworks.update.ReleaseLine

/** Glassworks for generic Android (#23): the core on any Android 8+ device, as its own app. */
class GenericApp : Application(), GlassworksApp {

    /** This APK's build, from its BuildConfig, under its own name and with the mark in its notification. */
    val build = AppBuild(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD, product = PRODUCT,
        notificationIcon = R.drawable.ic_notification)

    override val pocket get() = GenericParts.POCKET_PARTS.takeIf { offersPocket(BuildConfig.APPLICATION_ID) }

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this)
        Log.i(TAG, "Frame: ${frame.board} (${frame.hardware.manufacturer} ${frame.hardware.model})")
        // Vitro is read once, here: the engine is chosen for the whole process, so a change waits for a restart. While
        // it's on, VitroSentinel turns it off for the next start if it keeps crashing the app just after it starts.
        // Setting up Glassworks Pocket is the one time the engine is made before the mode is saved: it goes on into the
        // dashboard in this same process, on the engine Pocket starts out with.
        runtime(frame, build, vitro = FirstRun.open(this) || VitroSentinel.vitroAtStart(this))
    }

    companion object {
        /** The app's name, as it announces itself (AppBuild.product) and as its launcher label says. */
        const val PRODUCT = "Glassworks"
        const val TAG = "Glassworks"

        /**
         * The legacy build's id (#198): Android 6-7 on GeckoView 144, for older tablets and the lululemon Mirror.
         * Its own app next to this one, so neither ever installs over or updates the other.
         */
        const val LEGACY_APPLICATION_ID = "dev.glassworks.generic_android.legacy"

        /**
         * The Google Play build's id (#1499): the generic app as Play installs and updates it (the `play` build type).
         * Its own app next to the GitHub one, with Play's signing key, so neither installs over the other.
         */
        const val PLAY_APPLICATION_ID = "dev.glassworks.play"

        /** The device as this app sees it: [GenericAndroid], with Android's standard proximity and light sensors. */
        fun frame(app: Application): GenericAndroid = GenericAndroid(
            app,
            presence = ProximityPresence("Glassworks.Screen"),
            light = AmbientLight("Glassworks.Screen"),
            agent = FrameAgentFactory.forFrame(DeviceFrame.of(DeviceFrame::systemProperty), app.filesDir),
        )

        /**
         * The runtime on [frame]: GeckoView with the kiosk's extension, and this app's panes ([GenericParts]). [vitro]:
         * The user had Vitro on when the process started ([engine]).
         */
        internal fun runtime(frame: Frame, build: AppBuild, vitro: Boolean = false, applicationId: String = BuildConfig.APPLICATION_ID): GlassworksRuntime =
            GlassworksRuntime(frame, build, engine(build, applicationId, vitro = vitro), GenericParts(pocketOffered = offersPocket(applicationId)), releases = releaseLine(applicationId))

        /**
         * The releases this build updates from: the legacy build's own line (#198), its debug build's
         * (`applicationIdSuffix ".debug"`) included, the Google Play build's (#1499), which Play installs, else the
         * generic app's. A debug legacy build on the generic line would be offered releases that need Android 8.
         */
        internal fun releaseLine(applicationId: String): ReleaseLine = when {
            legacy(applicationId) -> ReleaseLine.GENERIC_ANDROID_LEGACY
            applicationId == PLAY_APPLICATION_ID -> ReleaseLine.GENERIC_ANDROID_PLAY
            else -> ReleaseLine.GENERIC_ANDROID
        }

        /** Every build but the legacy one can be Glassworks Pocket (#1878). */
        internal fun offersPocket(applicationId: String) = !legacy(applicationId)

        private fun legacy(applicationId: String) = applicationId.removeSuffix(".debug") == LEGACY_APPLICATION_ID

        /**
         * What the engine starts with, from the settings: read once, at the first open. The dashboard is the
         * origin the legacy engine stays on (#198), and a test's own dashboard while its hold lasts
         * (ScreenPolicy.testDashboard, Clarity's fake Home Assistant); the current engine doesn't read it. As the S1
         * app's (KioskApp), but the legacy build never turns on remote debugging (#29), even with the setting left on
         * from before.
         */
        internal fun engineSettings(context: Context, build: AppBuild, applicationId: String = BuildConfig.APPLICATION_ID): EngineSettings =
            KioskPrefs(context).run {
                val test = if (legacy(applicationId)) TestHold.dashboard(context) else null
                EngineSettings(engineHosts(), zoom, remoteDebugging(build.debug) && !legacy(applicationId), dashboard = test ?: url.ifEmpty { null }, quiet = PocketMode.keepsQuiet(context))
            }

        /**
         * What Vitro starts with: [engineSettings], with the dashboard the panel is set to, also while a test hold lasts.
         * The legacy GeckoView is held to the test's origin then (#198), but Vitro reads the hold itself
         * ([VitroEngine]'s `testDashboard`, as on the S1), and its dashboard is the Home Assistant the panel's token is
         * for: given the test's, it sent the panel's token to Clarity's fake.
         */
        internal fun vitroSettings(context: Context, build: AppBuild, applicationId: String = BuildConfig.APPLICATION_ID): EngineSettings =
            engineSettings(context, build, applicationId).copy(dashboard = KioskPrefs(context).url.ifEmpty { null })

        /**
         * What GeckoView starts with. As [engineSettings], except on the legacy build under Vitro ([vitro] gives the
         * engine, null without one): its engine holds pages to the dashboard's origin (#198), and Vitro's islands come
         * from the loopback island server, so that origin is the one more it is told ([EngineSettings.localOrigin]).
         * Home Assistant's own pages (sign-in, settings, history) still load from Home Assistant.
         */
        internal fun geckoSettings(
            context: Context, build: AppBuild, applicationId: String, vitro: () -> VitroEngine?,
        ): EngineSettings {
            val settings = engineSettings(context, build, applicationId)
            val v = if (legacy(applicationId)) vitro() else null
            return if (v != null) settings.copy(localOrigin = v.islandOrigin(context)) else settings
        }

        /**
         * GeckoView with the kiosk's helper extension: the same engine, extension and page API as the S1 app's. With
         * [vitro] on at process start, Vitro wraps it and draws Lovelace dashboards natively; off,
         * no [VitroEngine] is made and the app runs on GeckoView alone.
         */
        internal fun engine(build: AppBuild, applicationId: String = BuildConfig.APPLICATION_ID, vitro: Boolean = false): Engine {
            var wrapper: VitroEngine? = null
            DashboardCompatibility.planner = VitroCompatibility
            val gecko = GeckoEngine(
                settings = { context -> geckoSettings(context, build, applicationId) { wrapper } },
                extension = GeckoEngine.Extension("resource://android/assets/extension/", "helper@s1kiosk.edm.sh", nativeApp = "glassworks"),
                logTag = TAG,
                generatedBy = PRODUCT,
                space = { context ->
                    val prefs = KioskPrefs(context)
                    // A new home's login page has a temporary space until the home is saved.
                    val name = prefs.homes?.pageSpace ?: prefs.homeSpace
                    GeckoEngine.Space(name.ifEmpty { null }, prefs.homesFile.spacesGone, prefs.homesFile::spacesCleared)
                },
            )
            if (!vitro) return gecko
            // Its cameras play over WebRTC first, as HA's frontend does, then HLS and MJPEG.
            if (BuildConfig.TEST_BUILD.isNotBlank()) {
                MirrorCameraTrial.supported = mirrorTrialAllowed(BuildConfig.TEST_BUILD, DeviceFrame.of(DeviceFrame::systemProperty))
            }
            VitroWebRtc.register()
            return VitroEngine(
                fallback = gecko,
                settings = { context -> vitroSettings(context, build, applicationId) },
                tokenProvider = HaToken.panel,
            ).also { wrapper = it }
        }
    }
}

internal fun mirrorTrialAllowed(testBuild: String, frame: DeviceFrame?): Boolean =
    testBuild.isNotBlank() && frame === DeviceFrame.LULULEMON_MIRROR_1_1
