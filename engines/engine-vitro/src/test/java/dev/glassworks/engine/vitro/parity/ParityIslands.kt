/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.IslandNode
import dev.glassworks.engine.vitro.RecordingPage
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.HassRegistries
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration
import kotlin.concurrent.thread

/**
 * Islands drawn for real in the parity harness. A case with `"islands": true` gets every pinned community card's
 * script as a Lovelace resource (tools/vitro-parity/cards.json, from the card cache), so the compat rule sends its
 * cards to islands as on a panel; each island's page, served by Vitro's own island server and bridge, is drawn by
 * headless Chromium (src/test/js/island-shot.mjs) at the island's width and the frame's density, and the shot is laid
 * over Vitro's render where the island sits. What HA draws for such a card in its container, with card_mod and a
 * theme, is then compared with what the panel shows, not with a native stand-in.
 *
 * Needs node, the parity tools' Chromium (`npm ci --prefix tools/vitro-parity`) and the pinned cards
 * (`python3 tools/vitro-parity/cards.py fetch`): CI's vitro-parity-generated job (which runs the island cases) has them and sets GW_VITRO_ISLAND_E2E=1. Without it an
 * islands case is reported, not drawn (see [available]).
 *
 * Touches: loopback servers (the island server; the fixture server answers /hacsfiles/ from the card cache) and a
 * throwaway headless Chromium.
 */
object ParityIslands {
    /** Whether islands can be drawn here: GW_VITRO_ISLAND_E2E=1 (CI's vitro-parity-generated job), or -PvitroParityIslands=true. */
    val available: Boolean get() = System.getenv("GW_VITRO_ISLAND_E2E") == "1" || System.getProperty("vitro.parity.islands") == "true"

    const val TOKEN = "made-up-parity-island-token"

    private val pins: List<Triple<String, String, String>> by lazy {
        val cards = JSONObject(File(RepoFiles.root, "tools/vitro-parity/cards.json").readText()).getJSONArray("cards")
        (0 until cards.length()).map { cards.getJSONObject(it) }.filter { !it.optBoolean("on_demand") }
            .map { Triple(it.getString("name"), it.getString("version"), it.getString("main")) }
    }

    private val cache: File by lazy {
        File(System.getenv("GW_PERF_CACHE") ?: File(System.getProperty("user.home"), ".cache/glassworks-perf").path, "cards")
    }

    /**
     * Every pinned card as HACS registers it, card-mod included: the Lovelace resources HA's page had when the
     * references were captured (the fake HA lists the same, tools/vitro-parity/cards.py `resources`). So a ported card
     * whose only fallback is its card_mod goes to its island here, as on a panel where card-mod is a resource; on one
     * without, HA ignores card_mod and the card stays native (`CardVerdict.inIsland`).
     */
    val resources: List<LovelaceResource> by lazy {
        pins.map { (name, version, main) -> LovelaceResource("/hacsfiles/$name/$main?hacstag=$version", "module") }
    }

    /** A pinned card's file under /hacsfiles/<name>/<file>, from the card cache; null for anything else. */
    fun cardFile(path: String): File? {
        val parts = path.removePrefix("/hacsfiles/").split('/', limit = 2)
        if (parts.size != 2 || ".." in parts[1]) return null
        val pin = pins.firstOrNull { it.first == parts[0] } ?: return null
        return File(cache, "${pin.first}-${pin.second}/${parts[1]}").takeIf { it.isFile }
    }

    fun server(haBase: String) = VitroIslandServer(session = { haBase to TOKEN })

    /**
     * The registries an island page gets as `hass.entities`, `devices`, `areas` and `floors`: what HA's page had for the
     * case's entities (the reference's display block, [display]), built as HaDashboardClient builds them from HA's
     * answers ([HassRegistries.build]) and as VitroEngine hands them to an island on a panel. Bubble Card shows a
     * sensor's state at the registry's display precision ("21.4 °C" for 21.42), and Mushroom names entities from it.
     */
    fun registries(display: JSONObject?): JSONObject = HassRegistries.build(
        mapOf(
            HassRegistries.Kind.ENTITIES to JSONObject().put("entities", display?.optJSONArray("entities") ?: JSONArray()),
            HassRegistries.Kind.DEVICES to display?.optJSONArray("devices"),
            HassRegistries.Kind.AREAS to display?.optJSONArray("areas"),
            HassRegistries.Kind.FLOORS to display?.optJSONArray("floors"),
        ),
    )

