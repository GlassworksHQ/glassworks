/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.ui.HoldsStill
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Vitro's device parity run (tools/vitro-parity/device.mjs drives it): each batch of corpus cards drawn on this
 * emulator by HA's frontend in GeckoView (the web engine panels run) and by Vitro, one screenshot each, with what
 * each side shows (card slots and the texts as shown, ellipsis included). DeviceParityReportTest compares them on the
 * computer afterwards.
 *
 * The driver serves the plan on `control` (an instrumentation argument, reached through `adb reverse`): `GET /next`
 * hands out the next batch until `{done: true}`, `POST /begin` asks it to point the fake Home Assistant at the batch's
 * merged fixture (and to set this emulator's clock to the fake's instant) before each engine draws, `POST /transition`
 * has the fake push a transition screen's change once its cards drew their states before, `POST /png` takes each
 * engine's screenshot (raw bytes) and `POST /result` its dump. A batch that crashes this process or times out is
 * the driver's to split and retry, so one card's crash fails that card alone.
 *
 * Without the `control` argument (a plain connectedAndroidTest run) the test is skipped.
 */
class DeviceParityRun {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Where Vitro's cards' clock stands still for the capture (the fake's instant, ms), or null: the system's. */
    @Volatile private var heldNow: Long? = null

    private fun <T> onMain(block: () -> T): T {
        val out = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { out.set(runCatching(block)) }
        return out.get().getOrThrow()
    }

    private fun http(method: String, url: String, body: ByteArray? = null, type: String = "application/json"): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10_000
        c.readTimeout = 120_000
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", type)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        if (code !in 200..299) throw IllegalStateException("$method $url: HTTP $code $text")
        return text
    }

    /** A page host that grants nothing: the run reads the pages through the control server, not their ports. */
    private class Host : PageHost {
        @Volatile var painted = false
        /** The page says it has loaded: Vitro's once its view is built (GeckoView's says only the document has). */
        @Volatile var loaded = false
        override fun onPageStart(url: String) {}
        override fun onPageStop(success: Boolean) { if (success) loaded = true }
        override fun onFirstPaint() { painted = true }
        override fun onLocationChange(url: String?) {}
        override fun redirect(url: String): String? = null
        override fun onContentGone(killed: Boolean) { Log.w(TAG, "content process gone (killed=$killed)") }
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
        override fun trusts(url: String): Boolean = false
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {}
    }

    @Test
    fun drawBatches() {
        val args = InstrumentationRegistry.getArguments()
        val control = args.getString("control")
        assumeTrue("no control argument: tools/vitro-parity/device.mjs runs this test", control != null)
        control!!
        // The heap this process got (an emulator's can be far below a panel's), for the run's log.
        val rt = Runtime.getRuntime()
        val am = instrumentation.targetContext.getSystemService(android.app.ActivityManager::class.java)
        Log.i(TAG, "heap: max ${rt.maxMemory() / 1048576} MB, memoryClass ${am?.memoryClass} MB, largeMemoryClass ${am?.largeMemoryClass} MB")
        val plan = JSONObject(http("GET", "$control/plan"))
        val origin = plan.getString("origin")

        val settings = EngineSettings(secureHosts = listOf("127.0.0.1"), zoom = 0f, remoteDebugging = false, dashboard = "$origin/${plan.getString("dashboard")}")
        val gecko = GeckoEngine(
            settings = { settings },
            extension = GeckoEngine.Extension("resource://android/assets/parity-extension/", "device-parity@glassworks.dev", nativeApp = "glassworks-parity"),
            logTag = TAG,
            generatedBy = "Vitro's device parity run",
        )
        val vitro = VitroEngine(
            fallback = gecko,
            settings = { settings },
            enabled = { true },
            // The fake accepts any token.
            tokenProvider = { _, done -> done("device-parity") },
            testDashboard = { null },
            logTag = "$TAG.Vitro",
            // The clock Vitro's cards read: held at the fake's instant for each capture (heldNow), as the capture's
            // probes hold Date.now() on HA's page (lib/devicepage.mjs); the system's until then.
            now = { heldNow ?: System.currentTimeMillis() },
        )

        val intent = Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as ParityActivity
        try {
            while (true) {
                val batch = JSONObject(http("GET", "$control/next"))
                if (batch.optBoolean("done")) break
                // The web side first: an empty Vitro screen is ready at once when the web's was empty too.
                val webSlots = runOne(control, activity, batch, "web", gecko, otherSlots = null)
                runOne(control, activity, batch, "vitro", vitro, otherSlots = webSlots)
            }
        } finally {
            onMain { activity.root.removeAllViews() }
            activity.finish()
        }
    }

