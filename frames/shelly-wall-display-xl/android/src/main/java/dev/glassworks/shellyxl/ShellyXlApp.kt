package dev.glassworks.shellyxl

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.VitroSentinel
import dev.glassworks.auth.HaAuth
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.webrtc.VitroWebRtc
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.shelly_xl.BuildConfig
import dev.glassworks.shelly_xl.R
import dev.glassworks.shellyxl.frame.ShellyXlFrame
import dev.glassworks.update.ReleaseLine

/** Glassworks for the Shelly Wall Display XL: the core on the XL's frame, as its own app. */
class ShellyXlApp : Application(), GlassworksApp {

    /** This APK's build, from its BuildConfig, under its own name and with the mark in its notification. */
    val build = AppBuild(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG, BuildConfig.TEST_BUILD, product = PRODUCT,
        notificationIcon = R.drawable.ic_notification)

    override val glassworks: GlassworksRuntime by lazy {
        val frame = frame(this, Build.DEVICE)
        Log.i(TAG, "Frame: ${frame.board} (${frame.hardware.manufacturer} ${frame.hardware.model})")
        // Vitro is read once, here: the engine is chosen for the whole process, so a change waits for a restart. While
        // it's on, VitroSentinel turns it off for the next start if it keeps crashing the app just after it starts.
        runtime(frame, build, vitro = VitroSentinel.vitroAtStart(this))
    }

    companion object {
        const val PRODUCT = "Glassworks"
        const val TAG = "Glassworks"

        /**
         * The XL's releases: `shelly-wall-display-xl-v1.2.3`, `glassworks-shelly-wall-display-xl-<abi>-1.2.3.apk`. Its own
         * line, so it is never offered another app's APK.
         */
        val RELEASES = ReleaseLine("glassworks-shelly-wall-display-xl", "shelly-wall-display-xl-", plainTags = false) { abi ->
            "glassworks-shelly-wall-display-xl-${abi.id}"
        }

        /**
         * The XL's frame on the XL ([ShellyXlFrame.DEVICE], `Build.DEVICE`), else [GenericAndroid] with Android's own
         * sensors: on any other device the relay pane can't run, and nothing reads the XL's nodes.
         */
        fun frame(app: Application, device: String): Frame =
            ShellyXlFrame.orElse(device, app) { GenericAndroid(app, presence = ProximityPresence("Glassworks.Screen"), light = AmbientLight("Glassworks.Screen")) }

        /**
         * The runtime on [frame]: GeckoView with the kiosk's extension, and this app's panes ([ShellyXlParts]). [vitro]:
         * Settings → Labs had Vitro on when the process started ([engine]).
         */
        internal fun runtime(frame: Frame, build: AppBuild, vitro: Boolean = false): GlassworksRuntime =
            GlassworksRuntime(frame, build, engine(build, vitro), ShellyXlParts(), releases = RELEASES)

        /** What the engine starts with, from the settings, read once at the first open: as the generic app's. */
        internal fun engineSettings(context: Context, build: AppBuild): EngineSettings =
            KioskPrefs(context).run { EngineSettings(secureHosts(), zoom, remoteDebugging(build.debug), dashboard = url.ifEmpty { null }) }

        /**
         * GeckoView with the kiosk's helper extension: the same engine, extension and page API as the other apps'. With
         * [vitro] on (Settings → Labs, at process start), Vitro wraps it and draws Lovelace dashboards natively, as in the
         * S1 and generic apps; off, no [VitroEngine] is made and the app runs on GeckoView alone.
         */
        internal fun engine(build: AppBuild, vitro: Boolean = false): Engine {
            val gecko = GeckoEngine(
                settings = { context -> engineSettings(context, build) },
                extension = GeckoEngine.Extension("resource://android/assets/extension/", "helper@s1kiosk.edm.sh", nativeApp = "glassworks"),
                logTag = TAG,
                generatedBy = PRODUCT,
            )
            if (!vitro) return gecko
            // Its cameras play over WebRTC first, as HA's frontend does, then HLS and MJPEG.
            VitroWebRtc.register()
            return VitroEngine(
                fallback = gecko,
                settings = { context -> engineSettings(context, build) },
                tokenProvider = { force, done ->
                    HaAuth.accessToken(force) { a -> done((a as? HaAuth.Access.Ok)?.accessToken) }
                },
            )
        }
    }
}
