/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Color
import android.net.Uri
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
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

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
 * The hold probe writes no files. Take the screenshots yourself while it holds the page, e.g.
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

    /** Real Gecko documents on the loopback server. No HA connection or external resources. */
    private fun withWindow(zoom: Float = 1f, test: (ParityActivity, VitroIslandServer, String, GeckoEngine, FrameLayout) -> Unit) {
        val server = VitroIslandServer(haBase = { null }, accessToken = { null })
        val origin = server.ensureStarted()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, ParityActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        val engine = GeckoEngine(
            settings = { EngineSettings(secureHosts = listOf("127.0.0.1"), zoom = zoom, remoteDebugging = false,
                dashboard = origin, localOrigin = origin) },
            extension = GeckoEngine.Extension("resource://android/assets/parity-extension/", "device-parity@glassworks.dev", nativeApp = "glassworks-parity"),
            logTag = "IslandFitProbe", generatedBy = "IslandFitProbe",
        )
        lateinit var port: FrameLayout
        try {
            instrumentation.runOnMainSync {
                port = FrameLayout(activity)
                activity.root.addView(port, 600, 400)
            }
            test(activity, server, origin, engine, port)
        } finally {
            instrumentation.runOnMainSync {
                (port.getChildAt(0) as? IslandCard)?.release()
                activity.root.removeAllViews()
                activity.finish()
            }
            server.stop()
        }
    }

    @Test fun iframeSurfaceWhileScrolledAway() = withWindow { activity, server, origin, engine, port ->
        val calls = LinkedBlockingQueue<Boolean>()
        val loaded = java.util.concurrent.CountDownLatch(1)
        val host = object : PageHost by Host(origin) {
            override fun onPageStop(success: Boolean) { if (success) loaded.countDown() }
        }
        lateinit var page: Page
        instrumentation.runOnMainSync {
            val ctx = VitroCardContext(
                context = activity, haBase = origin, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), false),
                resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, islandServer = server,
                openIslandPage = {
                    page = engine.open(activity, host, Color.TRANSPARENT)
                    object : Page by page {
                        override fun setActive(active: Boolean) {
                            page.setActive(active)
                            calls.add(active)
                        }
                    }
                },
            )
            val config = JSONObject().put("type", "iframe").put("url", "about:blank")
            port.addView(IframeCardView(ctx, LovelaceParser.parseCard(config)))
        }
        check(loaded.await(20, TimeUnit.SECONDS)) { "Iframe did not finish loading" }
        instrumentation.runOnMainSync { port.scrollTo(0, 1200) }
        check(calls.poll(5, TimeUnit.SECONDS) == false) { "No scroll pause" }
        // Removing just GeckoView loses its surface. The card stays attached and out of range.
        lateinit var frame: FrameLayout
        instrumentation.runOnMainSync {
            frame = page.view.parent as FrameLayout
            frame.removeView(page.view)
        }
        instrumentation.waitForIdleSync()
        calls.clear()
        instrumentation.runOnMainSync { frame.addView(page.view) }
        check(calls.poll(5, TimeUnit.SECONDS) == false) { "No re-pause on the new surface" }
        instrumentation.runOnMainSync { port.scrollTo(0, 0) }
        check(calls.poll(5, TimeUnit.SECONDS) == true) { "No resume on return" }
    }

    @Test fun scrollAwayAndBack() = withWindow { activity, server, origin, engine, port ->
        val script = """
            customElements.define('scroll-probe', class extends HTMLElement {
              setConfig() {
                this.style.cssText = 'display:block;height:100px';
                document.addEventListener('visibilitychange', () => this.report());
              }
              set hass(hass) {
                this.current = hass;
                this.state = hass.states['light.probe']?.state;
                this.style.background = this.state === 'on' ? 'lime' : 'red';
                this.report();
              }
              report() {
                this.current?.sendWS({type:'probe', value:document.visibilityState + '-' + this.state});
              }
            });
        """.trimIndent()
        val events = LinkedBlockingQueue<String>()
        fun expect(value: String) {
            val until = SystemClock.elapsedRealtime() + 20000
            while (true) {
                val event = events.poll(until - SystemClock.elapsedRealtime(), TimeUnit.MILLISECONDS)
                    ?: error("No $value from the island")
                Log.i("IslandFitProbe", event)
                if (event == value) return
            }
        }
        val store = EntityStore()
        lateinit var page: Page
        instrumentation.runOnMainSync {
            store.putLocal(EntityState("light.probe", "off", emptyMap()))
            val ctx = VitroCardContext(
                context = activity, haBase = origin, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), false),
                resources = listOf(LovelaceResource("data:text/javascript," + Uri.encode(script), "module")),
                accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, islandServer = server,
                openIslandPage = { engine.open(activity, Host(origin), Color.TRANSPARENT).also { page = it } },
                callWs = { msg, reply ->
                    if (msg.optString("type") == "probe") events.add(msg.getString("value"))
                    reply(true, null, null)
                },
            )
            val config = JSONObject().put("type", "custom:scroll-probe").put("entity", "light.probe")
            port.addView(WebIslandCardView(ctx, LovelaceParser.parseCard(config)))
        }
        expect("visible-off")
        instrumentation.runOnMainSync { port.scrollTo(0, 1200) }
        expect("hidden-off")
        instrumentation.runOnMainSync { store.putLocal(EntityState("light.probe", "on", emptyMap())) }
        expect("hidden-on")
        instrumentation.runOnMainSync { port.scrollTo(0, 0) }
        expect("visible-on")
        // Check the actual compositor output as well as the DOM, allowing a frame to reach GeckoView.
        val until = SystemClock.elapsedRealtime() + 5000
        val pixels = LinkedBlockingQueue<Int>()
        do {
            instrumentation.runOnMainSync {
                page.capture { bitmap ->
                    pixels.add(bitmap?.getPixel(bitmap.width / 2, bitmap.height / 2) ?: Color.TRANSPARENT)
                    bitmap?.recycle()
                }
            }
            if (pixels.poll(1, TimeUnit.SECONDS) == Color.GREEN) return@withWindow
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < until)
        error("The resumed island did not paint the new state")
    }

    @Test fun growsWhilePausedInASwipeCard() = growsWhilePaused("swipe")

    @Test fun growsWhileGone() = growsWhilePaused("gone")

    @Test fun growsBeforeItsFirstShow() = growsWhilePaused("never shown")

    @Test fun growsWhileScrolledAway() = growsWhilePaused("scrolled")

    @Test fun growsBeforeItsFirstScrollIn() = growsWhilePaused("never near")

    /**
     * A web card that grows while it's paused, then comes into view: is the part it gained painted (#4288)? [how] it's
     * hidden: the second of a swipe-card, GONE (a condition, a closed pop-up, a hidden view), GONE from the start,
     * scrolled away, or below the window from the start.
     */
    private fun growsWhilePaused(how: String) = withWindow(zoom = 0f) { activity, server, origin, engine, port ->
        val script = """
            customElements.define('grow-probe', class extends HTMLElement {
              setConfig() { this.style.display = 'block'; }
              set hass(hass) {
                const on = hass.states['light.probe']?.state === 'on';
                this.style.height = on ? '500px' : '160px';
                this.style.background = 'lime';
              }
            });
        """.trimIndent()
        val store = EntityStore()
        val islands = ArrayList<WebIslandCardView>()
        lateinit var box: FrameLayout
        instrumentation.runOnMainSync {
            store.putLocal(EntityState("light.probe", "off", emptyMap()))
            val ctx = VitroCardContext(
                context = activity, haBase = origin, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), false),
                resources = listOf(LovelaceResource("data:text/javascript," + Uri.encode(script), "module")),
                accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, islandServer = server,
                openIslandPage = { engine.open(activity, Host(origin), Color.TRANSPARENT) },
            )
            val card = JSONObject().put("type", "custom:grow-probe").put("entity", "light.probe")
            port.layoutParams = port.layoutParams.apply { height = 900 }
            box = FrameLayout(activity)
            if (how == "swipe") {
                val config = JSONObject().put("type", "custom:swipe-card").put("cards", org.json.JSONArray().put(card).put(card))
                box.addView(SwipeCardView(ctx, LovelaceParser.parseCard(config)) { WebIslandCardView(ctx, it).also(islands::add) })
            } else {
                box.addView(WebIslandCardView(ctx, LovelaceParser.parseCard(card)).also(islands::add),
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
                        .apply { if (how == "never near") topMargin = 3000 })
            }
            port.addView(box, FrameLayout.LayoutParams.MATCH_PARENT, if (how == "never near") 4000 else FrameLayout.LayoutParams.MATCH_PARENT)
        }
        fun show(shown: Boolean) = instrumentation.runOnMainSync {
            box.visibility = if (shown) android.view.View.VISIBLE else android.view.View.GONE
            islands.forEach { it.setShown(shown) }
        }
        if (how == "never shown") show(false)
        SystemClock.sleep(8000)
        when (how) {
            "gone" -> show(false)
            "scrolled" -> instrumentation.runOnMainSync { port.scrollTo(0, 3000) }
        }
        SystemClock.sleep(1000)
        instrumentation.runOnMainSync { store.putLocal(EntityState("light.probe", "on", emptyMap())) }
        SystemClock.sleep(4000)
        when (how) {
            "swipe" -> {
                val at = IntArray(2).also { a -> instrumentation.runOnMainSync { port.getLocationOnScreen(a) } }
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, x: Float) = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at[0] + x, at[1] + 100f, 0)
                    .let { instrumentation.sendPointerSync(it); it.recycle() }
                send(android.view.MotionEvent.ACTION_DOWN, 550f)
                for (x in 500 downTo 100 step 50) send(android.view.MotionEvent.ACTION_MOVE, x.toFloat())
                send(android.view.MotionEvent.ACTION_UP, 100f)
            }
            "scrolled" -> instrumentation.runOnMainSync { port.scrollTo(0, 0) }
            "never near" -> instrumentation.runOnMainSync { port.scrollTo(0, 3000) }
            else -> show(true)
        }
        SystemClock.sleep(3000)
        val island = islands.last()
        val at = IntArray(2)
        instrumentation.runOnMainSync { island.getLocationOnScreen(at) }
        val dp = activity.resources.displayMetrics.density
        check(island.height == (500 * dp).toInt()) { "$how: the card is ${island.height} px high" }
        // The screen itself: a capture of the page would have the browser draw it anew.
        val screen = instrumentation.uiAutomation.takeScreenshot()
        val x = at[0] + island.width / 2
        val colors = listOf(100, 300, 480).map { Integer.toHexString(screen.getPixel(x, at[1] + (it * dp).toInt())) }
        screen.recycle()
        Log.i("IslandFitProbe", "$how: $colors")
        check(colors.all { it == "ff00ff00" }) { "$how: at 100, 300 and 480 px it shows $colors" }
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