    /**
     * HA's own Roboto (the pinned frontend's `static/fonts/roboto`): the font an island page draws in by default,
     * Android's system sans on a panel. Headless Chromium on a desk or CI has none, so island-shot.mjs adds these faces
     * as capture.mjs adds them to HA's page, and also under the families Android aliases to its sans (Arial, Helvetica,
     * …: tools/vitro-parity/lib/panel-fonts.mjs). From the cache, else fetched and checked by frontend_pin.py (once per
     * cache); null when that fails, and the island draws in Chromium's own sans.
     */
    private val roboto: File? by lazy {
        fun fonts(dir: File) = File(dir, "static/fonts/roboto").takeIf { File(it, "Roboto-Regular.woff2").isFile }
        cache.parentFile.listFiles { f -> f.isDirectory && f.name.startsWith("hass_frontend-") }
            ?.sortedByDescending { it.name }
            ?.firstNotNullOfOrNull { fonts(File(it, "hass_frontend")) }
            ?: runCatching {
                val p = ProcessBuilder(System.getenv("PYTHON") ?: "python3", File(RepoFiles.root, "tools/vitro-parity/frontend_pin.py").path)
                    .redirectErrorStream(true).start()
                val path = p.inputStream.bufferedReader().readText().trim().lines().lastOrNull().orEmpty()
                if (p.waitFor(300, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0) fonts(File(path)) else null
            }.getOrNull()
    }

    fun page(activity: Activity): RecordingPage = RecordingPage(activity)

    private fun urlOf(card: WebIslandCardView): String =
        WebIslandCardView::class.java.getDeclaredField("islandUrl").apply { isAccessible = true }.get(card) as String

    /**
     * Persistent `island-shot.mjs --worker` process: launches headless Chromium once per JVM and reuses it with a
     * fresh browser context per island, avoiding ~200+ cold browser launches per parity shard. Killed and restarted
     * automatically if a job stalls or the process exits.
     */
    private class ShotWorker(node: String) {
        val process: Process = ProcessBuilder(
            node, File(RepoFiles.root, "engines/engine-vitro/src/test/js/island-shot.mjs").path, "--worker",
        ).start()
        val stdin = process.outputStream.bufferedWriter()
        val stdout = process.inputStream.bufferedReader()
        val stderr = StringBuffer()
        private val stderrReader = thread(isDaemon = true, name = "island-shot-stderr") {
            runCatching {
                process.errorStream.bufferedReader().forEachLine { line ->
                    if (stderr.length < 4000) stderr.append(line).append('\n')
                }
            }
        }

        fun close() {
            runCatching { stdin.close() }
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                IslandNode.killDescendants(process)
                process.destroyForcibly()
            }
        }
    }

    private val workerLock = Any()
    @Volatile private var worker: ShotWorker? = null
    @Volatile private var shutdownRegistered = false

    private fun resetWorker() {
        synchronized(workerLock) {
            worker?.close()
            worker = null
        }
    }

    private fun runShotJob(node: String, payload: String): Pair<Int, String> {
        synchronized(workerLock) {
            if (!shutdownRegistered) {
                shutdownRegistered = true
                Runtime.getRuntime().addShutdownHook(Thread { resetWorker() })
            }
            var w = worker
            if (w == null || !w.process.isAlive) {
                w?.close()
                w = ShotWorker(node)
                worker = w
            }
            return try {
                w.stdin.write(payload)
                w.stdin.newLine()
                w.stdin.flush()
                val line = w.stdout.readLine()
                    ?: error("island-shot.mjs --worker exited unexpectedly (${w.stderr.toString().trim().take(400)})")
                val env = JSONObject(line)
                val failed = env.optInt("failed", 0)
                val arr = env.optJSONArray("lines") ?: JSONArray()
                val lines = (0 until arr.length()).joinToString("\n") { arr.getString(it) }
                (if (failed == 0) 0 else 1) to lines
            } catch (t: Throwable) {
                w.close()
                worker = null
                throw t
            }
        }
    }

