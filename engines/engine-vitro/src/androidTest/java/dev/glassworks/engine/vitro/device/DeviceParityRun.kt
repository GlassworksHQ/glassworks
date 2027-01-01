/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.device.VitroDump.actionDialogRoot
import dev.glassworks.engine.vitro.fallbackLog
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.NativePanels
import dev.glassworks.engine.vitro.panels.RecorderPanelView
import dev.glassworks.engine.vitro.panels.RecorderPreferences
import dev.glassworks.engine.vitro.panels.showMediaPanel
import dev.glassworks.engine.vitro.panels.showRecorderPanel
import dev.glassworks.engine.vitro.panels.showTodoPanel
import dev.glassworks.engine.vitro.panels.showCalendarPanel
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.CssPx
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
 * has the fake push a transition screen's change once its cards drew their states before, a More Info screen
 * (`moreInfo`: an entity id) opens that entity's More Info on each side once its cards drew (HA's dialog through the
 * web probe, Vitro's sheet) and captures the dialog as its one slot, `POST /png` takes each
 * engine's screenshot (raw bytes) and `POST /result` its dump. A batch that crashes this process or times out is
 * the driver's to split and retry, so one card's crash fails that card alone.
 *
 * Without the `control` argument (a plain connectedAndroidTest run) the test is skipped.
 */
class DeviceParityRun {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun <T> onMain(block: () -> T): T {
        val out = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { out.set(runCatching(block)) }
        return out.get().getOrThrow()
    }