    /** One engine's screen of [batch], posted to the control server; its slot count when it was ready, else null. */
    private fun runOne(control: String, activity: ParityActivity, batch: JSONObject, engine: String, impl: Engine, otherSlots: Int?): Int? {
        val id = batch.getString("id")
        val dark = batch.optBoolean("dark", true)
        val timeoutMs = batch.optLong("timeoutMs", 60_000)
        val expect = batch.optInt("expect", -1)
        heldNow = null
        http("POST", "$control/begin", JSONObject().put("batch", id).put("engine", engine).toString().toByteArray())
        val t0 = SystemClock.elapsedRealtime()
        val host = Host()
        val page: Page = onMain {
            activity.root.removeAllViews()
            activity.nightMode(dark)
            impl.open(activity, host, if (dark) Color.BLACK else Color.WHITE).also {
                activity.root.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
        }
        // Whatever happens below (a probe, a capture or the upload fails), the page goes: closed, not just taken off the
        // screen, since a hidden GeckoView page keeps running (its probe loop included) and a Vitro page keeps its
        // socket. The next screen starts with only its own page alive.
        try {
            // The web page also gets the screen's profile language (gw_lang): the parity extension starts HA's page in it, as
            // HA's own storage does after its first load in that language (content.js).
            val lang = batch.optString("lang").takeIf { batch.has("lang") && !batch.isNull("lang") && it.isNotEmpty() }
            val url = batch.getString("url") + if (engine != "web") "" else
                (if ('?' in batch.getString("url")) "&" else "?") + "gw_dark=${if (dark) 1 else 0}&gw_control=" + java.net.URLEncoder.encode(control, "UTF-8") +
                    (lang?.let { "&gw_lang=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
            onMain { page.load(url) }
            val density = activity.resources.displayMetrics.density
            // The fake's instant, ms, once a capture pinned the clock (POST /clock answers it).
            var captureNow: Long? = null
            fun pinClock() {
                runCatching { JSONObject(http("POST", "$control/clock", ByteArray(0))).optLong("now") }.getOrNull()?.takeIf { it > 0 }?.let { captureNow = it }
            }

            fun dump(freeze: Boolean): JSONObject? = when (engine) {
                "web" -> webProbe(control, freeze)?.also { d ->
                    // Web rects are CSS px in the page: on screen, they sit where the page's view does.
                    val at = onMain { IntArray(2).also { page.view.getLocationOnScreen(it) } }
                    d.put("viewX", at[0]).put("viewY", at[1])
                }
                // A capture's dump first holds Vitro's own endless animations still, as the web probe's freeze cancels
                // the ones on HA's page (HoldsStill): a marquee caught at another point of its loop each time never settles.
                // So is the clock its cards read: held at the fake's instant, where the probe holds HA's Date.now().
                else -> {
                    if (freeze) captureNow?.let { heldNow = it }
                    onMain { if (freeze) holdStill(page.view); VitroDump.dump(page.view, density) }
                }
            }
            // Vitro's screenshot is the frame its window last handed to the screen, and its dump the views' layout now.
            // When the render thread lags (CI's emulator, islands loading), a layout can change and the screen keep
            // the frame before it: two equal screenshots and two equal dumps then agree with each other but not with
            // one another (CI: every card under the islands 930 px off its crop, drawn at their placeholder height).
            // So each Vitro screenshot waits for a frame drawn after the dump before it. The web's page draws in
            // Gecko's own compositor, which the probe's readiness covers.
            fun fresh(): Boolean = engine != "vitro" || awaitFrame(page.view)

            var last: JSONObject? = null
            var lastFlags: List<Int>? = null
            var flagsSince = 0L
            var ready = false
            var loaded = false
            // Where this side's budget starts: the screen's opening, or, on a transition screen, the change.
            var since = t0
            // Wait for the cards (ScreenReadiness): as many slots as the batch's cases draw (expect), whatever there is after
            // 15 s, and no slots only once the page has loaded. Not ready means the page never answered or never loaded.
            fun awaitReady(expect: Int, otherSlots: Int?): Boolean {
                lastFlags = null
                while (SystemClock.elapsedRealtime() - since < timeoutMs) {
                    SystemClock.sleep(500)
                    val d = dump(freeze = false) ?: continue
                    last = d
                    val n = d.optJSONArray("slots")?.length() ?: 0
                    val waited = SystemClock.elapsedRealtime() - since
                    // Loaded: on the web, HA has drawn its view (the probe's `loaded`); in Vitro, the page said so.
                    loaded = if (engine == "web") d.optBoolean("loaded") else host.loaded
                    // HA's page draws the batch's color scheme first: it can start in the one the storage held for the
                    // screen before, until the extension's settheme lands (null: HA isn't up yet, or an older probe).
                    if (engine == "web" && d.has("dark") && !d.isNull("dark") && d.optBoolean("dark") != dark) continue
                    // HA's page still loading its icons' chunks or with a Lit update queued: it can hold still between two
                    // screenshots meanwhile, so it isn't ready (up to the budget; then whatever there is, as before).
                    // Nor while a card's card-mod styles haven't landed (cardModPending): until then the card stands in its
                    // plain look, a pinned one in the flow, and can hold still meanwhile.
                    // Nor while HA's number formatters disagree with its own locale (formatsPending): HA builds them again
                    // whenever its locale changes, and a page can still hold the ones for the locale before.
                    // Nor while a media control card's measure isn't the card it draws (mediaPending): one measured while
                    // its section was laid out draws every width "very narrow" until the extension attaches it again.
                    // Nor while a masonry view's cards aren't in the columns their settled sizes give (masonryPending): a
                    // card's size can depend on when HA asks (one past 500 ms counts as 1; a card in a container answers
                    // without a state object on HA's first pass), and whether HA asks again is a race; the probe has HA lay
                    // the view out again (lib/devicepage.mjs, masonrySettle).
                    // A count that has held for 3 s is what the page keeps (a card's code the fake doesn't serve stays undefined).
                    val flags = listOf("iconsPending", "updating", "undefinedElements", "chartsPending", "cardModPending", "formatsPending", "mediaPending", "masonryPending").map { d.optInt(it) }
                    if (flags != lastFlags) { lastFlags = flags; flagsSince = SystemClock.elapsedRealtime() }
                    if (engine == "web" && waited < timeoutMs / 2 && flags.any { it > 0 } && SystemClock.elapsedRealtime() - flagsSince < 3_000) continue
                    // And it gets [WEB_SETTLE_MS] in any case: what a page loads after its cards are in (a forecast, a
                    // history) has no flag to wait on.
                    if (engine == "web" && waited < WEB_SETTLE_MS) continue
                    if (ScreenReadiness.ready(n, expect, waited, loaded, otherSlots)) return true
                    // Vitro's compat rule sent the view to HA's frontend (its fallback): no Vitro view will come. Said at once,
                    // for the driver to find the card that does it, rather than after the whole budget.
                    if (engine == "vitro" && !d.optBoolean("native", true) && waited > 8_000) return false
                }
                return false
            }
            if (!batch.optBoolean("transition")) {
                ready = awaitReady(expect, otherSlots)
            } else if (awaitReady(batch.optInt("expectBefore", expect), otherSlots = null)) {
                // A transition screen (tools/vitro-parity/README.md, Transitions): its cards drew the states before.
                // Once they hold still, the fake HA pushes the change as HA's subscription does, and the page draws
                // again: the capture below is of the cards after their change, as HA's own capture is.
                SystemClock.sleep(TRANSITION_HOLD_MS)
                http("POST", "$control/transition", ByteArray(0))
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(expect, otherSlots)
            }
            // Vitro's page is ready before its islands are: each island is a web page of its own that loads its card's
            // code and draws after Vitro has laid the card out, and a blank island is as stable as a drawn one. So until
            // every island slot shows more than a flat fill, or [ISLAND_WAIT_MS] (an island that draws nothing).
            if (ready && engine == "vitro") last?.let { waitForIslands(it, density) }
            // Then until the screen holds still: two screenshots in a row the same (three, a second apart, on the web),
            // and the cards where they were. Each screenshot is taken between two dumps of where the cards are, and counts
            // only when both agree: an island above that grows after its page draws moves every card below it, and CI
            // once paired a screenshot with a dump of the layout after it (every card 23 px off its crop).
            var prev: Bitmap? = null
            var older: Bitmap? = null
            var stable = false
            var shot: Bitmap? = null
            var pairDump: JSONObject? = null
            var prevRects: List<Int>? = null
            // Whether the screenshot kept as the capture was drawn after a dump that agrees with the one after it, so
            // each card's crop is where its dump says. A Vitro window that stops handing frames to the screen (CI: an
            // island grew, and no frame came for 16 rounds) leaves the screen on a layout the dumps no longer describe.
            var prevFramed = false
            var framed = false
            if (ready) {
                // The clock back to the fake's instant just before the capture: each side then shows the same minute (a
                // clock card, "3 minutes ago", a graph's last hour), whatever its page took to settle. The pages redraw
                // their time within a second.
                pinClock()
                SystemClock.sleep(1500)
                val need = if (engine == "web") 2 else 1
                val gap = if (engine == "web") 1000L else 400L
                var same = 0
                // Frames that never came, in a row: a Vitro window that stops handing frames to the screen won't start
                // again within the 16 rounds (CI, #1199), so [NO_FRAME_ROUNDS] misses end the wait early and the batch
                // goes to the unframed path below (its split then finds the card), instead of costing every round's wait.
                var missed = 0
                for (i in 0 until 16) {
                    if (SystemClock.elapsedRealtime() - since > timeoutMs) break
                    val before = dump(freeze = true)
                    val drawn = fresh()
                    if (engine == "vitro") missed = if (drawn) 0 else missed + 1
                    val s = screenshot()
                    val after = dump(freeze = true)
                    val rects = after?.let { rectKey(it) }
                    val consistent = drawn && before != null && rects != null && rectKey(before) == rects
                    if (prev != null && consistent && rects == prevRects && s.sameAs(prev)) {
                        if (++same >= need) { stable = true; shot = s; pairDump = after; framed = true; break }
                        s.recycle()
                        SystemClock.sleep(gap)
                        continue
                    }
                    same = 0
                    older?.recycle()
                    older = prev
                    prev = s
                    // The latest screenshot goes with the dump right after it, so a screen that never settles is
                    // still a capture of one moment (its moving cards are flagged below).
                    pairDump = after ?: pairDump
                    prevFramed = consistent && after != null
                    prevRects = if (consistent) rects else null
                    if (missed >= NO_FRAME_ROUNDS) break
                    SystemClock.sleep(gap)
                }
                if (!stable) framed = prevFramed
            }
            // The clock pinned once more, and the capture taken again right after it, on both sides: a screen that took
            // long to hold still (or never did: 16 rounds) was otherwise captured half a minute after the pin, and a
            // clock or a relative time had turned a minute on one side only (CI: "08" against "09", "36 minutes ago"
            // against "35"). Both pages redraw their times within a second. Kept only if the layout is the one the
            // capture above was paired with.
            var repinned: Bitmap? = null
            if (ready && pairDump != null) {
                pinClock()
                SystemClock.sleep(1500)
                // A Vitro capture no frame ever followed: a layout pass asked of the whole window, and a longer wait for
                // the frame it draws, before the capture is taken again on whatever layout there is then.
                val unframed = engine == "vitro" && !framed
                if (unframed) onMain { page.view.rootView.requestLayout(); page.view.rootView.invalidate() }
                val before = dump(freeze = true)
                val drawn = if (unframed) awaitFrame(page.view, UNFRAMED_WAIT_MS) else fresh()
                val s = screenshot()
                val after = dump(freeze = true)
                val rects = after?.let { rectKey(it) }
                val consistent = drawn && before != null && rects != null && rectKey(before) == rects
                if (consistent && (unframed || rects == rectKey(pairDump!!))) {
                    repinned = s; pairDump = after; framed = true
                } else s.recycle()
                if (unframed) Log.w(TAG, "$id: no frame came after Vitro's layout; ${if (framed) "a forced layout pass drew one" else "not even after a forced layout pass"}")
            }
            val finalDump = (if (ready) pairDump ?: dump(freeze = true) else last) ?: JSONObject().put("slots", org.json.JSONArray()).put("texts", org.json.JSONArray())
            var cap: Bitmap = repinned ?: shot ?: prev ?: screenshot()
            val slotRects = screenSlots(finalDump, engine, dpr = finalDump.optDouble("dpr", density.toDouble()))
            // A capture of one flat fill in the color the page was opened with (pure black, or white for a light
            // screen: a surface not composited yet, as CI caught once) while the page holds cards is no capture: taken
            // again for up to 10 s, and said so if it stays blank. One flat fill of HA's own background is a drawn page
            // whose cards draw nothing (a Mushroom card with no entity), on both sides alike.
            fun blankOf(b: Bitmap) = slotRects.isNotEmpty() && b.getPixel(0, 0).let { it == Color.BLACK || it == Color.WHITE } &&
                flat(b, 0, 0, b.width, b.height)
            var blank = blankOf(cap)
            val tb = SystemClock.elapsedRealtime()
            while (blank && SystemClock.elapsedRealtime() - tb < 10_000) {
                SystemClock.sleep(1000)
                if (cap !== prev) cap.recycle()
                cap = screenshot()
                blank = blankOf(cap)
            }
            // Cards still changing between the last two screenshots (an animation, an island still drawing), and islands
            // still one flat fill: the report doesn't judge them (DeviceParityReportTest), as their capture is a moment.
            val moving = if (stable || older == null || prev == null) emptyList()
                else slotRects.indices.filter { k -> val r = slotRects[k]; differs(older, prev, r[0], r[1], r[2], r[3]) }
            // Where in each moving card the last two screenshots differ, for whoever looks for what never held still.
            for (k in moving) {
                val r = slotRects[k]
                changedArea(older!!, prev!!, r[0], r[1], r[2], r[3])?.let { a ->
                    Log.i(TAG, "$id $engine: slot $k moved within (${a[0] - r[0]}, ${a[1] - r[1]})–(${a[2] - r[0]}, ${a[3] - r[1]}) px of its ${r[2]}×${r[3]}")
                }
            }
            val undrawn = if (engine != "vitro") emptyList() else slotRects.indices.filter { k ->
                val r = slotRects[k]; val inset = (8 * density).toInt()
                finalDump.optJSONArray("slots")?.optJSONObject(k)?.optBoolean("island") == true &&
                    flat(cap, r[0] + inset, r[1] + inset, r[2] - 2 * inset, r[3] - 2 * inset)
            }
            older?.recycle()
            if (prev != null && prev !== cap) prev.recycle()
            if (shot != null && shot !== cap) shot.recycle()
            // The screenshot goes up as its own raw bytes: inside the result's JSON as base64 it took the PNG's size four
            // times over in strings, which outgrew a 48 MB app heap on a canvas this tall.
            val png = ByteArrayOutputStream().also { cap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            http("POST", "$control/png?batch=${java.net.URLEncoder.encode(id, "UTF-8")}&engine=$engine", png, "image/png")
            val result = JSONObject()
                .put("batch", id).put("engine", engine).put("ready", ready).put("loaded", loaded).put("stable", stable)
                .put("ms", SystemClock.elapsedRealtime() - t0)
                .put("screen", JSONObject().put("w", cap.width).put("h", cap.height).put("density", density.toDouble()))
                .put("dump", finalDump)
                .put("blank", blank).put("moving", org.json.JSONArray(moving)).put("undrawnIslands", org.json.JSONArray(undrawn))
                .put("framed", !ready || framed || engine != "vitro")
            http("POST", "$control/result", result.toString().toByteArray())
            return if (ready) finalDump.optJSONArray("slots")?.length() ?: 0 else null
        } finally {
            onMain {
                activity.root.removeAllViews()
                page.close()
            }
        }
    }

    /** Each slot of [dump] as a screen rect, px: Vitro's dump is in screen px, the web probe's in CSS px in the page. */
    private fun screenSlots(dump: JSONObject, engine: String, dpr: Double): List<IntArray> {
        val a = dump.optJSONArray("slots") ?: return emptyList()
        val vx = dump.optInt("viewX", 0); val vy = dump.optInt("viewY", 0)
        return (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            if (engine == "web") intArrayOf((o.getDouble("x") * dpr).toInt() + vx, (o.getDouble("y") * dpr).toInt() + vy, (o.getDouble("w") * dpr).toInt(), (o.getDouble("h") * dpr).toInt())
            else intArrayOf(o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h"))
        }
    }

    /** Where [dump]'s cards are, as one list to compare: each slot's x, y, w and h, rounded. */
    private fun rectKey(dump: JSONObject): List<Int> {
        val a = dump.optJSONArray("slots") ?: return emptyList()
        return (0 until a.length()).flatMap { i -> val o = a.getJSONObject(i); listOf("x", "y", "w", "h").map { Math.round(o.optDouble(it)).toInt() } }
    }

    /** Whether a rect differs between two screenshots of the same size (every third pixel). */
    /**
     * Waits until [view]'s window has handed the screen a frame drawn after this call (API 29+: a frame commit), up
     * to [FRAME_WAIT_MS]; false if none came, which a capture takes as not settled.
     */
    private fun awaitFrame(view: android.view.View, waitMs: Long = FRAME_WAIT_MS): Boolean {
        if (Build.VERSION.SDK_INT < 29) { SystemClock.sleep(200); return true }
        val done = CountDownLatch(1)
        // Whether the window drew at all meanwhile: none at all is a window whose surface Android dropped (#1318).
        val draws = java.util.concurrent.atomic.AtomicInteger()
        val onDraw = android.view.ViewTreeObserver.OnDrawListener { draws.incrementAndGet() }
        onMain {
            view.viewTreeObserver.addOnDrawListener(onDraw)
            view.viewTreeObserver.registerFrameCommitCallback { done.countDown() }
            view.invalidate()
        }
        val ok = done.await(waitMs, TimeUnit.MILLISECONDS)
        onMain {
            view.viewTreeObserver.removeOnDrawListener(onDraw)
            if (!ok) Log.w(TAG, "no frame in $waitMs ms: the window drew ${draws.get()} times meanwhile, display state ${view.display?.state}")
        }
        // The frame is with SurfaceFlinger: one more vsync and it's on the screen a screenshot reads.
        if (ok) SystemClock.sleep(100)
        return ok
    }

    private fun differs(a: Bitmap, b: Bitmap, x: Int, y: Int, w: Int, h: Int): Boolean {
        if (a.width != b.width || a.height != b.height) return true
        val x0 = x.coerceIn(0, a.width - 1); val y0 = y.coerceIn(0, a.height - 1)
        val x1 = (x + w).coerceIn(x0 + 1, a.width); val y1 = (y + h).coerceIn(y0 + 1, a.height)
        for (yy in y0 until y1 step 3) for (xx in x0 until x1 step 3) if (a.getPixel(xx, yy) != b.getPixel(xx, yy)) return true
        return false
    }

    /** The bounds (screen px: left, top, right, bottom) of the pixels that differ between [a] and [b] inside a rect, or null. */
    private fun changedArea(a: Bitmap, b: Bitmap, x: Int, y: Int, w: Int, h: Int): IntArray? {
        if (a.width != b.width || a.height != b.height) return null
        val x0 = x.coerceIn(0, a.width - 1); val y0 = y.coerceIn(0, a.height - 1)
        val x1 = (x + w).coerceIn(x0 + 1, a.width); val y1 = (y + h).coerceIn(y0 + 1, a.height)
        var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = -1; var bt = -1
        for (yy in y0 until y1) for (xx in x0 until x1) if (a.getPixel(xx, yy) != b.getPixel(xx, yy)) {
            l = minOf(l, xx); t = minOf(t, yy); r = maxOf(r, xx + 1); bt = maxOf(bt, yy + 1)
        }
        return if (r < 0) null else intArrayOf(l, t, r, bt)
    }

    /** Waits until every island slot of [dump] (screen px) shows more than a flat fill, up to [ISLAND_WAIT_MS]. */
    private fun waitForIslands(dump: JSONObject, density: Float) {
        val slots = dump.optJSONArray("slots") ?: return
        val islands = (0 until slots.length()).map { slots.getJSONObject(it) }.filter { it.optBoolean("island") }
        if (islands.isEmpty()) return
        val inset = (8 * density).toInt()
        val t0 = SystemClock.elapsedRealtime()
        var drawn = 0
        while (SystemClock.elapsedRealtime() - t0 < ISLAND_WAIT_MS) {
            val shot = screenshot()
            drawn = islands.count { s -> !flat(shot, s.getInt("x") + inset, s.getInt("y") + inset, s.getInt("w") - 2 * inset, s.getInt("h") - 2 * inset) }
            shot.recycle()
            if (drawn == islands.size) break
            SystemClock.sleep(500)
        }
        Log.i(TAG, "islands: $drawn of ${islands.size} drawn after ${SystemClock.elapsedRealtime() - t0} ms")
    }

    /** Every [HoldsStill] view under [v] put back at the start of its animation, and held there (main thread). */
    private fun holdStill(v: android.view.View) {
        if (v is HoldsStill) v.holdStill()
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) holdStill(v.getChildAt(i))
    }

    /** Whether a rect of [b] is one flat fill: every sample within a few levels of the first (a page not drawn yet). */
    private fun flat(b: Bitmap, x: Int, y: Int, w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return true
        val x0 = x.coerceIn(0, b.width - 1); val y0 = y.coerceIn(0, b.height - 1)
        val x1 = (x + w).coerceIn(x0 + 1, b.width); val y1 = (y + h).coerceIn(y0 + 1, b.height)
        val first = b.getPixel(x0, y0)
        for (yy in y0 until y1 step 3) for (xx in x0 until x1 step 3) {
            val p = b.getPixel(xx, yy)
            if (Math.abs(Color.red(p) - Color.red(first)) + Math.abs(Color.green(p) - Color.green(first)) + Math.abs(Color.blue(p) - Color.blue(first)) > 24) return false
        }
        return true
    }

    private fun screenshot(): Bitmap {
        val b = instrumentation.uiAutomation.takeScreenshot() ?: throw IllegalStateException("no screenshot")
        return if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false).also { b.recycle() } else b
    }

    /** Has HA's page run the probe (it polls the control server, parity-extension's content.js); waits up to 10 s. */
    private fun webProbe(control: String, freeze: Boolean): JSONObject? {
        val id = JSONObject(http("POST", "$control/probe/request", JSONObject().put("freeze", freeze).toString().toByteArray())).getString("id")
        val t0 = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - t0 < 10_000) {
            val m = JSONObject(http("GET", "$control/probe/result?id=$id").ifBlank { "{}" })
            if (m.has("id")) {
                if (m.has("error")) { Log.w(TAG, "probe: ${m.getString("error")}"); return null }
                return m.optJSONObject("result")?.put("engine", "web")
            }
            SystemClock.sleep(150)
        }
        return null
    }

    private companion object {
        const val TAG = "VitroDeviceParity"

        /** The least a web screen waits before it can be captured, whatever its flags say. */
        const val WEB_SETTLE_MS = 5_000L

        /**
         * How long a transition screen's states before hold after the cards are in, before the change: HA's page and
         * Vitro both draw a state within a frame or two of it arriving, and the icons and fonts the first draw asked
         * for are in by then, so what the change replaces was drawn.
         */
        const val TRANSITION_HOLD_MS = 2_000L

        /** How long a screen waits for its islands to draw ([waitForIslands]): CI's took over 20 s on a full screen. */
        const val ISLAND_WAIT_MS = 40_000L

        /** How long a Vitro screenshot waits for a fresh frame (awaitFrame) before the round counts as not settled. */
        const val FRAME_WAIT_MS = 5_000L

        /** How long a Vitro capture no frame followed waits for one after a forced layout pass. */
        const val UNFRAMED_WAIT_MS = 15_000L
        /** Frame waits in a row that time out before the capture loop calls the screen unframed. */
        const val NO_FRAME_ROUNDS = 3
    }
}