    /**
     * Draws every island under [root] in Chromium while the main looper keeps turning (the bridge posts to it: states
     * go out, the page's height comes back and the island resizes), then runs [relayout] and lays the shots over
     * [bitmap]'s islands. Returns what went wrong, or null. [nowMs] is the instant HA's page was frozen at (the reference's
     * "now"): each island page's clock stands still there too, so a relative time ("35 minutes ago") reads as HA's did.
     */
    fun shoot(root: View, density: Float, dark: Boolean, relayout: () -> Unit, bitmapAfter: () -> Bitmap, texts: MutableMap<View, String> = HashMap(), nowMs: Long? = null): Pair<Bitmap?, String?> {
        val islands = ParityViews.all(root).filterIsInstance<WebIslandCardView>().filter { it.isShown && it.width > 0 }.toList()
        // None shown (a conditional that hides its island, a card the compat rule kept native): Vitro's render as it
        // is, which the comparison then judges against HA's.
        if (islands.isEmpty()) return bitmapAfter() to null
        val node = IslandNode.find() ?: return null to "node isn't installed"
        val out = java.nio.file.Files.createTempDirectory("parity-islands").toFile()
        try {
            val jobs = JSONArray()
            islands.forEachIndexed { i, island ->
                jobs.put(JSONObject().put("name", "island-$i").put("url", urlOf(island)).put("width", island.width / density.toDouble())
                    .put("density", density.toDouble()).put("dark", dark).put("png", File(out, "island-$i.png").path)
                    .apply { if (nowMs != null) put("now", nowMs) })
            }
            val payload = JSONObject().put("islands", jobs).put("timeZone", java.util.TimeZone.getDefault().id)
                .apply { roboto?.let { put("roboto", it.path) } }.toString()
            var result: Pair<Int, String>? = null
            var failure: Throwable? = null
            val runner = thread {
                try { result = runShotJob(node, payload) }
                catch (t: Throwable) { failure = t }
            }
            // The main looper keeps time with the wall clock while Chromium draws: the bridge's timers (its ping) fire
            // when they would on a panel, not twice as often.
            var last = System.nanoTime()
            val deadline = last + 120_000_000_000L
            while (runner.isAlive) {
                if (System.nanoTime() > deadline) {
                    resetWorker()
                    runner.join(5_000)
                    return null to "island-shot.mjs --worker didn't finish in 120 s"
                }
                Thread.sleep(25)
                val now = System.nanoTime()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofNanos(now - last))
                last = now
            }
            failure?.let { return null to "island-shot.mjs: ${it.message}" }
            val (code, log) = result!!
            if (code != 0) return null to "island-shot.mjs exited $code: ${log.take(600)}"
            // The text each island's card shows, for the text check.
            val shown = log.lines().filter { it.startsWith("{") }.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.associateBy { it.optString("name") }
            islands.forEachIndexed { i, island -> shown["island-$i"]?.optString("text")?.let { texts[island] = it } }
            // The heights the pages sent over the bridge: the islands' new sizes, then the render again.
            shadowOf(Looper.getMainLooper()).idle()
            relayout()
            val bmp = bitmapAfter()
            val canvas = Canvas(bmp)
            islands.forEachIndexed { i, island ->
                val png = File(out, "island-$i.png")
                // the card drew nothing in its island page: nothing to lay over
                if (!png.isFile && shown["island-$i"]?.optBoolean("empty") == true) return@forEachIndexed
                if (!png.isFile) return null to "island $i: no shot (${log.lines().firstOrNull { "island-$i" in it }.orEmpty().take(300)})"
                val shot = BitmapFactory.decodeFile(png.path) ?: return null to "island $i: unreadable shot"
                val (x, y) = ParityViews.offsetIn(root, island)
                // The shot is the page at the island's width: its height is what the page told the island.
                val h = minOf(island.height, shot.height)
                // As faded as Vitro draws it: the island and every container above it (a stack's card_mod opacity).
                var alpha = 1f
                var v: View? = island
                while (v != null && v !== root) { alpha *= v.alpha; v = v.parent as? View }
                val paint = android.graphics.Paint().apply { this.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt() }
                canvas.drawBitmap(shot, Rect(0, 0, minOf(shot.width, island.width), h), Rect(x.toInt(), y.toInt(), x.toInt() + minOf(shot.width, island.width), y.toInt() + h), paint)
            }
            return bmp to null
        } finally {
            out.deleteRecursively()
        }
    }
}