    private fun http(method: String, url: String, body: ByteArray? = null, type: String = "application/json", timeoutMs: Int = 120_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = minOf(10_000, timeoutMs)
        c.readTimeout = timeoutMs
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

    /**
     * The run's page host. It trusts the run's Home Assistant ([haOrigin]) as a panel's host trusts its own, so HA's page
     * gets the permissions it gets there, autoplay of a muted live camera among them ([RunTrust]); it grants no Android
     * permission. The run reads the pages through the control server, not their ports.
     */
    private class Host(private val haOrigin: String) : PageHost {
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
        override fun trusts(url: String): Boolean = RunTrust.trusts(url, haOrigin)
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {}
    }

    /** The run's Home Assistant, the fake's origin (the plan's), which every screen's [Host] trusts. */
    private var haOrigin = ""
    // Main thread only. Each page captures its own batch when it opens, including a fresh Gecko tab.
    private var handoff: HandoffProbe? = null

    /**
     * Where HA's calendars stopped scrolling on the web side of the screen being drawn, by section
     * ([CalendarScrollPick.webScrolls]): the Vitro side that follows draws its grids at the same one of FullCalendar's
     * outcomes (#1453).
     */
    private var webCalendarScrolls: Map<Int, List<Double>> = emptyMap()

    /** The cards the web probe has at a whole px on this screen, which Vitro then starts from the same one ([WholeTops]). */
    private var webTops = WholeTops.Web.NONE

    /** The app's Zoom this start draws at (a case's `zoom`, #4239), 0 for automatic. */
    private var zoom = 0f

    /** Device pixels to a CSS px of the dashboard, on both sides: GeckoView's scale (#4880). */
    private fun cssPx(activity: ParityActivity): Float = CssPx.scale(activity.resources.displayMetrics.density, zoom)

    @Test
    fun drawBatches() {
        val args = InstrumentationRegistry.getArguments()
        val control = args.getString("control")
        assumeTrue("no control argument: tools/vitro-parity/device.mjs runs this test", control != null)
        control!!
        // The heap this process got (an emulator's can be far below a panel's), for the run's log.
        val heapMb = Runtime.getRuntime().maxMemory() / 1048576
        val am = instrumentation.targetContext.getSystemService(android.app.ActivityManager::class.java)
        Log.i(TAG, "heap: max $heapMb MB, memoryClass ${am?.memoryClass} MB, largeMemoryClass ${am?.largeMemoryClass} MB")
        // The driver can reject this process before either engine starts or /next takes a batch off the queue.
        val plan = JSONObject(http("GET", "$control/plan?heapMb=$heapMb"))
        val origin = plan.getString("origin")
        haOrigin = origin

        zoom = plan.optDouble("zoom", 0.0).toFloat()
        val settings = EngineSettings(secureHosts = listOf("127.0.0.1"), zoom = zoom, remoteDebugging = false, dashboard = "$origin/${plan.getString("dashboard")}")
        val gecko = GeckoEngine(
            settings = { settings },
            extension = GeckoEngine.Extension("resource://android/assets/parity-extension/", "device-parity@glassworks.dev", nativeApp = "glassworks-parity"),
            logTag = TAG,
            generatedBy = "Vitro's device parity run",
            // HA's charts drawn by GeckoView's software canvas. Its accelerated canvas, which GeckoView grants a canvas
            // at a time, put a chart's label a device row off where the software one doesn't, on some screens and not
            // others, and even one chart and not the next on a screen (the statistics graph's "20" at 150 and 324 px,
            // which Vitro and the software canvas put on one row): HA's side of a card stopped being one picture.
            // docs/research/vitro-device-parity.md, "Chart labels on GeckoView's accelerated canvas".
            extraPrefs = GECKO_PREFS,
        )
        val vitro = VitroEngine(
            fallback = object : Engine by gecko {
                override fun open(activity: android.app.Activity, host: PageHost, background: Int): Page {
                    val page = gecko.open(activity, host, background)
                    return object : Page by page {
                        override fun load(url: String) = page.load(HandoffProbe.tagIsland(handoff?.tag(url) ?: url, control))
                    }
                }
            },
            settings = { settings },
            enabled = { true },
            // The fake accepts any token.
            tokenProvider = { _, done -> done(HaToken.Ok("device-parity")) },
            testDashboard = { null },
            logTag = "$TAG.Vitro",
        )
        vitro.logParityScreens = control.isNotBlank()
        // Check the runner's engine before drawing. Don't emit a fake handoff that culprits.mjs could read.
        val screen = "/vitro-harness/b070"
        val handoffLine = fallbackLog("$origin$screen", WebFallback.Decision("probe"), parity = vitro.logParityScreens)
        check(handoffLine.endsWith(screen)) { "Missing parity screen ID in Vitro's frontend handoff" }

        val intent = Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as ParityActivity
        try {
            while (true) {
                val batch = JSONObject(http("GET", "$control/next"))
                // The run's fake starting again for another HA release (#2882, lib/fakerelease.mjs): ask again shortly.
                if (batch.optBoolean("wait")) { SystemClock.sleep(batch.optLong("retryMs", 1_000L)); continue }
                if (batch.optBoolean("done")) break
                // The web side first: an empty Vitro screen is ready at once when the web's was empty too.
                // When the driver restored a cached web render (same frontend, cards and fixture), skip GeckoView.
                val webSlots = if (batch.optBoolean("skipWeb")) {
                    webCalendarScrolls = parseWebCalendarScrolls(batch.optJSONObject("webCalendarScrolls"))
                    webTops = WholeTops.Web.cached(batch)
                    val slots = batch.optInt("cachedWebSlots", 0)
                    Log.i(TAG, "${batch.getString("id")} web: cached ($slots slots)")
                    slots
                } else {
                    runOne(control, activity, batch, "web", gecko, otherSlots = null)
                }
                runOne(control, activity, batch, "vitro", vitro, otherSlots = webSlots)
            }
        } finally {
            onMain { activity.root.removeAllViews() }
            activity.finish()
        }
    }

    private fun parseWebCalendarScrolls(obj: JSONObject?): Map<Int, List<Double>> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<Int, List<Double>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val sec = k.toIntOrNull() ?: continue
            val arr = obj.optJSONArray(k) ?: continue
            out[sec] = (0 until arr.length()).map { arr.optDouble(it, 0.0) }
        }
        return out
    }

    /** Drive the same Sources controls as the web probe. A closed filter must never count as ready. */
    private fun openPanelAction(page: Page, action: String, search: String?, timeoutMs: Long): Boolean {
        val key = when (action) {
            "add_target" -> "ui.components.target-picker.add_target"
            "filter_types", "filter_types_scrolled" -> "ui.components.filter-entity-types.caption"
            "filter_causes" -> "ui.components.logbook.cause_filter.caption"
            "filter_integrations" -> "ui.panel.config.integrations.caption"
            "zoom" -> ""
            else -> error("Unknown panel action $action")
        }
        fun current(): RecorderPanelView? {
            val view = VitroDump.vitroView(page.view) ?: return null
            return (0 until view.childCount).map(view::getChildAt).filterIsInstance<RecorderPanelView>().lastOrNull()
        }
        val until = SystemClock.elapsedRealtime() + timeoutMs / 2
        var tapped = false
        while (SystemClock.elapsedRealtime() < until) {
            val done = onMain {
                val panel = current() ?: return@onMain false
                if (panel.isLoading) return@onMain false
                if (action == "zoom") {
                    val zoom = VitroDump.all(panel).filterIsInstance<dev.glassworks.engine.vitro.panels.HistoryZoom>().single()
                    return@onMain zoom.show(40.0, 60.0)
                }
                val pane = panel.sourcesPaneView ?: return@onMain false
                if (!tapped) {
                    val label = dev.glassworks.engine.vitro.data.HaText.ui(key)
                    val button = VitroDump.all(pane).firstOrNull { it.contentDescription == label && it.isEnabled && it.isClickable }
                    tapped = button?.performClick() == true
                    return@onMain false
                }
                if (action == "add_target") {
                    val picker = panel.shownPicker ?: return@onMain false
                    search?.let { picker.type(it) }
                } else {
                    val filter = VitroDump.all(pane).filterIsInstance<dev.glassworks.engine.vitro.panels.RecorderFilterView>()
                        .firstOrNull() ?: return@onMain false
                    if (filter.state.options == null) return@onMain false
                    if (search != null) {
                        val input = VitroDump.all(filter).filterIsInstance<android.widget.EditText>().single()
                        input.showSoftInputOnFocus = false
                        input.requestFocus()
                        input.setText(search)
                        input.setSelection(input.length())
                        // Leave the search field as the web probe does, keeping the results in view.
                        input.clearFocus()
                    }
                    if (action == "filter_types_scrolled") {
                        VitroDump.all(pane).filterIsInstance<android.widget.ScrollView>().single().scrollTo(0, pane.height)
                    }
                }
                true
            }
            if (done) return true
            SystemClock.sleep(200)
        }
        Log.w(TAG, "Panel action $action timed out (tapped=$tapped)")
        return false
    }

    /** Trigger an action dialog (`confirm`, `code-number`, `code-text`) through the real card tap path (#2212). */
    private fun triggerVitroActionDialog(page: Page, kind: String): Boolean = onMain {
        val vv = VitroDump.vitroView(page.view) ?: return@onMain false
        val card = VitroDump.slots(vv).firstOrNull()?.first ?: return@onMain false
        VitroDump.findActionDialogTarget(card, kind)?.performClick() == true
    }

    /** One engine's screen of [batch], posted to the control server; its slot count when it was ready, else null. */
    private fun runOne(control: String, activity: ParityActivity, batch: JSONObject, engine: String, impl: Engine, otherSlots: Int?): Int? {
        val id = batch.getString("id")
        val dark = batch.optBoolean("dark", true)
        val timeoutMs = batch.optLong("timeoutMs", 60_000)
        val expect = batch.optInt("expect", -1)
        val panel = batch.optString("panel").takeIf { batch.has("panel") && !batch.isNull("panel") && it.isNotEmpty() }
        val panelAction = batch.optString("panelAction").takeIf { batch.has("panelAction") && !batch.isNull("panelAction") && it.isNotEmpty() }
        val panelSearch = batch.optString("panelSearch").takeIf { batch.has("panelSearch") && !batch.isNull("panelSearch") && it.isNotEmpty() }
        val recorder = batch.optJSONObject("recorder")
        val chrome = batch.optJSONObject("chrome")
        val chromeSidebar = chrome?.optString("sidebar", "always_hidden")?.ifBlank { "always_hidden" } ?: "always_hidden"
        val chromeAction = chrome?.optString("action")?.ifBlank { null }
        val toast = batch.optJSONObject("toast")
        val popup = batch.optString("popup").takeIf { batch.has("popup") && !batch.isNull("popup") && it.isNotEmpty() }
        val cardTap = batch.optJSONObject("cardTap")?.let(CardTapStep::of)
        val energyCompare = batch.optJSONObject("energyCompare")?.let(EnergyCompareStep::of)
        val storage = batch.optJSONObject("storage")
        val cardZoom = batch.optBoolean("cardZoom", false)
        val marqueeMs = batch.optLong("marqueeMs", 0L)
        val regionSpecs = batch.optJSONArray("regions")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val n = o.optString("name").ifBlank { return@mapNotNull null }
                val r = o.optString("row").ifBlank { return@mapNotNull null }
                n to r
            }
        }.orEmpty()
        http("POST", "$control/begin", JSONObject().put("batch", id).put("engine", engine).toString().toByteArray())
        // Wait for wm size to propagate to ParityActivity when switching viewport profiles (#2122).
        val wantW = batch.optInt("canvasW", 0)
        val wantH = batch.optInt("canvasH", 0)
        if (wantW > 0 && wantH > 0) {
            val resizeStart = SystemClock.elapsedRealtime()
            var actualW = 0
            var actualH = 0
            var resized = false
            while (SystemClock.elapsedRealtime() - resizeStart < 5_000) {
                val sz = onMain { activity.root.width to activity.root.height }
                actualW = sz.first
                actualH = sz.second
                if (actualW == wantW && actualH == wantH) {
                    resized = true
                    break
                }
                SystemClock.sleep(100)
            }
            if (!resized) {
                val density = cssPx(activity)
                val msg = "viewport stayed ${actualW}x${actualH} instead of ${wantW}x${wantH} after 5 s"
                Log.e(TAG, "$id $engine: $msg")
                val empty = JSONObject().put("slots", org.json.JSONArray()).put("texts", org.json.JSONArray())
                val failed = JSONObject()
                    .put("batch", id).put("engine", engine).put("ready", false).put("loaded", false).put("stable", false)
                    .put("viewportError", msg)
                    .put("ms", SystemClock.elapsedRealtime() - resizeStart)
                    .put("screen", JSONObject().put("w", actualW).put("h", actualH).put("density", density.toDouble()))
                    .put("dump", empty)
                http("POST", "$control/result", failed.toString().toByteArray())
                return null
            }
        }
        val t0 = SystemClock.elapsedRealtime()
        // The screen's held clock (`now`, epoch ms, or 0: lib/batches.mjs heldClock): both sides read the fake's instant,
        // which /begin above made the fake name for this screen. HA's page holds its `Date` there before its first
        // script (the parity extension's holdClock asks the fake), and Vitro's own cards read VitroClock, as do its
        // island pages (WebIslandCardView.heldClockScript writes the instant into each, with no request). Their times
        // then print the same text on every draw (a clock's seconds, a timer's time left, a playing media player's
        // position), which a moving clock never gave two captures. Set (or cleared) for each
        // Vitro screen, so no screen inherits the one before; the emulator's own clock is untouched and still pinned to
        // the instant every 20 s (device.mjs).
        // Vitro's clock stands 999 ms past the instant (VitroClock.hold), where a page's timer reads it: HA's held Date
        // moves 1 ms per read outside a tick (so a chart's window start and its axis minimum differ, as on a live
        // clock), and reads the instant plus 999 ms in every `setInterval` tick, as an island page's does. A playing
        // media player redraws its position on such a tick, so it stands at one place on every side (#1297: HA's page
        // had crept up to 999 ms on through a capture, while Vitro stood 1 ms past). A time HA floors at a whole second
        // from the instant floors the same on both sides: tile-timer's `finishes_at` of instant + 12:34 reads "12:33"
        // in HA and in Vitro, as it did at 1 ms past, and read "12:34" in Vitro at the instant itself (PR #1419's run on
        // 6335496c3).
        val frozenAt = batch.optLong("now", 0L)
        if (engine == "web") {
            webCalendarScrolls = emptyMap()
            webTops = WholeTops.Web.NONE
        }
        if (engine == "vitro") if (frozenAt > 0) VitroClock.hold(frozenAt) else VitroClock.reset()
        // HA's page is a fresh one for each screen, and so is its timeline's map of generic state colors (one graph color
        // per state value, in the order the page first meets them: timeline-color.ts's module-level stateColorMap). Vitro's
        // lives as long as this process, across every screen: a button's timestamps took the colors after the ones an
        // earlier screen's timeline had used (more-info-button, more-info-event). Forgotten per screen, as the host
        // harness does per case (ParityRender).
        if (engine == "vitro") dev.glassworks.engine.vitro.cards.HaTimelineChart.resetGenericColors()
        if (engine == "vitro") {
            val storage = dev.glassworks.web.HaPageStorage.of(activity)
            // The choices HA's page has kept, as the app hands Vitro its copy: the header's sidebar mode, and over it the
            // case's own, as content.js sets them on HA's page.
            val kept = JSONObject()
            if (chrome != null) kept.put("dockedSidebar", JSONObject.quote(chromeSidebar))
            batch.optJSONObject("storage")?.let { own -> own.keys().forEach { kept.put(it, own.getString(it)) } }
            storage.put(haOrigin, kept.toString())
        }
        val host = Host(haOrigin)
        val passive = engine == "vitro" && batch.optBoolean("moreInfoHandoff")
        // A two-way camera's screen (#2880), with a Talk step or not: Vitro's page gets a WebRTC player that can talk and never plays
        // (CameraTalkProbe), as a panel with engine-vitro-webrtc can talk. Only that screen: this APK has no WebRTC
        // player, and one registered changes which stream every camera after it chooses.
        val cameraTalk = batch.optString("moreInfoCameraTalk").takeIf { batch.has("moreInfoCameraTalk") && it.isNotEmpty() }
        // Closed in this screen's `finally` (TalkPlayer): a screen that fails halfway leaves no player for the next.
        val talkPlayer = TalkPlayer.open(engine == "vitro" && (cameraTalk != null || batch.optBoolean("cameraCanTalk")))
        // Vitro's camera controls held hidden for the capture (CameraControlsHold, #2930); let go in this screen's `finally`.
        var controlsHold: AutoCloseable? = null
        // Cover opening and attachment too. A hidden Gecko page keeps polling, and a Vitro page keeps its socket.
        var opened: Page? = null
        val wholeTops = if (engine == "vitro") WholeTops(activity.root, webTops) else null
        try {
            val page = onMain {
                handoff = if (passive) HandoffProbe(batch, control) else null
                activity.root.removeAllViews()
                activity.nightMode(dark)
                impl.open(activity, host, if (dark) Color.BLACK else Color.WHITE).also {
                    opened = it
                    // A zoomed dashboard has resources of its own. Android tells them of the panel's night mode, but not of this one.
                    if (zoom > 0f) VitroDump.all(it.view).map { v -> v.context.resources }.distinct().forEach { own -> activity.nightMode(dark, own) }
                    activity.root.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                }
            }
            // The web page also gets the screen's profile language (gw_lang): the parity extension starts HA's page in it, as
            // HA's own storage does after its first load in that language (content.js).
            val lang = batch.optString("lang").takeIf { batch.has("lang") && !batch.isNull("lang") && it.isNotEmpty() }
            // Only HA visits the optional warm-up view. Vitro always opens the batch being measured.
            val baseUrl = if (engine == "vitro") batch.getString("harnessUrl") else batch.getString("url")
            val url = baseUrl + if (engine != "web") "" else
                (if ('?' in baseUrl) "&" else "?") + "gw_dark=${if (dark) 1 else 0}&gw_control=" + java.net.URLEncoder.encode(control, "UTF-8") +
                    "&gw_batch=" + java.net.URLEncoder.encode(id, "UTF-8") +
                    (lang?.let { "&gw_lang=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "") +
                    (if (panel != null) "&gw_recorder=" + java.net.URLEncoder.encode(recorder?.toString() ?: "{}", "UTF-8") else "") +
                    (if (storage != null) "&gw_storage=" + java.net.URLEncoder.encode(storage.toString(), "UTF-8") else "") +
                    (if (chrome != null) "&gw_chrome=1&gw_sidebar=" + java.net.URLEncoder.encode(chromeSidebar, "UTF-8") else "")
            onMain { page.load(url) }
            // Vitro's start installs the strings of the frontend build this origin served last (#2882): after the run's
            // fake switched HA releases, or on a reused emulator whose app kept an earlier run's, another release's.
            // Wait for the build its HA serves now (the batch's `frontendApp`) before anything is judged; the readiness
            // below then waits for the screen drawn with them.
            val stringsError = if (engine == "vitro") FrontendStringsGate.await(
                batch.optString("frontendApp").takeIf { it.isNotEmpty() },
                { dev.glassworks.engine.vitro.data.HaFrontend.appliedApp() },
                SystemClock::elapsedRealtime, SystemClock::sleep, STRINGS_WAIT_MS,
            )?.also { Log.w(TAG, "$id: $it") } else null
            val density = cssPx(activity)
            fun pinClock() {
                runCatching { http("POST", "$control/clock", ByteArray(0)) }
            }
            // A More Info screen (lib/batches.mjs): the entity whose More Info opens once the cards have drawn. From then
            // on ([dialogOpen]) each side's dump reads the dialog as the one slot: HA's `ha-more-info-dialog` (the web
            // probe opens it as a card's tap does) and Vitro's sheet.
            val moreInfo = batch.optString("moreInfo").takeIf { batch.has("moreInfo") && !batch.isNull("moreInfo") && it.isNotEmpty() }
            val moreInfoTab = batch.optString("moreInfoTab").takeIf { batch.has("moreInfoTab") && !batch.isNull("moreInfoTab") && it.isNotEmpty() }
            val actionDialog = batch.optString("dialog").takeIf { batch.has("dialog") && !batch.isNull("dialog") && it.isNotEmpty() }
            var dialogOpen = false
            var panelOpen = engine == "web" && panel != null
            var pressEnded: String? = null
            var overflowRetaps = 0
            var capturing = false
            val overflow = if (chromeAction == "overflow") {
                HeaderOverflowTap(
                    ::sendQuick,
                    onRecover = { reason ->
                        pressEnded = "$reason while ${if (capturing) "capturing" else "waiting"}"
                        Log.i(TAG, "$id $engine: overflow press stuck ($pressEnded), sending touch cancel")
                    },
                    onRetap = { attempt ->
                        overflowRetaps = attempt
                        Log.i(TAG, "$id $engine: overflow menu still closed, tapping again ($attempt/${HeaderOverflowTap.MAX_RETAPS})")
                    },
                )
            } else null
            var chromeOpen = engine == "web" && chrome != null
            var chromeActionReady = chromeAction == null || !batch.optBoolean("transition")
            var toastOpen = false
            var popupOpen = false
            var compareOn = false
            // What the island wait found (Vitro only): how many islands drew, and which pages draw nothing (IslandMiss).
            var islandWait: IslandWait? = null

            fun webSurface() = engine == "web" || (passive && dialogOpen)
            // A More Info case zooms the dialog's charts, so there's nothing to see of it before that opens.
            fun zoomDue() = cardZoom && (moreInfo == null || dialogOpen)
            fun dump(freeze: Boolean, deadline: Long = Long.MAX_VALUE, frameMark: Boolean = false): JSONObject? = when {
                webSurface() -> webProbe(
                    control, freeze, if (dialogOpen) moreInfo else null, if (dialogOpen) actionDialog else null,
                    toast = toastOpen, popup = popupOpen, frameMark = frameMark, deadline = deadline,
                    energyCompare = compareOn, chromeAction = chromeActionReady,
                )?.also { d ->
                    // Web rects are CSS px in the page: on screen, they sit where the page's view does.
                    val at = onMain { IntArray(2).also { page.view.getLocationOnScreen(it) } }
                    d.put("viewX", at[0]).put("viewY", at[1])
                    if (passive) {
                        HandoffProbe.toScreenPixels(d)
                        d.put("covered", onMain { HandoffScreen.covered(impl, page) })
                    }
                }
                // A capture's dump first holds Vitro's own endless animations still, as the web probe's freeze cancels
                // the ones on HA's page (HoldsStill): a marquee caught at another point of its loop each time never settles.
                else -> onMain {
                    val dialogKind = if (dialogOpen) actionDialog else null
                    if (freeze) VitroDump.holdStill(page.view, dialogKind, marqueeMs)
                    val wantSidebar = chrome != null && ((chromeActionReady && chromeAction == "drawer") || ((activity.root.width / density) > NativePanels.NARROW_MAX_CSS && (chromeSidebar == "docked" || chromeSidebar == "auto")))
                    VitroDump.dump(
                        page.view, density,
                        dialog = dialogOpen, wantHistoryTab = dialogOpen && moreInfoTab == "history",
                        panel = panelOpen, wantPicker = panelAction == "add_target", regionSpecs = regionSpecs,
                        dialogKind = dialogKind,
                        chrome = chromeOpen, wantOverflow = chromeActionReady && chromeAction == "overflow", wantSidebar = wantSidebar,
                        toast = toastOpen,
                        popup = popupOpen,
                        toastId = if (toastOpen) VitroDump.PARITY_TOAST_ID else null,
                        captureStatistics = freeze, handedOff = engine == "vitro" && HandoffScreen.handedOff(impl),
                    ).put("covered", engine == "vitro" && HandoffScreen.covered(impl, page)).also { d ->
                        if (compareOn) d.put("energyPending", energyCompare!!.pending(VitroDump.vitroView(page.view)?.session))
                    }
                }
            }
            // Vitro's screenshot is the frame its window last handed to the screen, and its dump the views' layout now.
            // When the render thread lags (CI's emulator, islands loading), a layout can change and the screen keep
            // the frame before it: two equal screenshots and two equal dumps then agree with each other but not with
            // one another (CI: every card under the islands 930 px off its crop, drawn at their placeholder height).
            // So each Vitro screenshot waits for a frame drawn after the dump before it. The web's page draws in
            // Gecko's own compositor, which the probe's readiness covers.
            // The window a Vitro capture's frames come from: an open action dialog's own, else the page's (#2806).
            fun captureView(): android.view.View = onMain { VitroDump.captureWindowView(page.view, if (dialogOpen) actionDialog else null) }
            fun fresh(): Boolean = webSurface() || awaitFrame(captureView())

            var last: JSONObject? = null
            var lastFlags: List<Int>? = null
            var flagsSince = 0L
            var ready = false
            var loaded = false
            var dialogError: String? = null
            var tapped: CardTapStep.Outcome? = null
            // Where this side's budget starts: the screen's opening, or, on a transition screen, the change.
            var since = t0
            // Wait for the cards (ScreenReadiness): as many slots as the batch's cases draw (expect), whatever there is after
            // 15 s, and no slots only once the page has loaded. Not ready means the page never answered or never loaded.
            // Whether the screen was taken before ScreenReadiness.LATE_MS because its known count of slots was there.
            var byCount = false
            // [known]: how many slots a whole view draws, when something says so (ScreenReadiness.allThere), else 0.
            fun awaitReady(expect: Int, otherSlots: Int?, known: Int = 0): Boolean {
                var knownSince = 0L
                lastFlags = null
                val wait = if (passive && dialogOpen) HandoffWait(since, timeoutMs) else null
                if (wait != null) last = null // The dashboard's one card is not the dialog.
                var until = wait?.deadline ?: (since + timeoutMs)
                while (SystemClock.elapsedRealtime() < until) {
                    SystemClock.sleep(500)
                    val d = dump(freeze = false, deadline = if (wait == null) Long.MAX_VALUE else until) ?: continue
                    last = d
                    val n = d.optJSONArray("slots")?.length() ?: 0
                    val waited = SystemClock.elapsedRealtime() - since
                    if (wait != null) {
                        if (n != 1) continue
                        until = since + timeoutMs // The dialog appeared. Allow the normal settling budget.
                    }
                    // Loaded: on the web, HA has drawn its view (the probe's `loaded`); in Vitro, the page said so.
                    loaded = if (webSurface()) d.optBoolean("loaded") else host.loaded
                    // HA's page draws the batch's color scheme first: it can start in the one the storage held for the
                    // screen before, or with hass.themes.darkMode undefined when get_themes arrives ahead of get_config,
                    // until the extension's settheme lands (dark is null until HA has applied a boolean darkMode).
                    if (webSurface() && d.has("dark") && (if (d.isNull("dark")) loaded else d.optBoolean("dark") != dark)) continue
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
                    // Nor while a graph footer's viewBox isn't the one a fresh mount measures (graphsPending): HA reads a footer's size
                    // only when its points change, so the footer can keep a px or two more than its settled height until the
                    // probe has HA measure it again (lib/devicepage.mjs, graphSettle).
                    // A count that has held for 3 s is what the page keeps (a card's code the fake doesn't serve stays undefined).
                    val flags = listOf("iconsPending", "updating", "undefinedElements", "chartsPending", "cardModPending", "formatsPending", "mediaPending", "masonryPending", "graphsPending").map { d.optInt(it) }
                    if (flags != lastFlags) { lastFlags = flags; flagsSince = SystemClock.elapsedRealtime() }
                    if (webSurface() && ScreenReadiness.webFlagsPending(flags, SystemClock.elapsedRealtime() - flagsSince, waited, timeoutMs)) continue
                    // Nor while a mini-media-player hasn't drawn its art (mediaArtPending, #2939): a slow screen's fetch and
                    // material's 4 s fade-in hold one count past the 3 s above, and the page has its art still to draw.
                    if (webSurface() && ScreenReadiness.mediaArtStillPending(d.optInt("mediaArtPending"), waited, timeoutMs)) continue
                    // And it gets [WEB_SETTLE_MS] in any case: what a page loads after its cards are in (a forecast, a
                    // history) has no flag to wait on.
                    if (webSurface() && waited < WEB_SETTLE_MS) continue
                    // Hold the slot count while known pictures are loading. A first request still waiting on
                    // layout can escape this check, so picturesReady checks the next frame before capture.
                    if (engine == "vitro" && VitroCardContext.pendingImageLoads.get() > 0 && waited < timeoutMs / 2) continue
                    // Nor while it reads an icon the view names out of the set's own files, which starts once the view is built.
                    if (engine == "vitro" && waited < timeoutMs / 2 && onMain { dev.glassworks.engine.vitro.icons.IconSets.reading }) continue
                    // A More Info dialog still loading what it shows (a spinner in it: an update's release notes, fetched
                    // after it opens) can hold still meanwhile: not ready while either side shows one, up to half the
                    // budget (lib/devicepage.mjs and VitroDump: `dialogPending`, #1691). For a History tab case (#2226),
                    // never settle while the chart/timeline hasn't drawn yet.
                    if (dialogOpen && d.optBoolean("codeFocusPending")) continue
                    // Nor while a comparison the screen asked for isn't in: the plain charts hold still meanwhile (#4229).
                    if (compareOn && d.optInt("energyPending", 1) > 0) continue
                    if (ScreenReadiness.dialogStillPending(
                            dialogOpen, d.optInt("dialogPending"), moreInfoTab, waited, timeoutMs, d.optBoolean("cameraPending"),
                        )
                    ) continue
                    ScreenReadiness.dialogAbortReason(
                        engine = engine,
                        dialogOpen = dialogOpen,
                        moreInfoTab = moreInfoTab,
                        slots = n,
                        dialogPresent = d.optBoolean("dialogPresent", n > 0),
                        dialogPending = d.optInt("dialogPending"),
                        dialogOpenElapsedMs = d.optLong("dialogOpenElapsedMs", waited),
                        dialogSwitchExhausted = d.optBoolean("dialogSwitchExhausted", false),
                        problem = d.optString("dialogSwitchProblem").ifEmpty { null },
                    )?.let { reason ->
                        Log.w(TAG, "$id $engine: $reason")
                        dialogError = reason
                        return false
                    }
                    // A requested More Info tab with 0 slots is never ready at LATE_MS; wait until it opens,
                    // aborts via dialogAbortReason, or exhausts the budget (#2226).
                    if (dialogOpen && moreInfoTab != null && n == 0) continue
                    if (panelOpen && d.optInt("panelPending") > 0 && waited < timeoutMs / 2) continue
                    // Never a page whose charts aren't zoomed for a case that zooms them: two such pages would match.
                    if (panelOpen && d.optBoolean("panelZoomPending")) continue
                    if (webSurface() && zoomDue() && d.optInt("cardZoomPending", 1) > 0) continue
                    // Requested chrome surfaces (header, overflow menu, docked/overlay sidebar, underlying cards) are
                    // required for a valid comparison: never accept a capture while chromePending > 0 (#2211).
                    if (chromeOpen && engine == "web") overflow?.web(d)
                    if (chromeOpen && d.optInt("chromePending") > 0) continue
                    val at = SystemClock.elapsedRealtime()
                    if (known <= 0 || n != known) knownSince = 0L else if (knownSince == 0L) knownSince = at
                    val atCount = d.optBoolean("native", true) && !d.optBoolean("covered") &&
                        ScreenReadiness.allThere(n, known, if (knownSince == 0L) 0L else at - knownSince, loaded)
                    if (!atCount) when (ScreenReadiness.poll(d, expect, waited, loaded, otherSlots)) {
                        ScreenReadiness.Poll.CAPTURE -> Unit
                        ScreenReadiness.Poll.FRONTEND -> return false
                        ScreenReadiness.Poll.WAIT -> continue
                    }
                    // Only a screen otherwise ready to capture needs a frame for its pictures.
                    if (!webSurface() && !ScreenReadiness.picturesReady(loaded, waited, timeoutMs, VitroCardContext.pendingImageLoads::get, ::fresh)) continue
                    if (atCount) byCount = waited <= ScreenReadiness.LATE_MS
                    return true
                }
                if (wait != null) {
                    dialogError = wait.failure(SystemClock.elapsedRealtime(), last?.optJSONArray("slots")?.length()) {
                        onMain { VitroDump.vitroView(page.view)?.openSheet != null }
                    }
                }
                return false
            }
            fun triggerVitroChromeAction() {
                if (overflow != null) {
                    val center = onMain {
                        val vv = VitroDump.vitroView(page.view) ?: return@onMain null
                        val label = dev.glassworks.engine.vitro.data.HaText.ui("ui.panel.lovelace.editor.menu.open")
                        val button = VitroDump.all(vv.header).firstOrNull { it.isShown && it.contentDescription?.toString() == label }
                            ?: return@onMain null
                        val at = IntArray(2).also { button.getLocationOnScreen(it) }
                        (at[0] + button.width / 2f) to (at[1] + button.height / 2f)
                    }
                    if (center != null) overflow.tap(center.first, center.second)
                    else Log.w(TAG, "$id vitro: could not tap header overflow menu")
                } else if (chromeAction == "drawer") {
                    onMain {
                        val vv = VitroDump.vitroView(page.view) ?: return@onMain
                        if (!vv.sidebar.open) vv.sidebar.toggle()
                    }
                }
            }
            if (panel != null && engine == "vitro") {
                // Wait for Vitro's empty harness dashboard to initialize its session and translations, then mount the native panel (#2122).
                val bootDeadline = SystemClock.elapsedRealtime() + timeoutMs / 2
                while (SystemClock.elapsedRealtime() < bootDeadline) {
                    val hasSession = onMain {
                        host.loaded && VitroDump.vitroView(page.view)?.session != null &&
                            FrontendStringsGate.panelReady(lang)
                    }
                    if (hasSession) break
                    SystemClock.sleep(200)
                }
                val panelNow = if (frozenAt > 0) frozenAt else System.currentTimeMillis()
                val panelRoot = panel.substringBefore('?').trimStart('/').substringBefore('/')
                val isStrategyPanel = panelRoot in dev.glassworks.engine.vitro.model.StrategyPanels.ALL
                // The page opens for a player the dashboard's own card already follows. Here no card does.
                val media = dev.glassworks.engine.vitro.panels.MediaRoute.parse(panel)
                val follows = media?.let { route -> onMain { VitroDump.vitroView(page.view)?.session?.followWhile(setOf(route.player)) } }
                while (media != null && SystemClock.elapsedRealtime() < bootDeadline) {
                    if (onMain { VitroDump.vitroView(page.view)?.session?.store?.get(media.player) != null }) break
                    SystemClock.sleep(100)
                }
                val opened = onMain {
                    if (!FrontendStringsGate.panelReady(lang)) {
                        Log.w(TAG, "$id: panel strings not ready for the profile language")
                        return@onMain false
                    }
                    val vv = VitroDump.vitroView(page.view) ?: return@onMain false
                    if (isStrategyPanel) {
                        // Strategy panels (Energy, Lights, Climate, Maintenance, Security) are generated dashboards.
                        vv.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", chrome == null))
                        page.load(batch.getString("url"))
                        return@onMain true
                    }
                    val widthCss = activity.root.width / density
                    if (media != null) return@onMain vv.showMediaPanel(media) {}.also { follows?.invoke() }
                    if (panelRoot == "todo") return@onMain vv.showTodoPanel(panel, {}, {})
                    if (panelRoot == "calendar") return@onMain vv.showCalendarPanel(panel, {})
                    val baseQ = HistoryQuery.of(panel, panelNow)
                    val q = if (recorder != null) {
                        val items = JSONObject()
                        recorder.keys().forEach { items.put(it, recorder.get(it).toString()) }
                        RecorderPreferences.parse(items).applyTo(baseQ)
                    } else baseQ
                    vv.showRecorderPanel(panel, panelNow, {}, {}, {}, query = q, wide = widthCss > NativePanels.NARROW_MAX_CSS)
                }
                if (opened) {
                    panelOpen = true
                    if (chrome != null && isStrategyPanel) {
                        chromeOpen = true
                        val hdrDeadline = SystemClock.elapsedRealtime() + 15_000
                        while (SystemClock.elapsedRealtime() < hdrDeadline) {
                            val shown = onMain {
                                val vv = VitroDump.vitroView(page.view)
                                val hasHeader = vv != null && (
                                    (vv.header.isShown && vv.header.width > 0 && vv.header.height > 0) ||
                                        VitroDump.all(vv).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>()
                                            .any { it.isShown && it.width > 0 && it.height > 0 }
                                )
                                vv != null && vv.drawnDashboard() == panelRoot && hasHeader &&
                                    (VitroDump.slots(vv).isNotEmpty() || VitroDump.emptyStrategyPanel(vv))
                            }
                            if (shown) break
                            SystemClock.sleep(100)
                        }
                        if (chromeActionReady) triggerVitroChromeAction()
                    }
                    since = SystemClock.elapsedRealtime()
                    ready = (panelAction == null || openPanelAction(page, panelAction, panelSearch, timeoutMs)) &&
                        awaitReady(1, otherSlots = null)
                }
            } else if (chrome != null && engine == "vitro") {
                // Wait for Vitro's dashboard and translations, then enable dashboard header and sidebar chrome (#2211).
                val bootDeadline = SystemClock.elapsedRealtime() + timeoutMs / 2
                while (SystemClock.elapsedRealtime() < bootDeadline) {
                    val booted = onMain {
                        host.loaded && VitroDump.vitroView(page.view)?.session != null &&
                            dev.glassworks.engine.vitro.data.HaText.ui("ui.sidebar.sidebar_toggle").isNotEmpty()
                    }
                    if (booted) break
                    SystemClock.sleep(200)
                }
                onMain {
                    val vv = VitroDump.vitroView(page.view) ?: return@onMain
                    vv.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
                }
                chromeOpen = true
                // Wait for the header to measure and show before triggering overflow menu or narrow drawer actions.
                val hdrDeadline = SystemClock.elapsedRealtime() + 10_000
                while (SystemClock.elapsedRealtime() < hdrDeadline) {
                    val shown = onMain {
                        val vv = VitroDump.vitroView(page.view)
                        vv != null && vv.header.isShown && vv.header.width > 0 && vv.header.height > 0
                    }
                    if (shown) break
                    SystemClock.sleep(100)
                }
                if (chromeActionReady) triggerVitroChromeAction()
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(1, otherSlots = null)
            } else if (!batch.optBoolean("transition")) {
                val known = if (!batch.optBoolean("byCount")) 0 else if (engine == "web") batch.optInt("knownSlots", 0) else otherSlots ?: 0
                ready = awaitReady(expect, otherSlots, known)
            } else {
                ready = awaitReady(batch.optInt("expectBefore", expect), otherSlots = null)
            }
            // Both engines have drawn the initial cards or panel. Push the same change and wait for the page again.
            if (ready && batch.optBoolean("transition")) {
                SystemClock.sleep(TRANSITION_HOLD_MS)
                http("POST", "$control/transition", ByteArray(0))
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(expect, otherSlots)
            }
            // Trigger deferred chrome actions (overflow menu or drawer) after transition settles the page, so a state
            // update does not re-render HA's header while the overflow trigger is open.
            if (ready && chromeAction != null && !chromeActionReady) {
                chromeActionReady = true
                if (engine == "vitro") triggerVitroChromeAction()
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(expect, otherSlots)
            }
            // The energy cards' comparison, once they have drawn without one: asked of both sides, then the wait again.
            if (ready && energyCompare != null) {
                compareOn = true
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(expect, otherSlots)
                if (last?.optInt("energyPending", 1) != 0) dialogError = "$engine: the energy comparison never arrived"
            }
            // Vitro's page is ready before its islands are: each island is a web page of its own that loads its card's
            // code and draws after Vitro has laid the card out, and a blank island is as stable as a drawn one, as is
            // one whose card has drawn and whose icons haven't (each a fetch from Vitro's island server after the card
            // drew). So until every island has drawn, its page says its card and icons are in, and the islands hold
            // still on the screen ([waitForIslands]), within the screen's budget.
            if (ready && engine == "vitro") {
                val now = SystemClock.elapsedRealtime()
                val deadline = maxOf(now + ISLAND_MIN_WAIT_MS, minOf(now + ISLAND_WAIT_MS, t0 + timeoutMs - ISLAND_CAPTURE_RESERVE_MS))
                islandWait = waitForIslands(control, page, density, deadline)
            }
            // A More Info screen, once its cards are in: the entity's More Info opens over them, as a tap on its card opens
            // it (Vitro's through VitroView, HA's through the web probe's next request), and the screen waits again, now
            // for the dialog, its one slot, within a budget of its own. Emulator animations are off (lib/emulator.mjs), as
            // the host harness turns them off while its sheet draws, so the sheet stands where it ends.
            if (ready && moreInfo != null) {
                dialogOpen = true
                val dialogOpenedAt = SystemClock.elapsedRealtime()
                if (engine == "vitro") onMain {
                    val vv = VitroDump.vitroView(page.view)
                    if (vv == null) Log.w(TAG, "$id: no Vitro view to open $moreInfo's More Info on") else {
                        // HA's page has its sidebar, and an administrator so the dialog's gear and menu (#2473).
                        vv.header.sidebarInView = { true }
                        if (moreInfoTab?.startsWith("details") == true) vv.openMoreInfoDetails(moreInfo) else vv.openMoreInfo(moreInfo)
                        if (moreInfoTab == "details-yaml") {
                            val braces = dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.toggle_yaml_mode")
                            vv.openSheet?.let { sheet -> VitroDump.all(sheet).firstOrNull { it.isClickable && it.contentDescription == braces }?.performClick() }
                        }
                    }
                }
                if (engine == "vitro" && batch.optBoolean("moreInfoLightColor")) {
                    val deadline = SystemClock.elapsedRealtime() + 10_000
                    var selected = false
                    while (!selected && SystemClock.elapsedRealtime() < deadline) {
                        selected = onMain {
                            val sheet = VitroDump.vitroView(page.view)?.openSheet ?: return@onMain false
                            val label = dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.light.color")
                            VitroDump.all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.LightModeButton>()
                                .singleOrNull { it.isShown && it.contentDescription == label }?.performClick() == true
                        }
                        if (!selected) SystemClock.sleep(100)
                    }
                    check(selected) { "$id: could not switch the light to color" }
                    // A group's member at the bottom; a single light has none (#3087).
                    var scrolled = onMain { VitroDump.vitroView(page.view)?.store?.get(moreInfo)?.attributes?.get("entity_id") !is List<*> }
                    while (!scrolled && SystemClock.elapsedRealtime() < deadline) {
                        scrolled = onMain {
                            val sheet = VitroDump.vitroView(page.view)?.openSheet ?: return@onMain false
                            if (VitroDump.all(sheet).none { it.isShown && it.tag == "tile-feature:light-color" && it.height > 0 }) {
                                return@onMain false
                            }
                            VitroDump.all(sheet).filterIsInstance<android.widget.ScrollView>().single { it.isShown }
                                .apply { scrollTo(0, getChildAt(0).height) }
                            true
                        }
                        if (!scrolled) SystemClock.sleep(100)
                    }
                    check(scrolled) { "$id: no light color member to scroll into view" }
                }
                // A vacuum's clean-areas view (#1907): opened in Vitro's sheet and its areas picked, as the web probe does
                // in HA's dialog.
                val cleanAreas = batch.optJSONArray("moreInfoCleanAreas")?.let { a -> (0 until a.length()).map { a.getString(it) } }
                val cleanAreasFailed = if (engine == "vitro" && cleanAreas != null) {
                    CleanAreasStep.run(page, id, cleanAreas, onMain = { block -> onMain(block) }, main = { block -> onMain(block) })
                } else null
                // A two-way camera's Talk state (#2880): told to Vitro's sheet, as the web probe tells HA's dialog.
                val cameraTalkFailed = if (engine == "vitro" && cameraTalk != null) {
                    CameraTalkStep.run(page, id, cameraTalk) { block -> onMain(block) }
                } else null
                // Vitro's camera controls settled hidden for the capture, as the web probe settles HA's (#2940).
                if (engine == "vitro") controlsHold = onMain {
                    val root = page.view
                    val sheet = VitroDump.vitroView(root)?.openSheet
                    CameraControlsHold.hold(VitroDump.all(root) + (sheet?.let { VitroDump.all(it) } ?: emptySequence()), zoomed = batch.optBoolean("moreInfoCameraZoom"))
                } as AutoCloseable
                // A More Info History/Activity tab switch (#2226): measured from openMoreInfo, tapping the header
                // History button once shown and extending the deadline past any in-flight retry click so the abort
                // cannot beat a retry.
                if (engine == "vitro" && moreInfoTab == "history") {
                    var deadline = dialogOpenedAt + ScreenReadiness.DIALOG_OPEN_MS
                    var lastClickAt = 0L
                    var switched = false
                    while (!switched && SystemClock.elapsedRealtime() < deadline) {
                        val now = SystemClock.elapsedRealtime()
                        val outcome = onMain {
                            val sheet = VitroDump.vitroView(page.view)?.openSheet ?: return@onMain 0
                            if (sheet.isShowingHistory) return@onMain 2
                            val btn = sheet.historyTabButton
                            if (!btn.isShown || !btn.isEnabled) return@onMain 0
                            if (lastClickAt == 0L || now - lastClickAt >= 2_000L) {
                                btn.performClick()
                                if (sheet.isShowingHistory) 2 else 1
                            } else 0
                        }
                        if (outcome == 2) {
                            switched = true
                        } else {
                            if (outcome == 1) {
                                lastClickAt = now
                                deadline = maxOf(deadline, now + 3_000L)
                            }
                            SystemClock.sleep(100)
                        }
                    }
                    if (!switched) {
                        val sheetOpened = onMain { VitroDump.vitroView(page.view)?.openSheet != null }
                        dialogError = if (sheetOpened) "Vitro couldn't switch to the History tab" else "Vitro's More Info sheet never opened"
                        Log.w(TAG, "$id vitro: $dialogError for $moreInfo")
                    }
                }
                since = if (passive) dialogOpenedAt else SystemClock.elapsedRealtime()
                ready = if (dialogError != null) false else awaitReady(1, otherSlots = null) && cleanAreasFailed == null && cameraTalkFailed == null
                // A dialog that never opened leaves the screen with no slot: the report then says which side shows none.
                if ((last?.optJSONArray("slots")?.length() ?: 0) == 0) Log.w(TAG, "$id $engine: $moreInfo's More Info didn't open")
            }
            // An action dialog screen (`confirm`, `code-number`, `code-text`, #2212): trigger the card's real action on
            // each side once the cards are in, then wait for the dialog as the screen's single slot.
            if (ready && actionDialog != null) {
                dialogOpen = true
                fun open() {
                    val opened = VitroDump.openActionDialogUntil(
                        timeoutMs = 10_000L,
                        nowMs = { SystemClock.elapsedRealtime() },
                        sleepMs = { SystemClock.sleep(it) },
                        isOpen = { onMain { actionDialogRoot(actionDialog) != null } },
                        tryTrigger = { triggerVitroActionDialog(page, actionDialog) },
                    )
                    if (opened) return
                    val on = onMain { VitroDump.vitroView(page.view)?.let { VitroDump.slots(it) }?.firstOrNull()?.first?.let { it to VitroDump.findActionDialogTarget(it, actionDialog) } }
                    Log.w(TAG, "$id: could not open Vitro action dialog '$actionDialog': pressed ${on?.second} of ${on?.first}")
                }
                fun rebuilds() = onMain { VitroDump.vitroView(page.view)?.localeRebuilds ?: 0 }
                val before = if (engine == "vitro") rebuilds() else 0
                if (engine == "vitro") open()
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(1, otherSlots = null)
                // The first screen in a language gets Home Assistant's words after its cards: the view is built again in
                // them ([VitroView.setLocale]), and a dialog a card opened goes with the card. It's opened once more then.
                if (engine == "vitro" && (last?.optJSONArray("slots")?.length() ?: 0) == 0 && rebuilds() > before) {
                    Log.i(TAG, "$id: the view was built again in its language under '$actionDialog': opening it again")
                    open()
                    since = SystemClock.elapsedRealtime()
                    ready = awaitReady(1, otherSlots = null)
                }
                if (engine == "vitro" && ready && (actionDialog == "code-number" || actionDialog == "code-text")) {
                    val down = KeyboardDown.await(
                        keyboardUp = { KeyboardDown.shown(shell("dumpsys input_method")) }, hold = { onMain { VitroDump.holdCodeDialogKeyboardDown() } },
                        place = { onMain { VitroDump.codeDialogPlace() } },
                    )
                    if (!down) Log.w(TAG, "$id: the code dialog's keyboard didn't stay down, or the dialog never came to rest")
                }
                if ((last?.optJSONArray("slots")?.length() ?: 0) == 0) Log.w(TAG, "$id $engine: action dialog '$actionDialog' didn't open")
            }
            // A toast screen (#2213), once the dashboard has drawn: dispatch the same notification with duration -1
            // on both sides (HA's `hass-notification` via the web probe, Vitro's `VitroView.showToast`) and capture the
            // toast surface as the screen's single slot.
            if (ready && toast != null) {
                toastOpen = true
                if (engine == "vitro") {
                    onMain {
                        val vv = VitroDump.vitroView(page.view)
                        if (vv == null) {
                            Log.w(TAG, "$id: no Vitro view to show toast on")
                        } else {
                            val msg = toast.getString("message")
                            val actionText = toast.optString("action").takeIf { toast.has("action") && !toast.isNull("action") && it.isNotEmpty() }
                            val dismissable = toast.optBoolean("dismissable", false)
                            vv.showToast(
                                dev.glassworks.engine.vitro.ui.HaToast(
                                    message = msg,
                                    action = actionText?.let { dev.glassworks.engine.vitro.ui.HaToast.Action(it) {} },
                                    durationMs = -1L,
                                    id = VitroDump.PARITY_TOAST_ID,
                                    dismissable = dismissable,
                                ),
                            )
                        }
                    }
                    // Wait for the runner's configured toast view itself to attach, lay out, and settle at full opacity (#2213).
                    val toastDeadline = SystemClock.elapsedRealtime() + 5_000
                    while (SystemClock.elapsedRealtime() < toastDeadline) {
                        if (onMain { VitroDump.activeReadyToast(page.view, VitroDump.PARITY_TOAST_ID) != null }) break
                        SystemClock.sleep(50)
                    }
                }
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(1, otherSlots = null)
                if ((last?.optJSONArray("slots")?.length() ?: 0) == 0) Log.w(TAG, "$id $engine: toast didn't show")
            }
            // A pop-up screen (#3362), once the dashboard has drawn: follow the pop-up's link on both sides (HA's `navigate`
            // in the web probe, [PopUpStep] in Vitro) and capture the pop-up as the screen's single slot.
            if (ready && popup != null) {
                popupOpen = true
                if (engine == "vitro") {
                    onMain { PopUpStep.open(page.view, popup) }
                    val popupDeadline = SystemClock.elapsedRealtime() + 10_000
                    while (SystemClock.elapsedRealtime() < popupDeadline) {
                        if (onMain { PopUpStep.surface(page.view) != null || HandoffScreen.handedOff(impl) }) break
                        SystemClock.sleep(50)
                    }
                }
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(1, otherSlots = null)
                if ((last?.optJSONArray("slots")?.length() ?: 0) == 0) Log.w(TAG, "$id $engine: the pop-up $popup didn't open")
            }
            // A card's own charts zoomed (`card_zoom`, #3784): the page's by its probe, which waits for them, Vitro's here.
            if (ready && cardZoom && engine == "vitro") for (n in 1..3) {
                if (!CardTapStep.awaitGraph({ onMain { CardZoomStep.drawn(page.view) } })) Log.w(TAG, "$id vitro: zoomed without its charts")
                onMain { CardZoomStep.zoom(page.view) }
                SystemClock.sleep(CardTapStep.SETTLE_MS)
                since = SystemClock.elapsedRealtime()
                ready = awaitReady(expect, otherSlots)
                if (!ready || onMain { CardZoomStep.shows(page.view) }) break
                Log.w(TAG, "$id vitro: its charts were made again after zoom $n")
            }
            // A touched card (tools/vitro-parity/lib/cardtap.mjs): one finger's tap on it, then the wait again.
            if (ready && cardTap != null) {
                val slot = last?.optJSONArray("slots")?.optJSONObject(0)
                if (slot == null) Log.w(TAG, "$id $engine: no card to tap") else if (engine == "web") {
                    val page = last!!
                    val s = page.getDouble("dpr").toFloat()
                    val done = CardTapStep.tapPage(
                        state = { webProbe(control, freeze = false, cardTap = true)?.optJSONObject("cardTap") },
                        tap = { CardTapStep.send(PointF(it.x * s + page.optInt("viewX"), it.y * s + page.optInt("viewY")), instrumentation::sendPointerSync) },
                    )
                    Log.i(TAG, "$id web: ${done.taps} tap(s)${done.problem?.let { ", $it" }.orEmpty()}")
                    if (done.bars.size > 1) Log.w(TAG, "$id web: its box was for another bar, tapped again: ${done.bars}")
                    tapped = done
                    dialogError = done.problem
                    SystemClock.sleep(CardTapStep.SETTLE_MS)
                } else {
                    if (!CardTapStep.awaitGraph({ onMain { CardTapStep.graphDrawn(page.view) } })) Log.w(TAG, "$id vitro: tapped without a graph")
                    val at = CardTapStep.settledPlace({ dump(freeze = false)?.let { d -> d.optJSONArray("slots")?.optJSONObject(0)?.let { cardTap.onScreen(d, it) } } })
                    CardTapStep.send(at ?: cardTap.onScreen(last!!, slot)) { sendQuick(it) }
                    SystemClock.sleep(CardTapStep.SETTLE_MS)
                }
                since = SystemClock.elapsedRealtime()
                ready = slot != null && dialogError == null && awaitReady(expect, otherSlots)
            }
            // A calendar whose weeks don't fit stops where a race inside HA's page leaves it, at one of two places
            // (CalendarCard.kt's MonthScroll, #1453), and both are what HA draws. Where the web side's grid stopped at
            // the outcome Vitro doesn't take, Vitro's is drawn there too before the capture below, which waits for it.
            if (ready && engine == "vitro" && !dialogOpen && !toastOpen && !popupOpen && webCalendarScrolls.isNotEmpty()) {
                val held = onMain { VitroDump.holdCalendarScrolls(page.view, webCalendarScrolls) }
                for (h in held) Log.i(TAG, "$id: calendar held at HA's scroll, $h")
            }
            // Then until the screen holds still: two screenshots in a row the same (three, a second apart, on the web),
            // and the cards where they were. Each screenshot is taken between two dumps of where the cards are, and counts
            // only when both agree: an island above that grows after its page draws moves every card below it, and CI
            // once paired a screenshot with a dump of the layout after it (every card 23 px off its crop).
            var prev: Bitmap? = null
            var older: Bitmap? = null
            var stable = false
            var shot: Bitmap? = null
            var pairDump: JSONObject? = null
            // The fallback can keep the last shot even if none of the 16 rounds settled.
            var pairPending = false
            var focusPending = false
            var cameraWait: String? = null
            // A camera dialog's wait for a frame drawn since HA hid its controls (#3504); null for any other screen.
            var frameMark: FrameMark.Wait? = null
            var budgetMs = timeoutMs // what the capture below ends at; that wait may need more ([FrameMark.budget])
            // The camera stream around screenshot [s]: pending while its frame isn't decoded, or isn't painted on [s].
            fun streamPending(before: JSONObject?, after: JSONObject?, s: Bitmap) =
                ScreenReadiness.streamPending(before, after, cssPage = engine == "web", width = s.width, height = s.height) { x, y, w, h ->
                    IntArray(w * h).also { s.getPixels(it, 0, w, x, y, w, h) }
                }.also { if (it) cameraWait = ScreenReadiness.cameraWait(before, after) }
            var prevRects: List<Int>? = null
            // Whether the screenshot kept as the capture was drawn after a dump that agrees with the one after it, so
            // each card's crop is where its dump says. A Vitro window that stops handing frames to the screen (CI: an
            // island grew, and no frame came for 16 rounds) leaves the screen on a layout the dumps no longer describe.
            var prevFramed = false
            var framed = false
            capturing = true
            if (ready) {
                // The clock back to the fake's instant just before the capture: each side then shows the same minute (a
                // clock card, "3 minutes ago", a graph's last hour), whatever its page took to settle. The pages redraw
                // their time within a second.
                pinClock()
                SystemClock.sleep(1500)
                // Only now, with the screen loaded and its change made: Vitro lays itself out until then as on a panel.
                wholeTops?.let { onMain { it.start() } }
                // HA hides its camera player's controls for the capture (the first frozen probe): the screenshots below
                // count from when the screen shows a frame drawn since (#3504).
                if (webSurface() && dialogOpen && moreInfo?.startsWith("camera.") == true) {
                    val dpr = last?.optDouble("dpr", 1.0) ?: 1.0
                    budgetMs = FrameMark.budget(SystemClock.elapsedRealtime() - since, timeoutMs)
                    val until = since + budgetMs - FrameMark.CAPTURE_RESERVE_MS
                    val wait = FrameMark.await(
                        ask = { mark -> dump(freeze = true, deadline = until, frameMark = mark)?.let { screenSlots(it, engine, dpr).firstOrNull() } },
                        pixel = { x, y -> screenshot().let { s -> (if (x in 0 until s.width && y in 0 until s.height) s.getPixel(x, y) else 0).also { s.recycle() } } },
                        now = SystemClock::elapsedRealtime, sleep = SystemClock::sleep,
                        until = until,
                    )
                    frameMark = wait
                    // No picture is worth taking then: the screen fails with this reason, and nothing is compared.
                    if (wait.failure != null) ready = false
                }
                val need = if (webSurface()) 2 else 1
                val gap = if (webSurface()) 1000L else 400L
                var same = 0
                // Frames that never came, in a row: a Vitro window that stops handing frames to the screen won't start
                // again within the 16 rounds (CI, #1199), so [NO_FRAME_ROUNDS] misses end the wait early and the batch
                // goes to the unframed path below (its split then finds the card), instead of costing every round's wait.
                var missed = 0
                for (i in 0 until 16) {
                    if (!ready || SystemClock.elapsedRealtime() - since > budgetMs) break
                    val before = dump(freeze = true)
                    val drawn = fresh()
                    if (engine == "vitro") missed = if (drawn) 0 else missed + 1
                    val s = screenshot()
                    val after = dump(freeze = true)
                    ScreenReadiness.recordAxisChange(before, after)
                    val rects = after?.let { rectKey(it) }
                    focusPending = ScreenReadiness.codeFocusPending(before, after)
                    pairPending = streamPending(before, after, s)
                    val pressed = overflow?.pressedAgain(before, after) == true
                    val consistent = drawn && !pressed && !focusPending && !pairPending && !ScreenReadiness.covered(before, after) && before != null && rects != null && rectKey(before) == rects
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
            // Islands the island wait never counted (cards that became islands after it started, or a wait that found
            // none and ended at once): waited for now, before the capture below, which then keeps whatever layout they
            // leave (#1721, IslandRecheck).
            var rewaited = false
            if (ready && engine == "vitro" && pairDump != null) {
                val captured = islandSlots(pairDump!!)
                val waited = islandWait?.ids.orEmpty()
                if (IslandRecheck.waitAgain(waited, captured)) {
                    val now = SystemClock.elapsedRealtime()
                    // Within the screen's budget less the capture's reserve, as the first wait: never into the driver's
                    // watchdog. No time left: what's undrawn is reported as before.
                    val until = IslandRecheck.deadline(now, t0, timeoutMs, ISLAND_WAIT_MS, ISLAND_CAPTURE_RESERVE_MS)
                    Log.w(TAG, "$id: island(s) ${IslandRecheck.counted(captured)} on the capture, ${waited.ifEmpty { setOf("none") }} when the island wait ended: " +
                        if (until != null) "waiting for them again" else "no time left to wait for them")
                    if (until != null) {
                        islandWait = waitForIslands(control, page, density, until)
                        rewaited = true
                    }
                }
            }
            var repinned: Bitmap? = null
            // Once more if the button came back pressed just then and was let go.
            for (round in 0..1) if (ready && pairDump != null) {
                val endedBefore = pressEnded
                pinClock()
                SystemClock.sleep(1500)
                // A Vitro capture no frame ever followed: a layout pass asked of the whole window, and a longer wait for
                // the frame it draws, before the capture is taken again on whatever layout there is then.
                // The same window the capture's frames come from: forcing the page's own while a dialog's window held
                // a stale frame drew a page frame and passed that frame off as the dialog's (#2806).
                val unframed = engine == "vitro" && !framed
                if (unframed) onMain { VitroDump.forceCaptureLayout(page.view, if (dialogOpen) actionDialog else null) }
                val before = dump(freeze = true)
                val drawn = if (unframed) awaitFrame(captureView(), UNFRAMED_WAIT_MS) else fresh()
                val s = screenshot()
                val after = dump(freeze = true)
                ScreenReadiness.recordAxisChange(before, after)
                val rects = after?.let { rectKey(it) }
                val pressed = overflow?.pressedAgain(before, after) == true
                val consistent = drawn && !pressed && !ScreenReadiness.covered(before, after) && before != null && rects != null && rectKey(before) == rects &&
                    !ScreenReadiness.codeFocusPending(before, after) && !streamPending(before, after, s)
                if (consistent && (unframed || rewaited || rects == rectKey(pairDump!!))) {
                    repinned = s; pairDump = after; framed = true
                    pairPending = false
                    focusPending = false
                } else s.recycle()
                if (unframed) Log.w(TAG, "$id: no frame came after Vitro's layout; ${if (framed) "a forced layout pass drew one" else "not even after a forced layout pass"}")
                if (pressEnded == endedBefore) break
            }
            val finalDump = (if (ready) pairDump ?: dump(freeze = true) else last) ?: JSONObject().put("slots", org.json.JSONArray()).put("texts", org.json.JSONArray())
            // Handed to HA's frontend since it was ready, or still under the curtain: no capture of the screen it asked for.
            if (finalDump.optBoolean("covered") || !finalDump.optBoolean("native", true)) ready = false
            // If a requested chrome surface closed or disappeared before the final settled capture, fail readiness (#2211).
            if (chromeOpen && finalDump.optInt("chromePending") > 0) ready = false
            if (dialogOpen && (focusPending || finalDump.optBoolean("codeFocusPending"))) {
                ready = false
                dialogError = "$engine: code input never became ready for capture"
            }
            // Check both the last poll on timeout and the frozen capture in case the stream restarted.
            if (dialogOpen && (pairPending || finalDump.optBoolean("cameraPending"))) {
                ready = false
                val reason = if (pairPending) cameraWait else ScreenReadiness.cameraWait(null, finalDump)
                dialogError = "$engine: camera dialog: $reason"
            }
            if (passive && (!dialogOpen || finalDump.optJSONArray("slots")?.length() != 1)) ready = false
            if (stringsError != null) ready = false
            // A case with `card_zoom` whose charts don't show it is no picture of that case, on either side.
            if (zoomDue() && (if (engine == "web") finalDump.optInt("cardZoomPending", 1) > 0 else !onMain { CardZoomStep.shows(page.view) })) {
                ready = false
                dialogError = dialogError ?: "$engine: its charts never showed the zoom"
            }
            if (engine == "web" && !dialogOpen && !toastOpen && !popupOpen) {
                webCalendarScrolls = CalendarScrollPick.webScrolls(finalDump)
                webTops = WholeTops.Web.of(finalDump)
            }
            var cap: Bitmap = repinned ?: shot ?: prev ?: screenshot()
            val slotRects = screenSlots(finalDump, engine, dpr = finalDump.optDouble("dpr", density.toDouble()))
            // The mark itself must never be in a picture that's compared.
            frameMark?.problem(slotRects.firstOrNull(), cap.width, cap.height, cap::getPixel)?.let {
                ready = false
                dialogError = "$engine: camera dialog: $it"
                Log.w(TAG, "$id $dialogError")
            }
            // A capture of one flat fill in the color the page was opened with (pure black, or white for a light
            // screen: a surface not composited yet, as CI caught once) while the page holds cards is no capture: taken
            // again for up to 10 s, and said so if it stays blank. One flat fill of HA's own background is a drawn page
            // whose cards draw nothing (a Mushroom card with no entity), on both sides alike.
            // "One flat fill" is each card's own area, not the whole screenshot: Android can draw a box of its own over the
            // display ("System UI isn't responding", run 46908809976's shard 2 for one screen, all 14 of its cards at
            // every width), and the rest of the capture is still the black of a surface that was never composited.
            fun blankOf(b: Bitmap) = slotRects.isNotEmpty() && b.getPixel(0, 0).let { c ->
                (c == Color.BLACK || c == Color.WHITE) && slotRects.all { r -> flat(b, r[0], r[1], r[2], r[3], c) }
            }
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
            // After a wait again the capture is of the layout the islands left, not the 16 rounds' (their screenshots are
            // of the one before, and its slots aren't these): what moves is judged on the capture and one more of it.
            val again = if (rewaited && !stable) screenshot() else null
            val movingFrom = if (again != null) cap else older
            val movingTo = again ?: prev
            val moving = if (movingFrom == null || movingTo == null || (stable && again == null)) emptyList()
                else slotRects.indices.filter { k -> val r = slotRects[k]; differs(movingFrom, movingTo, r[0], r[1], r[2], r[3]) }
            // Where in each moving card the last two screenshots differ, for whoever looks for what never held still.
            for (k in moving) {
                val r = slotRects[k]
                changedArea(movingFrom!!, movingTo!!, r[0], r[1], r[2], r[3])?.let { a ->
                    Log.i(TAG, "$id $engine: slot $k moved within (${a[0] - r[0]}, ${a[1] - r[1]})–(${a[2] - r[0]}, ${a[3] - r[1]}) px of its ${r[2]}×${r[3]}")
                }
            }
            again?.recycle()
            // Island slots on screen only, as the island wait counts them: a slot whose islands a condition all hides
            // has no page to draw (#1486).
            fun slot(k: Int) = finalDump.optJSONArray("slots")?.optJSONObject(k)
            val partial = HashSet<Int>()
            val undrawn = if (engine != "vitro") emptyList() else slotRects.indices.filter { k ->
                val inset = (8 * density).toInt()
                slot(k)?.let { it.optBoolean("island") && it.optInt("islandsShown", 1) > 0 } == true && run {
                    // Composited only down to a line, black below it (#1442): the report checks HA's card isn't the same.
                    // Each island's own rect too (#1599, #4840): a native sibling or lit gap must not hide a blank island.
                    val p = partlyComposited(cap, slot(k), inset)
                    if (p) partial += k
                    p || slotFlat(cap, slot(k), inset)
                }
            }
            // Of those, the islands the emulator never put on the screen, rather than pages that draw nothing: their cards
            // couldn't be compared, and the driver draws the screen once more (IslandMiss, #1442).
            fun pageOf(k: Int) = slot(k)?.optJSONArray("islandIds")?.optString(0)?.takeIf { it.isNotEmpty() }
            val missed = IslandMiss.missed(undrawn, partial, ::pageOf, islandWait?.facts?.drawsNothing.orEmpty())
            // Why each wasn't drawn, as far as the run can tell (an emulator miss, or a page that never finished).
            // And what its pages said of their cards by now (a setConfig that threw: #1599), which the wait may not have seen.
            val pageStates = if (missed.isEmpty()) null else runCatching { JSONObject(http("GET", "$control/island/states")) }.getOrNull()
            fun strings(k: Int, key: String) = slot(k)?.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val missedWhy = missed.map { k ->
                val errors = IslandMiss.pageErrors(strings(k, "islandIds"), strings(k, "islandTypes")) { pageStates?.optJSONObject(it) }
                IslandMiss.why(k in partial, pageOf(k), islandWait?.facts) + (errors?.let { "; $it" } ?: "")
            }
            if (missed.isNotEmpty()) Log.w(TAG, "$id: ${missed.size} island(s) not drawn at the capture (" +
                missed.indices.joinToString { "slot ${missed[it]}: ${missedWhy[it]}" } + ")" +
                (islandWait?.let { ", ${it.drawn} of ${it.total} drawn when the wait ended: ${it.outcome}" } ?: ""))
            older?.recycle()
            if (prev != null && prev !== cap) prev.recycle()
            if (shot != null && shot !== cap) shot.recycle()
            // The screenshot goes up as its own raw bytes: inside the result's JSON as base64 it took the PNG's size four
            // times over in strings, which outgrew a 48 MB app heap on a canvas this tall.
            val png = ByteArrayOutputStream().also { cap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            http("POST", "$control/png?batch=${java.net.URLEncoder.encode(id, "UTF-8")}&engine=$engine", png, "image/png")
            // It scrolls the page, so not before the picture. A dialog's charts are on the screen.
            if (engine == "web" && ready && !dialogOpen && ChartsInView.wanted(finalDump)) ChartsInView.merge(finalDump, webProbe(control, freeze = false, chartsInView = true))
            val result = JSONObject()
                .put("batch", id).put("engine", engine).put("ready", ready).put("loaded", loaded).put("stable", stable)
                .put("ms", SystemClock.elapsedRealtime() - t0)
                .put("screen", JSONObject().put("w", cap.width).put("h", cap.height).put("density", density.toDouble()))
                .put("dump", finalDump)
                .put("blank", blank).put("moving", org.json.JSONArray(moving)).put("undrawnIslands", org.json.JSONArray(undrawn))
                .put("missedIslands", org.json.JSONArray(missed)).put("missedWhy", org.json.JSONArray(missedWhy))
                .apply {
                    if (byCount) put("byCount", true)
                    islandWait?.let { put("islands", it.json()) }
                    frameMark?.let { put("frameMark", JSONObject().put("ms", it.ms).put("shots", it.shots)) }
                    dialogError?.let { put("dialogError", it) }
                    tapped?.let { put("cardTaps", it.taps); if (it.bars.isNotEmpty()) put("cardTapBars", org.json.JSONArray(it.bars)) }
                    pressEnded?.let { put("pressEnded", it) }
                    if (overflowRetaps > 0) put("overflowRetaps", overflowRetaps)
                    stringsError?.let { put("stringsError", it) }
                }
                .put("framed", !ready || framed || engine != "vitro")
            http("POST", "$control/result", result.toString().toByteArray())
            return if (ready) finalDump.optJSONArray("slots")?.length() ?: 0 else null
        } finally {
            // First, so nothing below can skip it.
            talkPlayer.close()
            controlsHold?.let { h -> onMain { h.close() } }
            onMain {
                wholeTops?.stop()
                handoff = null
                try {
                    opened?.let { VitroDump.vitroView(it.view)?.toastsHost?.clear() }
                    dev.glassworks.engine.vitro.cards.HaConfirmDialog.closeFor(activity)
                    dev.glassworks.engine.vitro.cards.HaCodeDialog.closeFor(activity)
                    activity.root.removeAllViews()
                } finally {
                    opened?.close()
                }
            }
            // No other screen starts from this one's.
            if (storage != null && engine == "vitro") dev.glassworks.web.HaPageStorage.of(activity).put(haOrigin, "{}")
            VitroClock.reset()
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

    /**
     * Waits until every island on [page]'s screen is in, up to [deadline]: drawn (more than a flat fill), its page done
     * with its card ([islandDone], from what the page reports through the parity extension), and every island the
     * same on two screenshots in a row (Gecko composites the island's last change a frame or more after its page made
     * it, later still on a busy emulator). An island that keeps changing (an animation) is waited for
     * [ISLAND_HOLD_MS] at most once it is otherwise in. Without any report from an island page (an extension that
     * can't reach the control server), the pixels alone decide after [ISLAND_UNREPORTED_MS], as they used to.
     */
    private fun waitForIslands(control: String, page: Page, density: Float, deadline: Long): IslandWait {
        val inset = (8 * density).toInt()
        val t0 = SystemClock.elapsedRealtime()
        var total = 0
        // The islands the last pass counted, by their pages' ids ([IslandRecheck.counted]): the capture compares its own.
        var counted = emptySet<String>()
        var drawn = 0
        var done = 0
        var reported = false
        var inSince = 0L
        var prevCrops: List<Long>? = null
        val held = HashMap<String, Pair<String, Long>>()
        // Each island's page (by its first slot id): when it was first done, and when it first drew ([IslandPasses]). A
        // page done for [ISLAND_EMPTY_MS] whose island is still one flat fill draws nothing (a Mushroom card with an empty
        // entity), and isn't waited for longer.
        val passes = IslandPasses(ISLAND_EMPTY_MS)
        var outcome = "out of time"
        var late = ""
        // When every island first showed more than a flat fill (all the old wait looked for), and when every page first
        // said it was done: the gap between them is what a capture after the first alone could miss.
        var allDrawnAt = -1L
        var allDoneAt = -1L
        // What the wait's own passes cost: each takes a screenshot of the whole canvas (1620 x 8100 px, drawn in software
        // on CI's emulator), which competes with the island pages for the same CPU (the log line, `passes`).
        var passCount = 0
        var shotMs = 0L
        var shotMaxMs = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            passCount++
            val dump = onMain { VitroDump.dump(page.view, density) }
            val slots = dump.optJSONArray("slots")
            // Islands on screen only: a slot whose islands a condition all hides has no page to wait for, and its flat
            // pixels would hold the wait to its deadline.
            val islands = (0 until (slots?.length() ?: 0)).map { slots!!.getJSONObject(it) }
                .filter { it.optBoolean("island") && it.optInt("islandsShown", 1) > 0 }
            counted = IslandRecheck.counted(islandSlots(dump))
            if (islands.isEmpty()) { total = 0; outcome = "no islands"; break }
            total = islands.size
            val shotAt = SystemClock.elapsedRealtime()
            val shot = screenshot()
            (SystemClock.elapsedRealtime() - shotAt).let { shotMs += it; shotMaxMs = maxOf(shotMaxMs, it) }
            fun rect(s: JSONObject) = intArrayOf(s.getInt("x") + inset, s.getInt("y") + inset, s.getInt("w") - 2 * inset, s.getInt("h") - 2 * inset)
            // Only partly composited: drawn down to a line, pure black below it to the island's bottom
            // ([IslandComposite], #1442). Not drawn yet, and never an island that draws nothing: waited for. The slot, or
            // any island of it on its own (#1599: a stack of two black islands, the gap between them lit).
            val partial = islands.map { s -> partlyComposited(shot, s, inset) }
            val flats = islands.mapIndexed { k, s -> partial[k] || slotFlat(shot, s, inset) }
            drawn = flats.count { !it }
            val crops = islands.map { s -> val r = rect(s); cropHash(shot, r[0], r[1], r[2], r[3]) }
            val states = runCatching { JSONObject(http("GET", "$control/island/states")) }.getOrNull()
            val artPending = try {
                IslandArtwork.pending(islands, states, density, shot.width, shot.height, shot::getPixel)
            } finally {
                shot.recycle()
            }
            if (states != null && states.length() > 0) reported = true
            val now = SystemClock.elapsedRealtime()
            fun pageDone(s: JSONObject, reports: JSONObject?, at: Long): Boolean {
                // An island with no page (no island server: its placeholder) has nothing to report: its pixels decide.
                val ids = s.optJSONArray("islandIds")
                return ids == null || ids.length() == 0 || (0 until ids.length()).all { k ->
                    val id = ids.getString(k)
                    islandDone(id, reports?.optJSONObject(id), held, at)
                }
            }
            val doneBySlot = islands.map { pageDone(it, states, now) }
            val pending = islands.filterIndexed { k, _ -> !doneBySlot[k] }
            val tally = islands.mapIndexed { k, s ->
                val page = s.optJSONArray("islandIds")?.optString(0)?.takeIf { it.isNotEmpty() }
                IslandPasses.Island(page, undrawn = flats[k], partial = partial[k], done = page != null && doneBySlot[k])
            }
            // Drawn, or a page that has been done a while and draws nothing.
            val shown = passes.pass(tally, now)
            done = total - pending.size
            late = pending.take(3).joinToString { s ->
                val st = s.optJSONArray("islandIds")?.optString(0)?.let { states?.optJSONObject(it) }
                "${s.optString("type")} at ${s.optInt("x")},${s.optInt("y")}: " + (st?.let { "card ${it.optBoolean("card")}, settled ${it.optBoolean("settled")}, hidden ${it.optBoolean("hidden")}, icons ${it.optInt("iconsPending")}, updating ${it.optInt("updating")}, undefined ${it.optInt("undefinedElements")}, media ${it.optInt("mediaPending")} (measured again ${it.optInt("mediaNudged")})" } ?: "no report")
            }
            if (drawn == total && allDrawnAt < 0) allDrawnAt = now - t0
            if (done == total && allDoneAt < 0) allDoneAt = now - t0
            // The pages in by their reports (or slots with no page, which have none to send), or, with no report from
            // any page, by the pixels alone once ISLAND_UNREPORTED_MS have passed: the fallback. A flat island rect
            // keeps shown < total, so the fallback cannot end the wait while any island is still blank (#4840).
            val fallback = IslandPasses.fallback(done, total, reported, now - t0, ISLAND_UNREPORTED_MS)
            val pagesIn = done == total || fallback
            if (IslandPasses.canFinish(shown, total, done, reported, now - t0, ISLAND_UNREPORTED_MS)) {
                if (inSince == 0L) inSince = now
                // Named for what decided it: the fallback with no time left for the pixels is a wait that ran out.
                val why = IslandArtwork.waitOutcome(crops == prevCrops, artPending, now - inSince, ISLAND_HOLD_MS)
                if (why != null) {
                    outcome = IslandMiss.waitOutcome(why, fallback, deadline - now, ISLAND_PASS_MS)
                    break
                }
            } else {
                inSince = 0L
            }
            prevCrops = crops
            // A progress poll can prompt a new screenshot, never certify a frame or replace the
            // reports read after it. A full pass comes on any progress, after a backed-off gap with none, or once polls
            // have failed for a pass's length; a failed poll alone is retried (IslandPasses.awaitNext, #2560).
            passes.awaitNext(!pagesIn && reported, deadline, ISLAND_PASS_MS, SystemClock::elapsedRealtime, SystemClock::sleep) {
                val reports = runCatching { JSONObject(http("GET", "$control/island/states", timeoutMs = 500)) }
                    .getOrNull() ?: return@awaitNext IslandPasses.Poll.FAILED
                val at = SystemClock.elapsedRealtime()
                if (pending.none { pageDone(it, reports, at) }) IslandPasses.Poll.PENDING else IslandPasses.Poll.PROGRESS
            }
        }
        Log.i(TAG, "islands: $drawn of $total drawn, $done of $total pages done${if (reported) "" else " (no island page reported)"} after " +
            "${SystemClock.elapsedRealtime() - t0} ms: $outcome; all drawn at ${if (allDrawnAt < 0) "-" else "$allDrawnAt ms"}, all pages done at " +
            "${if (allDoneAt < 0) "-" else "$allDoneAt ms"}, an island drawn but its page not done for up to ${passes.drawnBeforeDone} ms; " +
            "$passCount passes, their screenshots $shotMs ms in all (the longest $shotMaxMs ms)${if (done < total && late.isNotEmpty()) " (waiting on $late)" else ""}")
        return IslandWait(drawn, total, done, outcome, SystemClock.elapsedRealtime() - t0, passes.facts(reported), passCount, shotMs, shotMaxMs, counted)
    }

    /**
     * What [waitForIslands] found when it ended: [drawn] of [total] islands showed more than a flat fill and [done] of
     * their pages were done, after [ms]; [facts] what it knew of each page at its last pass ([IslandPasses.facts]: the
     * pages that draw nothing, done, ever drawn); [passes] how many passes it took, and [shotMs] and [shotMaxMs] what
     * their screenshots cost in all and at most (a diagnosis, judged by nothing).
     */
    /** A dump's slots as [IslandRecheck] reads them: islands, shown, and the shown ones' page ids. */
    private fun islandSlots(dump: JSONObject): List<IslandRecheck.Slot> =
        dump.optJSONArray("slots")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty().map { s ->
            val ids = s.optJSONArray("islandIds")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            IslandRecheck.Slot(s.optBoolean("island"), s.optInt("islandsShown", 1), ids)
        }

    private data class IslandWait(
        val drawn: Int, val total: Int, val done: Int, val outcome: String, val ms: Long, val facts: IslandMiss.WaitFacts,
        val passes: Int = 0, val shotMs: Long = 0, val shotMaxMs: Long = 0,
        /** The islands its last pass counted ([IslandRecheck.counted]). */
        val ids: Set<String> = emptySet(),
    ) {
        fun json(): JSONObject = JSONObject().put("drawn", drawn).put("total", total).put("done", done).put("outcome", outcome).put("ms", ms)
            .put("passes", passes).put("shotMs", shotMs).put("shotMaxMs", shotMaxMs)
    }

    /** Whether island page [id] is done with its card, from its last report [st] ([IslandReadiness.done]). */
    private fun islandDone(id: String, st: JSONObject?, held: MutableMap<String, Pair<String, Long>>, now: Long): Boolean =
        IslandReadiness.done(id, st, held, now)

    /** A fingerprint of a rect of [b] (every third pixel), to tell whether it changed between two screenshots. */
    private fun cropHash(b: Bitmap, x: Int, y: Int, w: Int, h: Int): Long {
        if (w <= 0 || h <= 0) return 0L
        val x0 = x.coerceIn(0, b.width - 1); val y0 = y.coerceIn(0, b.height - 1)
        val x1 = (x + w).coerceIn(x0 + 1, b.width); val y1 = (y + h).coerceIn(y0 + 1, b.height)
        var hash = 1125899906842597L
        for (yy in y0 until y1 step 3) for (xx in x0 until x1 step 3) hash = 31 * hash + b.getPixel(xx, yy)
        return hash xor (x0.toLong() shl 48) xor (y0.toLong() shl 24)
    }

    /** Whether a rect of [b] is one flat fill: every sample within a few levels of the first (a page not drawn yet). */
    private fun flat(b: Bitmap, x: Int, y: Int, w: Int, h: Int, color: Int? = null): Boolean {
        if (w <= 0 || h <= 0) return true
        val x0 = x.coerceIn(0, b.width - 1); val y0 = y.coerceIn(0, b.height - 1)
        val x1 = (x + w).coerceIn(x0 + 1, b.width); val y1 = (y + h).coerceIn(y0 + 1, b.height)
        val first = color ?: b.getPixel(x0, y0)
        for (yy in y0 until y1 step 3) for (xx in x0 until x1 step 3) {
            val p = b.getPixel(xx, yy)
            if (Math.abs(Color.red(p) - Color.red(first)) + Math.abs(Color.green(p) - Color.green(first)) + Math.abs(Color.blue(p) - Color.blue(first)) > 24) return false
        }
        return true
    }

    /**
     * Whether any island of [slot] (`islandRects`) is still one flat fill in [b], falling back to the whole slot rect
     * only when `islandRects` is absent (#4840). Each rect is inset by [inset] (8 dp).
     */
    private fun slotFlat(b: Bitmap, slot: JSONObject?, inset: Int): Boolean {
        if (slot == null) return false
        val r = intArrayOf(slot.optInt("x"), slot.optInt("y"), slot.optInt("w"), slot.optInt("h"))
        val islands = IslandComposite.islands(slot).map { it.rect }
        val pixels = { x: Int, y: Int, w: Int, h: Int -> IntArray(w * h).also { b.getPixels(it, 0, w, x, y, w, h) } }
        return IslandComposite.slotFlat(b.width, b.height, r, islands, inset, pixels)
    }

    /**
     * Whether [slot]'s card (a dump slot), or any of its islands (`islandRects`), is only partly composited in [b]
     * ([IslandComposite.slotPartlyComposited]): its bottom [inset] rows or more pure black all across, each rect looked
     * at [inset] inside its edges. [inset] is the island inset, 8 dp. Or, where an island's page view reaches past it
     * (`islandViews`), a column of pure black there all the way down ([IslandComposite.reachSeam], #1945).
     */
    private fun partlyComposited(b: Bitmap, slot: JSONObject?, inset: Int): Boolean {
        if (slot == null) return false
        val r = intArrayOf(slot.optInt("x"), slot.optInt("y"), slot.optInt("w"), slot.optInt("h"))
        val islands = IslandComposite.islands(slot)
        val pixels = { x: Int, y: Int, w: Int, h: Int -> IntArray(w * h).also { b.getPixels(it, 0, w, x, y, w, h) } }
        if (IslandComposite.slotPartlyComposited(b.width, b.height, r, islands.map { it.rect }, inset, pixels)) return true
        return islands.any { IslandComposite.reachSeam(b.width, b.height, it.rect, it.reach, inset, pixels) }
    }

    /** What [command] prints, run as adb's shell. */
    private fun shell(command: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    private fun screenshot(): Bitmap {
        val b = instrumentation.uiAutomation.takeScreenshot() ?: throw IllegalStateException("no screenshot")
        return if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false).also { b.recycle() } else b
    }

    /**
     * Sends [event] of a tap as if the finger had lifted [TAP_MS] after it landed. Stamped when it's sent, the lift comes after the app is
     * done with the landing: 409 ms on a busy emulator, a long press to Android, and the tapped graph said nothing (#4414's run).
     */
    private fun sendQuick(event: MotionEvent) {
        val at = if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            event.downTime + TAP_MS
        } else {
            event.eventTime
        }
        val timed = MotionEvent.obtain(event.downTime, at, event.action, event.x, event.y, 0).apply { source = event.source }
        try { instrumentation.sendPointerSync(timed) } finally { timed.recycle() }
    }

    /**
     * Has HA's page run the probe (it polls the control server, parity-extension's content.js); waits up to 10 s. With
     * [moreInfo], the reference opens the dialog. A passive hand-off only reads it and stops polling at [deadline].
     */
    private fun webProbe(
        control: String, freeze: Boolean, moreInfo: String? = null, dialogKind: String? = null,
        toast: Boolean = false, popup: Boolean = false, frameMark: Boolean = false, deadline: Long = Long.MAX_VALUE,
        cardTap: Boolean = false, chartsInView: Boolean = false, energyCompare: Boolean = false,
        chromeAction: Boolean = true,
    ): JSONObject? {
        if (SystemClock.elapsedRealtime() >= deadline) return null
        val ask = JSONObject().put("freeze", freeze).apply {
            if (moreInfo != null) put("moreInfo", moreInfo)
            if (dialogKind != null) put("dialogKind", dialogKind)
            if (toast) put("toast", true)
            if (popup) put("popup", true)
            if (frameMark) put("frameMark", true)
            if (cardTap) put("cardTap", true)
            if (chartsInView) put("chartsInView", true)
            if (energyCompare) put("energyCompare", true)
            if (!chromeAction) put("chromeAction", false)
        }
        val id = JSONObject(http("POST", "$control/probe/request", ask.toString().toByteArray())).getString("id")
        val until = minOf(deadline, SystemClock.elapsedRealtime() + 10_000)
        while (SystemClock.elapsedRealtime() < until) {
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

        /** How long a tap's finger is down ([sendQuick]). */
        const val TAP_MS = 60L

        /** HA's page on GeckoView's software 2D canvas (see where the engine is made). */
        val GECKO_PREFS: Map<String, Any> = mapOf("gfx.canvas.accelerated" to false)

        /** The least a web screen waits before it can be captured, whatever its flags say. */
        const val WEB_SETTLE_MS = 5_000L

        /** How long a screen of another HA release waits for Vitro's strings of its frontend build (#2882). */
        const val STRINGS_WAIT_MS = 20_000L

        /**
         * How long a transition screen's states before hold after the cards are in, before the change: HA's page and
         * Vitro both draw a state within a frame or two of it arriving, and the icons and fonts the first draw asked
         * for are in by then, so what the change replaces was drawn.
         */
        const val TRANSITION_HOLD_MS = 2_000L

        /**
         * How long a screen waits for its islands to be in ([waitForIslands]): CI's took over 20 s to draw on a full
         * screen, and a busy emulator's over 40 s (0 of 10 after 40 s, #1379). Never past the screen's budget less
         * [ISLAND_CAPTURE_RESERVE_MS], kept for the capture, but at least [ISLAND_MIN_WAIT_MS].
         */
        const val ISLAND_WAIT_MS = 60_000L
        const val ISLAND_CAPTURE_RESERVE_MS = 20_000L
        const val ISLAND_MIN_WAIT_MS = 10_000L

        /** How long islands that are otherwise in may keep changing on the screen (an animation) before the capture. */
        const val ISLAND_HOLD_MS = 5_000L

        /** How long an island whose page is done may stay one flat fill before it counts as drawing nothing. */
        const val ISLAND_EMPTY_MS = 5_000L

        /** How long drawn islands wait for a report from any island page before the pixels alone decide. */
        const val ISLAND_UNREPORTED_MS = 10_000L

        /** About one island wait pass on CI's busy emulator (a whole-canvas screenshot, up to ~2.5 s, and the 500 ms sleep). */
        const val ISLAND_PASS_MS = 3_000L

        /** How long a Vitro screenshot waits for a fresh frame (awaitFrame) before the round counts as not settled. */
        const val FRAME_WAIT_MS = 5_000L

        /** How long a Vitro capture no frame followed waits for one after a forced layout pass. */
        const val UNFRAMED_WAIT_MS = 15_000L
        /** Frame waits in a row that time out before the capture loop calls the screen unframed. */
        const val NO_FRAME_ROUNDS = 3
    }
}
