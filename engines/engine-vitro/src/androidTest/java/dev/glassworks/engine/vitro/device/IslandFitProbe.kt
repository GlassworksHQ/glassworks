/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.data.HaToken
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opens one URL in one engine, full screen, and holds it there so you can take a screenshot. Built for the panel-view
 * island investigation (docs/research/vitro-island-fit-probe.md), and useful for any "HA's page against Vitro's" look
 * on an emulator. Emulator only: it touches nothing but its own window. Skipped without `fitUrl`, so the device parity
 * run (which names its own test class) never runs it.
 *
 * Arguments (`am instrument -e …`):
 * - `fitUrl`: the page. A dashboard on a fake Home Assistant (tools/perf/fakeha.py with a home module of your own) for
 *   `vitro`, or any page for `web`.
 * - `fitEngine`: `web` (GeckoView alone: HA's frontend, signed in by the parity extension, or any page) or `vitro`
 *   (Vitro with GeckoView for its islands, as on a panel). Default `vitro`.
 * - `fitHold`: how many seconds the page stays up. Default 60.
 *
 *   adb shell am instrument -w -e fitUrl http://127.0.0.1:8097/<dashboard>/<view> -e fitEngine vitro -e fitHold 100 \
 *       -e class dev.glassworks.engine.vitro.device.IslandFitProbe \
 *       dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
 *
 * The probe writes no files. Take the screenshots yourself while it holds the page, e.g.
 * `adb exec-out screencap -p > shot.png` in the last 20 s of the hold, and keep them outside the repo.
 *
 * The default build (`./gradlew :engine-vitro:assembleDebugAndroidTest -PvitroDeviceAbi=<abi>`) gives Vitro the current
 * GeckoView, for Android 8 and up. For the legacy engine (GeckoView 144, Android 6–7, the lululemon Mirror's), change
 * two things locally and don't commit them:
 * 1. In engines/engine-vitro/build.gradle.kts, swap `androidTestImplementation(project(":engine-gecko"))` for
 *    `:engine-gecko-legacy`.
 * 2. Build with a copy of tools/legacy/api23-emulator.gradle whose `desugared` list is `[':engine-vitro']`, and with
 *    `-PlegacyAbi=<abi>`. Without desugaring, the island bridge fails on Android 6 (`java.util.Base64` is API 26).
 * On the API 23 emulator `adb reverse` didn't work, so reach the fake at `http://10.0.2.2:<port>`. With `vitro`, the
 * legacy lockdown is told the island server's origin, as the legacy app does (GenericApp.geckoSettings).
 */
class IslandFitProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class Host(private val origin: String) : PageHost {
        override fun onPageStart(url: String) {}
        override fun onPageStop(success: Boolean) {}
        override fun onFirstPaint() {}
        override fun onLocationChange(url: String?) {}
        override fun redirect(url: String): String? = null
        override fun onContentGone(killed: Boolean) {}
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
        override fun trusts(url: String): Boolean = url.startsWith(origin)
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {}
    }

    @Test
    fun hold() {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("fitUrl")
        assumeTrue("no fitUrl argument", url != null)
        url!!
        val engine = args.getString("fitEngine") ?: "vitro"
        val holdS = (args.getString("fitHold") ?: "60").toLong()
        val origin = Regex("^https?://[^/]+").find(url)!!.value
        val settings = EngineSettings(secureHosts = listOf("127.0.0.1"), zoom = 0f, remoteDebugging = false, dashboard = url)
        var vitroRef: VitroEngine? = null
        val gecko = GeckoEngine(
            // As the legacy app: the island server's origin is the one more the lockdown allows (GenericApp.geckoSettings).
            settings = { c -> vitroRef?.let { settings.copy(localOrigin = it.islandOrigin(c)) } ?: settings },
            extension = GeckoEngine.Extension("resource://android/assets/parity-extension/", "device-parity@glassworks.dev", nativeApp = "glassworks-parity"),
            logTag = "IslandFitProbe",
            generatedBy = "IslandFitProbe",
        )
        val impl = if (engine == "web") gecko else VitroEngine(
            fallback = gecko,
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok("device-parity")) },
            testDashboard = { null },
            logTag = "IslandFitProbe.Vitro",
        ).also { vitroRef = it }
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        val p = arrayOfNulls<Page>(1)
        instrumentation.runOnMainSync {
            activity.nightMode(true)
            p[0] = impl.open(activity, Host(origin), Color.BLACK).also {
                activity.root.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                it.load(url)
            }
        }
        Log.i("IslandFitProbe", "holding $engine $url for $holdS s")
        SystemClock.sleep(holdS * 1000)
        instrumentation.runOnMainSync { activity.root.removeAllViews(); p[0]?.close() }
        activity.finish()
    }
}
