/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import dev.glassworks.engine.vitro.device.IslandMiss
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The device parity run's comparison, and Vitro's visual gate (tools/vitro-parity/device.mjs draws the screens on an
 * emulator): every card, at each of the run's card widths, as HA's frontend draws it in GeckoView against Vitro's
 * render on the same emulator, with [ParityDiff]'s pixels and [ParityGates]' strict gates: ink share, the visible text
 * exactly, each text run's weight and width, the worst ink square's shape, and the card's size.
 *
 *   ./gradlew :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' -PvitroDeviceParity=<device.mjs --out>
 *
 * Writes build/reports/vitro-parity-device/index.html (report.md, report.json). Fails on a card the run couldn't draw
 * or compare, and on a difference the known list ([DeviceKnown], `device-known.json`) doesn't hold: a check that fails
 * for a card at a width where the list names no issue for it. A listed check that passes by a clear margin now is stale:
 * reported, and failed only for a pull request's own cases (`-PvitroDeviceAffected=<file>`, affected.py's). Its
 * `-PvitroDeviceKnownPrune=true` drops the stale checks from the list; `-PvitroDeviceKnownUpdate=true` rewrites the list
 * from the run. Skipped without `-PvitroDeviceParity`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityReportTest {
    private val corpus = File(RepoFiles.root, "engines/engine-vitro/src/test/parity")

    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    private fun crop(px: IntArray, w: Int, h: Int, x: Int, y: Int, cw: Int, ch: Int): IntArray {
        val fill = px[(y.coerceIn(0, h - 1)) * w + x.coerceIn(0, w - 1)]
        return IntArray(cw * ch) { i ->
            val xx = x + i % cw; val yy = y + i / cw
            if (xx in 0 until w && yy in 0 until h) px[yy * w + xx] else fill
        }
    }

    private fun bitmap(px: IntArray, w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }

    /** A card's gates, in numbers. */
    data class Gates(
        val pixel: Double, val ink: Double, val region: Double, val ssim: Double,
        /** Worst weight and width ratio − 1 among runs with the same visible text, and the run it is. */
        val weight: Double?, val weightText: String?, val width: Double?, val widthText: String?,
        val textProblems: List<String>, val size: Double?,
        /** The weight gate for [weightText]'s run: wider for a run of a few glyphs ([weightTolerance]). */
        val weightTol: Double = ParityGates.MAX_WEIGHT,
        /**
         * Whether some of the card's text went unweighed: on another section's card or under its spill ([NeighbourSpill]).
         * Its weight and width are then neither a pass nor a fail where it isn't measured: a check a run did measure
         * still fails, but neither passes by a clear margin, so a known entry for them is never stale until a clean
         * capture weighs every run.
         */
        val unmeasured: Boolean = false,
        /** Named chrome region checks (#2122): worst position/size offset (CSS px), worst interior colour Δ (YIQ), missing regions. */
        val chromePos: Double? = null,
        val chromePosName: String? = null,
        val chromeColor: Double? = null,
        val chromeColorName: String? = null,
        val chromeMissing: List<String> = emptyList(),
        /** How much further one side's ink runs past the card than the other's, past the crop's margin, device px ([CardOverflow]). */
        val overflow: Double? = null,
        val overflowSide: String? = null,
        /** How far the worst fill's color is from any the other side has near it ([StrayColor]). */
        val stray: Double = 0.0,
        /** The width gate at the run's density ([ParityGates.widthTolerance]). */
        val widthTol: Double = ParityGates.MAX_WIDTH,
        val colorsChecked: Int = 0,
        val fadedNotChecked: Int = 0,
        val fragmentsChecked: Int = 0,
        val fragmentsNotChecked: Int = 0,
        val fill: FlatArea.Fill? = null,
    ) {
        // A one-pixel alignment retry can change the window score but cannot excuse a different flat fill.
        val regionScore get() = max(region, fill?.score ?: 0.0)

        fun failures(): List<String> = buildList {
            if (ink > ParityGates.MAX_INK_SHARE) add("ink ${pct(ink)}")
            if (ssim < ParityGates.MIN_SSIM) add("shape SSIM ${f2(ssim)}")
            if (regionScore > ParityGates.MAX_REGION) {
                val area = fill?.takeIf { it.score > ParityGates.MAX_REGION }
                add("region color Δ${f2(regionScore)}" + if (area == null) "" else " (flat fill $area)")
            }
            if (strayAlone()) add("stray color Δ${f2(stray)}")
            if (weight != null && abs(weight) > weightTol) add("weight ${signed(weight)} (“${weightText?.take(30)}”)" + if (weightTol > ParityGates.MAX_WEIGHT) ", past its ±${pct(weightTol)}" else "")
            if (width != null && abs(width) > widthTol) add("width ${signed(width)} (“${widthText?.take(30)}”)")
            if (textProblems.isNotEmpty()) add("text: ${textProblems.size}")
            // `this@Gates`: inside buildList a bare `size` is the list's own (it once read "size Δ3.0 px" for a card
            // with three other failures).
            val size = this@Gates.size
            if (size != null && size > 2.0) add("size Δ${f1(size)} px")
            if (chromeMissing.isNotEmpty()) add("chrome missing: ${chromeMissing.joinToString()}")
            if (chromePos != null && chromePos > ParityGates.MAX_CHROME_POS) add("chrome pos Δ${f1(chromePos)} px (${chromePosName ?: "chrome"})")
            if (chromeColor != null && chromeColor > ParityGates.MAX_CHROME_COLOR) add("chrome color Δ${f2(chromeColor)} (${chromeColorName ?: "chrome"})")
            if (overflow != null && overflow > ParityGates.MAX_OVERFLOW_PX) add("overflow Δ${f1(overflow)} device px (${overflowSide ?: "a side"})")
        }

        /**
         * Whether a fill's color is one the other side lacks, where the region color doesn't say so already: `stray` sees
         * what a 16 px square's mean can't, and one wrong color is one check, under one name in device-known.json.
         */
        private fun strayAlone(margin: Double = 1.0): Boolean = stray > StrayColor.LIMIT * margin && regionScore <= ParityGates.MAX_REGION

        /**
         * The failing checks by name ([DeviceKnown]'s and report_issues.py's): one per gate, text by kind. With [clear],
         * only a gate passed by [CLEAR_MARGIN] (used as the ceiling for `"level": "borderline"` entries in
         * device-known.json, and to word regression failures); the text checks are exact either way.
         */
        fun checks(clear: Boolean = false): Set<String> = buildSet {
            val m = if (clear) CLEAR_MARGIN else 1.0
            if (ink > ParityGates.MAX_INK_SHARE * m) add("ink")
            if (ssim < ParityGates.MIN_SSIM - (m - 1) * (1 - ParityGates.MIN_SSIM)) add("shape")
            if (regionScore > ParityGates.MAX_REGION * m) add("region")
            if (strayAlone(m)) add("stray")
            if (weight != null && abs(weight) > weightTol * m) add("weight")
            if (width != null && abs(width) > widthTol * m) add("width")
            val size = this@Gates.size
            if (size != null && size > 2.0 * m) add("size")
            if (chromeMissing.isNotEmpty() || (chromePos != null && chromePos > ParityGates.MAX_CHROME_POS * m)) add("chrome-pos")
            if (chromeColor != null && chromeColor > ParityGates.MAX_CHROME_COLOR * m) add("chrome-color")
            if (overflow != null && overflow > ParityGates.MAX_OVERFLOW_PX * m) add("overflow")
            textProblems.forEach { add(textCheck(it)) }
        }

        /**
         * Whether [check] passes by a clear margin ([CLEAR_MARGIN]: ink at most 11.5%, SSIM at least 0.65, a region
         * under Δ 0.038, weight and width within their gate over 1.3, size under 1.54 px, chrome-pos under 1.54 px,
         * chrome-color under Δ 0.038), so a known entry dropped for it can't fail the next run by landing on the gate's
         * other side. Text is exact: it passes when the card shows none of that kind. A weight or width no run measured
         * passes only when the texts match (else the runs weren't compared at all), and never on a capture that left
         * some of the card's text unweighed ([unmeasured]): it wasn't measured.
         */
        fun clearlyPasses(check: String): Boolean = when (check) {
            "ink" -> ink <= ParityGates.MAX_INK_SHARE / CLEAR_MARGIN
            "shape" -> ssim >= ParityGates.MIN_SSIM + (CLEAR_MARGIN - 1) * (1 - ParityGates.MIN_SSIM)
            "region" -> regionScore <= ParityGates.MAX_REGION / CLEAR_MARGIN
            "stray" -> stray <= StrayColor.LIMIT / CLEAR_MARGIN
            "weight" -> !unmeasured && (weight?.let { abs(it) <= weightTol / CLEAR_MARGIN } ?: textProblems.isEmpty())
            "width" -> !unmeasured && (width?.let { abs(it) <= widthTol / CLEAR_MARGIN } ?: textProblems.isEmpty())
            "size" -> this@Gates.size.let { it != null && it <= 2.0 / CLEAR_MARGIN }
            "chrome-pos" -> chromeMissing.isEmpty() && (chromePos == null || chromePos <= ParityGates.MAX_CHROME_POS / CLEAR_MARGIN)
            "chrome-color" -> chromeColor == null || chromeColor <= ParityGates.MAX_CHROME_COLOR / CLEAR_MARGIN
            "overflow" -> overflow == null || overflow <= ParityGates.MAX_OVERFLOW_PX / CLEAR_MARGIN
            else -> textProblems.none { textCheck(it) == check }
        }

        fun json() = JSONObject().put("pixel", pixel).put("ink", ink).put("region", regionScore).put("ssim", ssim).put("stray", stray)
            .put("weight", weight ?: JSONObject.NULL).put("weightText", weightText ?: JSONObject.NULL).put("weightTol", weightTol)
            .put("width", width ?: JSONObject.NULL).put("widthText", widthText ?: JSONObject.NULL)
            .put("textProblems", JSONArray(textProblems)).put("size", size ?: JSONObject.NULL).put("fails", JSONArray(failures()))
            .put("unmeasured", unmeasured)
            .put("colorsChecked", colorsChecked).put("fadedNotChecked", fadedNotChecked)
            .put("fragmentsChecked", fragmentsChecked).put("fragmentsNotChecked", fragmentsNotChecked)
            .apply {
                if (chromePos != null) put("chromePos", chromePos).put("chromePosName", chromePosName ?: JSONObject.NULL)
                if (chromeColor != null) put("chromeColor", chromeColor).put("chromeColorName", chromeColorName ?: JSONObject.NULL)
                if (chromeMissing.isNotEmpty()) put("chromeMissing", JSONArray(chromeMissing))
                if (overflow != null) put("overflow", overflow).put("overflowSide", overflowSide ?: JSONObject.NULL)
            }
    }

    data class Card(
        val case: String,
        /** The card's width, CSS px, or null for a whole view drawn on the canvas. */
        val width: Int?,
        val batch: String, val gates: Gates?, val image: String?, val notes: List<String>, val error: String? = null,
        /** A difference the gates can't score: a card one side draws and the other doesn't, or a different slot count. */
        val finding: String? = null,
        /**
         * Why the card's capture is a moment, not its look (it moved between the last two screenshots, or its island drew
         * nothing where HA's card shows more): reported, not judged.
         */
        val unsettled: String? = null,
        /** A More Info case's dialog (its screen's `more_info`): HA's dialog against Vitro's sheet, at no card width. */
        val dialog: Boolean = false,
        /** The most of any of its slots' crops other cards' content covers, left out of its score ([NeighbourSpill]). */
        val covered: Double = 0.0,
        /** What its islands' pages reported and what Vitro showed them in at the capture ([IslandFrames], #1721). */
        val islandFrames: String? = null,
        /** Viewport profile (`phone`, `narrow`, `compact`, `wide`) for a panel or bottom-sheet screen (#2122), or null on default canvas. */
        val viewport: String? = null,
        /** Set when all it fails is a part of it drawn one device px from HA's place ([PixelShift]). */
        val shift: PixelShift.Accepted? = null,
        /** Whether another run would meet every reason of [unsettled] again, so it only warns, also on a pull request's own case. */
        val onlyWarns: Boolean = false,
    ) {
        /** Where it was drawn, as reports and device-known.json key it: `phone`/`narrow`/`compact`/`wide`, `w320`, `view`, or `dialog`. */
        val unit: String get() = viewport ?: if (dialog) DIALOG else widthKey(width)

        val key: String get() = "$unit/$case"

        /** What fails: the gates' failures and [finding]. */
        val fails: List<String> get() = listOfNotNull(finding) + gates?.failures().orEmpty()

        /** The failing checks by name ([Gates.checks], and `cards` for [finding]). */
        val checks: Set<String> get() = (if (finding != null) setOf("cards") else emptySet()) + gates?.checks().orEmpty()

        /** [checks], of a gate passed by a clear margin only ([Gates.checks]). */
        val clearChecks: Set<String> get() = (if (finding != null) setOf("cards") else emptySet()) + gates?.checks(clear = true).orEmpty()

        /** Whether [check] passes by a clear margin ([Gates.clearlyPasses]); a card with no gates (nothing compared) passes none. */
        fun clearlyPasses(check: String): Boolean =
            if (check == "cards") finding == null && gates != null else gates?.clearlyPasses(check) ?: false

        /** The checks this capture couldn't measure whole ([Gates.unmeasured]): a known entry for them stays as it is. */
        val unmeasured: Set<String> get() = if (gates?.unmeasured == true) setOf("weight", "width") else emptySet()
    }

    @Test
    fun report() {
        val dirName = System.getProperty("vitro.device.dir")
        assumeTrue("no -PvitroDeviceParity: tools/vitro-parity/device.sh runs this after the emulator", dirName != null)
        val dir = File(dirName!!)
        val outDir = (System.getProperty("vitro.device.report")?.let(::File) ?: File(RepoFiles.root, "engines/engine-vitro/build/reports/vitro-parity-device")).apply { mkdirs() }
        val knownFile = System.getProperty("vitro.device.known")?.takeIf { it.isNotBlank() }?.let(::File) ?: File(corpus, "device-known.json")
        judge(dir, outDir, knownFile, System.getProperty("vitro.device.affected")?.takeIf { it.isNotBlank() })
    }

    /**
     * The spot check on reused pictures of HA's page (tools/vitro-parity/lib/reusecheck.mjs): each one against a fresh one
     * of the same screen, with the same gates and no known list. That script reads the rows and says what they mean, so
     * nothing here fails for them, and they never land in a `report.json`, where the issue reporter would take them for
     * Vitro's differences.
     */
    @Test
    fun reusedPictures() {
        val dir = System.getProperty("vitro.device.dir")?.let { File(it, "reuse-check") }
        assumeTrue("this run reused no picture", dir != null && File(dir, "run-check.json").isFile)
        val out = File(dir, "out").apply { deleteRecursively(); mkdirs() }
        try {
            judge(dir!!, out, File(out, "no-known-list.json"), null)
        } catch (e: AssertionError) {
            println("The reused pictures' spot check: ${e.message?.lineSequence()?.firstOrNull()}")
        }
        check(File(out, "report.json").renameTo(File(dir, "verdicts.json"))) { "the spot check left no verdicts" }
    }

    private fun judge(dir: File, outDir: File, knownFile: File, affectedPath: String?) {
        val known = DeviceKnown(knownFile)
        val caseIds = File(corpus, "corpus").listFiles().orEmpty().filter { it.name.endsWith(".json") }.map { it.name.removeSuffix(".json") }.toSet()
        // The list itself first: an entry without an issue, for a retired case or a width the run doesn't draw would
        // never be checked again.
        val errors = ArrayList<String>(known.problems(caseIds))
        val cards = ArrayList<Card>()
        val skipped = LinkedHashMap<String, String>()
        val failed = LinkedHashMap<String, String>()
        // What the app's log said when a card failed alone (device.mjs: its last crash, kill and error lines).
        val failedLog = HashMap<String, String>()
        // The screens this run drew: the ones its shards' manifests list (an output folder can hold an older run's).
        val drawn = HashSet<String>()
        // Cards the run gave up settling (device.mjs: a screen Vitro hands to HA's frontend whose log named no card, once
        // its halvings were spent): each card-width is listed unsettled, not judged.
        val unsettled = ArrayList<Card>()
        // The screens drawn again because the emulator's adb connection dropped while they drew (device.mjs, #1691).
        val adbRedrawn = LinkedHashMap<String, String>()
        dir.listFiles().orEmpty().filter { it.name.startsWith("run-") && it.name.endsWith(".json") }.forEach { f ->
            val o = JSONObject(f.readText())
            // device.mjs writes its summary before it throws a heap failure (#2014): that run stopped, whatever it drew.
            o.optString("heapError").takeIf { it.isNotBlank() }?.let { errors += "${f.name}: the run stopped on the emulator's heap: $it" }
            o.optJSONObject("screenMs")?.keys()?.forEach { drawn += it }
            o.optJSONObject("skipped")?.let { s -> s.keys().forEach { skipped[it] = s.getString(it) } }
            o.optJSONObject("adb")?.let { s -> s.keys().forEach { adbRedrawn[it] = adbRedrawNote(s.getJSONObject(it)) ?: "" } }
            o.optJSONObject("unsettled")?.let { s ->
                s.keys().forEach { id ->
                    val u = s.getJSONObject(id)
                    val widths = u.optJSONArray("widths")?.let { a -> (0 until a.length()).map { a.getInt(it) } } ?: listOf(null)
                    widths.forEach { w -> unsettled += Card(id, w, u.optString("batch"), null, null, emptyList(), unsettled = u.optString("why")) }
                }
            }
            o.optJSONObject("failures")?.let { s ->
                s.keys().forEach {
                    val f = s.getJSONObject(it)
                    failed[it] = f.optString("why") + if (f.optInt("attempts") > 1) " (${f.optInt("attempts")} attempts)" else ""
                    f.optString("log").takeIf { l -> l.isNotBlank() }?.let { l -> failedLog[it] = l }
                }
            }
        }
        // Judged only with its run's summary (#2945): drawn screens and no `run-*-of-*.json` are a draw that never finished
        // (device.sh's draw timeout killed it), and nothing in the folder may pass as judged.
        incompleteRun(
            manifests = dir.listFiles().orEmpty().count { it.name.startsWith("run-") && it.name.endsWith(".json") },
            batches = dir.listFiles().orEmpty().count { File(it, "batch.json").isFile },
            drawn = drawn.size,
        )?.let { errors += it }
        // A shard's plan without its summary (#2945): its draw never finished, whatever an earlier run or another shard left.
        errors += unfinishedShards(dir)
        // device.mjs lists a screen as drawn only once its batch.json is written: one listed without it is a folder that
        // lost what the run drew, never a screen to leave unjudged (Codacy on #2947).
        missingScreens(dir, drawn)?.let { errors += it }
        val screens = dir.listFiles().orEmpty().filter { File(it, "batch.json").isFile && it.name in drawn }.sortedBy { it.name }
        // Several screens at once, each with lists of its own, joined below in the screens' order.
        val judged = InOrder.map(screens, SCREENS_AT_ONCE) { b ->
            val cards = ArrayList<Card>()
            val skipped = LinkedHashMap<String, String>()
            val images = ArrayList<Pair<File, File>>()
            val batch = JSONObject(File(b, "batch.json").readText())
            val web = JSONObject(File(b, "web.json").readText())
            val vit = JSONObject(File(b, "vitro.json").readText())
            // Each island page's last report (device.mjs), for a failing card's line ([IslandFrames]); none without islands.
            val islandStates = File(b, "islands.json").takeIf { it.isFile }?.let { JSONObject(it.readText()) }
            val wb = File(b, "web.png").takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
            val vb = File(b, "vitro.png").takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
            val dialog = batch.has("more_info") || batch.has("dialog")
            val isActionDialog = batch.has("dialog") && !batch.has("more_info")
            val wantTab = batch.optString("more_info_tab").ifBlank { null }
            val panel = batch.has("panel")
            val toast = batch.has("toast")
            // A pop-up opened over the view (`popup`, #3362): the screen's one slot, as a toast is.
            val popup = batch.has("popup")
            val overlay = if (popup) "pop-up" else "toast"
            val viewport = batch.optString("viewport").ifBlank { null }
            val units = unitsOf(batch)
            // A viewport screen drawn at the wrong wm size (dropped wm size or resize timeout) must never pass silently (#2122).
            viewportSizeError(batch, web, vit, wb?.width ?: 0, wb?.height ?: 0, vb?.width ?: 0, vb?.height ?: 0)?.let { vpErr ->
                units.forEach { (id, width, _) -> cards += Card(id, width, b.name, null, null, emptyList(), error = vpErr, dialog = dialog, viewport = viewport) }
                return@map Screen(cards, skipped, images)
            }
            val wpx = pixels(wb!!); val vpx = pixels(vb!!)
            val density = web.getJSONObject("screen").getDouble("density").toFloat()
            val wd = web.getJSONObject("dump"); val vd = vit.getJSONObject("dump")
            val dpr = wd.optDouble("dpr", density.toDouble())
            val vx = wd.optInt("viewX", 0); val vy = wd.optInt("viewY", 0)
            fun webPx(o: JSONObject) = intArrayOf(WebPx.of(o.getDouble("x"), dpr) + vx, WebPx.of(o.getDouble("y"), dpr) + vy, WebPx.of(o.getDouble("w"), dpr), WebPx.of(o.getDouble("h"), dpr))
            fun vitroPx(o: JSONObject) = intArrayOf(o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h"))
            val ws = wd.getJSONArray("slots").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            val vs = vd.getJSONArray("slots").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            // Every card's cell on each side, screen px: where another card's content lands ([NeighbourSpill]).
            val webCells = ws.map(::webPx); val vitroCells = vs.map(::vitroPx)
            // Each slot's reach on each screen ([CardOverflow]), measured once: a card's own, and its neighbours', which
            // tell what in its crop another card provably owns ([NeighbourSpill.entering]). A slot is measured with its
            // other screen's slot (the same section's, in order), so both screens agree on whose ink is whose
            // ([CardOverflow.measurePair]); a slot with no partner alone.
            val webToVitro = NeighbourSpill.pairSlots(ws, vs)
            val vitroToWeb = webToVitro.entries.associate { it.value to it.key }
            val reachPairs = HashMap<Int, Pair<CardOverflow.Reach, CardOverflow.Reach>>()
            val alone = HashMap<Pair<Boolean, Int>, CardOverflow.Reach>()
            fun webScreen(j: Int) = CardOverflow.Screen(wpx, wb.width, wb.height, webCells[j], webCells.filterIndexed { k, _ -> k != j })
            fun vitroScreen(j: Int) = CardOverflow.Screen(vpx, vb.width, vb.height, vitroCells[j], vitroCells.filterIndexed { k, _ -> k != j })
            fun pairOf(wj: Int, vj: Int) = reachPairs.getOrPut(wj) { CardOverflow.measurePair(webScreen(wj), vitroScreen(vj)) }
            fun CardOverflow.Screen.alone(web: Boolean, j: Int) = alone.getOrPut(web to j) { CardOverflow.measure(px, w, h, cell, others) }
            fun webReach(j: Int) = webToVitro[j]?.let { pairOf(j, it).first } ?: webScreen(j).alone(true, j)
            fun vitroReach(j: Int) = vitroToWeb[j]?.let { pairOf(it, j).second } ?: vitroScreen(j).alone(false, j)
            for ((id, width, si) in units) {
                // This unit's row: at its width, a More Info case's dialog, or a viewport profile (`phone`/`narrow`/`compact`/`wide`).
                var islandFrames: String? = null
                fun card(gates: Gates?, image: String?, notes: List<String>, error: String? = null, finding: String? = null, unsettled: String? = null, covered: Double = 0.0, shift: PixelShift.Accepted? = null, onlyWarns: Boolean = false) =
                    Card(id, width, b.name, gates, image, notes, error, finding, unsettled, dialog, covered, islandFrames, viewport, shift, onlyWarns)
                val notes = ArrayList<String>()
                if (!web.optBoolean("stable")) notes += "the web render was still moving"
                if (!vit.optBoolean("stable")) notes += "Vitro's render was still moving"
                adbRedrawNote(batch)?.let { notes += it }
                // A calendar the run drew at FullCalendar's other outcome, where HA's grid stopped on this screen (#1453).
                vd.optJSONArray("calendars")?.let { a ->
                    for (k in 0 until a.length()) {
                        val c = a.optJSONObject(k) ?: continue
                        if (!c.optBoolean("held") || (si != null && c.optInt("section") != si)) continue
                        notes += String.format(java.util.Locale.ROOT, "the calendar drawn where HA's grid stopped scrolling: FullCalendar's %s outcome, %.2f px", c.optString("window"), c.optDouble("scroll"))
                    }
                }
                if (!vd.optBoolean("native", true)) {
                    // Not a failure: Vitro's compat rule hands this card's view to HA's frontend on the device, as a
                    // panel would. Listed with the cards the device run doesn't compare.
                    skipped[id] = (if (dialog) "HA's frontend draws its More Info on the device: Vitro hands it over" else
                        "HA's frontend draws it on the device: Vitro's compat rule hands its view over") +
                        (if (ParityCaseRoute.declared(corpus, id) == "native") " (the case says `route: native`)" else "")
                    continue
                }
                // A specific More Info dialog/tab failure (dialog never opened or tab switch failed, #2226) is
                // reported before the generic readiness message so the real cause is never hidden behind a timeout.
                val dialogErrors = listOfNotNull(
                    web.optString("dialogError").takeIf { it.isNotEmpty() },
                    vit.optString("dialogError").takeIf { it.isNotEmpty() },
                )
                if (dialogErrors.isNotEmpty()) {
                    cards += card(null, null, notes, dialogErrors.joinToString("; "))
                    continue
                }
                // A side that never became ready (its budget ran out first) shows nothing to score: its cards couldn't
                // be compared, which fails the run (a card Vitro hands to HA's frontend is the exception, above).
                val unready = listOf("web" to web, "Vitro" to vit).filter { !it.second.optBoolean("ready", true) }
                if (unready.isNotEmpty()) {
                    cards += card(null, null, notes,
                        unready.joinToString { (side, r) -> "the $side side never became ready (${r.optLong("ms")} ms)" })
                    continue
                }
                // A capture that stayed one flat fill though the page held cards, after a redraw (device.mjs): nothing to
                // score, so the card couldn't be compared.
                val blank = listOf("web" to web, "Vitro" to vit).filter { it.second.optBoolean("blank") }
                if (blank.isNotEmpty()) {
                    cards += card(null, null, notes, blank.joinToString { (side, _) -> "the $side capture stayed blank" })
                    continue
                }
                // A chrome screen must actually open and report every surface declared by its case (`chrome`) on BOTH
                // renderers (header, overflow menu, narrow drawer, or docked expanded/collapsed sidebar); two closed
                // dashboards must never compare as a match (#2211).
                chromeSurfaceError(batch, wd, vd, density)?.let { err ->
                    cards += card(null, null, notes, err)
                    continue
                }
                val wIdx = ws.indices.filter { si == null || ws[it].optInt("section") == si }
                val vIdx = vs.indices.filter { si == null || vs[it].optInt("section") == si }
                // HA's More Info in another mode on each side: what each page's dialog saw as it connected (#2884).
                if (dialog && wIdx.isNotEmpty() && vIdx.isNotEmpty()) {
                    dialogModeNote(ws[wIdx[0]], wd, vs[vIdx[0]], vd)?.let { notes += it }
                    videoStateNote(wd, vd)?.let { notes += it }
                }
                islandFrames = IslandFrames.line(vIdx.map { vs[it] }, islandStates, density)
                // Unequal slot counts: the unpaired slots aren't scored below, so the count itself is the finding.
                val slotFinding = if (wIdx.size != vIdx.size) "the web shows ${wIdx.size} card slot(s), Vitro ${vIdx.size}"
                    else CssRect.cornersOnOneSide(wIdx.map { CssRect.cornersOf(ws[it]) }, vIdx.map { CssRect.cornersOf(vs[it]) })
                // A masonry view's columns (each side's slot `column`, in slot order): slots pair up in order, column by
                // column, so a card in another column pairs every card after it with another card, and the gates would
                // score those pairs (CI: ink 99%, SSIM −0.44 for one card a column over). The columns are the finding.
                val columnFinding = masonryColumns(ws, wIdx.filter { !ws[it].optBoolean("badge") }, vs, vIdx.filter { !vs[it].optBoolean("badge") })
                if (wIdx.isEmpty() && vIdx.isEmpty()) {
                    // A More Info dialog, action dialog, toast or pop-up neither side showed: nothing compared, which the run can't let pass.
                    if (dialog) cards += card(null, null, notes, when {
                        isActionDialog -> "neither side opened the dialog"
                        wantTab != null -> "neither side opened the More Info $wantTab tab"
                        else -> "neither side opened the More Info dialog"
                    })
                    else if (toast || popup) cards += card(null, null, notes, "neither side showed the $overlay")
                    else cards += card(null, null, notes + "no card on either side")
                    continue
                }
                // A card one side draws and the other doesn't (HA's "Configuration error" card for a config it refuses,
                // where Vitro draws nothing): a difference to report, not a card the run couldn't compare.
                if (wIdx.isEmpty() || vIdx.isEmpty()) {
                    val only = if (dialog) {
                        when {
                            isActionDialog -> if (wIdx.isEmpty()) "Vitro opens a dialog where HA's dialog didn't open" else "HA opens its dialog and Vitro's dialog didn't open"
                            wantTab != null -> if (wIdx.isEmpty()) "Vitro opens the More Info $wantTab tab where HA's didn't open" else "HA opens the More Info $wantTab tab and Vitro's didn't open"
                            else -> if (wIdx.isEmpty()) "Vitro opens a More Info sheet where HA's dialog didn't open" else "HA opens its More Info dialog and Vitro's sheet didn't open"
                        }
                    } else if (toast || popup) {
                        if (wIdx.isEmpty()) "Vitro shows a $overlay where HA's $overlay didn't show" else "HA shows a $overlay and Vitro's $overlay didn't show"
                    } else if (wIdx.isEmpty()) "Vitro draws a card the web doesn't" else "the web draws a card Vitro doesn't"
                    if (isActionDialog || toast || popup || (dialog && wantTab != null)) cards += card(null, null, notes, error = only)
                    else cards += card(null, null, notes, finding = only)
                    continue
                }
                // A More Info tab case (`more_info_tab`, #2226) must confirm BOTH sides switched to that tab and loaded
                // a real chart/timeline: two unswitched Controls sheets or "Loading history…" placeholders must never match.
                if (dialog && wantTab != null) {
                    val wOk = ws[wIdx[0]].optString("tab") == wantTab
                    val vOk = vs[vIdx[0]].optString("tab") == wantTab
                    if (!wOk || !vOk) {
                        val sides = listOfNotNull("web".takeIf { !wOk }, "Vitro".takeIf { !vOk }).joinToString(" and ")
                        cards += card(null, null, notes, "More Info $wantTab tab didn't open on $sides")
                        continue
                    }
                    if (wantTab == "history") {
                        val wChart = (wd.optJSONArray("charts")?.length() ?: 0) > 0 || ws[wIdx[0]].optBoolean("historyEmpty")
                        val vChart = (vd.optJSONArray("charts")?.length() ?: 0) > 0 || vs[vIdx[0]].optBoolean("historyEmpty")
                        if (!wChart || !vChart) {
                            val sides = listOfNotNull("web".takeIf { !wChart }, "Vitro".takeIf { !vChart }).joinToString(" and ")
                            cards += card(null, null, notes, "More Info history chart didn't load on $sides")
                            continue
                        }
                    }
                }
                // One row per case and width: its slots, worst over them. Save the worst slot's comparison strip
                // (never blindly slot 0 on a multi-slot view) and list any failing slots with their card types.
                var gates: Gates? = null
                // The same gates once each slot's one-px moves are undone ([PixelShift]), and those moves.
                var unshifted: Gates? = null
                val moves = ArrayList<PixelShift.Move>()
                var image: String? = null
                var covered = 0.0
                var worstSlot: SlotCapture? = null
                val failingSlots = ArrayList<Triple<Int, String?, Gates>>()
                // Which slots are another case's card, on each side ([NeighbourSpill.packedNeighbours]): none on a whole view.
                val webNeighbour = NeighbourSpill.packedNeighbours(ws, si); val vitroNeighbour = NeighbourSpill.packedNeighbours(vs, si)
                val webChrome = DeviceTextRuns.chromeRegions(wd, ::webPx)
                val vitroChrome = DeviceTextRuns.chromeRegions(vd, ::vitroPx)
                // The sticky footer is the last slot in a whole Sections view. Only its own text checks
                // should judge its letters, even where they cover a different card (#5147).
                val footer = webChrome.singleOrNull { it.name == "view-footer" }?.box
                val footerText = if (si == null && footer != null && ws.size == vs.size &&
                    !vs.last().optBoolean("island") && ws.last().optInt("section") == -1 && vs.last().optInt("section") == -1 &&
                    webPx(ws.last()).contentEquals(footer) && vitroPx(vs.last()).contentEquals(footer) &&
                    vitroChrome.any { it.name == "view-footer" && it.box.contentEquals(footer) }
                ) {
                    val footerWeb = DeviceTextRuns.read(wd, ws.lastIndex, emptyList(), wb.height, ::webPx)
                    val footerVitro = DeviceTextRuns.read(vd, vs.lastIndex, emptyList(), vb.height, ::vitroPx)
                    ParityGates.matchTexts(footerWeb, footerVitro).filter {
                        it.problems.isEmpty() && it.web.visible.isNotBlank() && ParityGates.samePairedText(it)
                    }.flatMap { listOfNotNull(it.web.box, it.vitro?.box) }.filter { (x, y, w, h) ->
                        x >= footer[0] && y >= footer[1] && x + w <= footer[0] + footer[2] && y + h <= footer[1] + footer[3]
                    }
                } else emptyList()
                val pairCount = minOf(wIdx.size, vIdx.size)
                for ((n, pair) in wIdx.zip(vIdx).withIndex()) {
                    val (wi, vi) = pair
                    val wr = webPx(ws[wi]); val vr = vitroPx(vs[vi])
                    val m = (8 * density).roundToInt()
                    val cw = max(wr[2], vr[2]) + 2 * m; val ch = max(wr[3], vr[3]) + 2 * m
                    val a = crop(wpx, wb.width, wb.height, wr[0] - m, wr[1] - m, cw, ch)
                    val c = crop(vpx, vb.width, vb.height, vr[0] - m, vr[1] - m, cw, ch)
                    val sw = max(1, (cw / density).roundToInt()); val sh = max(1, (ch / density).roundToInt())
                    val ab = bitmap(a, cw, ch); val cb = bitmap(c, cw, ch)
                    // A More Info case's `masks` (CSS px from the dialog's top-left, a negative x from its right edge, as
                    // the host harness reads them from HA's slot: ParityReport), such as HA's Settings and menu buttons were before #2473.
                    // Device px in the crop, where the slot starts at
                    // (m, m); left out of the pixels, the ink and the shape on both sides. Cards keep every pixel.
                    val maskBoxes = if (!dialog && !panel) emptyList() else caseMasks(id).map { r ->
                        val x = if (r[0] < 0) ws[wi].getDouble("w") + r[0] else r[0]
                        intArrayOf(m + (x * density).roundToInt(), m + (r[1] * density).roundToInt(), (r[2] * density).roundToInt(), (r[3] * density).roundToInt())
                    }
                    // Another card's content that runs into this crop (a w150 layout-card's second tile, on the next
                    // section): its band left out on both sides, as a case's masks are ([NeighbourSpill]). What lands
                    // there is the packing's, not this card's, and the engines stack it differently.
                    val spillPad = (NeighbourSpill.PAD_CSS * density).roundToInt()
                    // Only on a packed screen, and only another section's: a whole view's neighbours are the dashboard.
                    val spill = NeighbourSpill.masks(wd, wi, intArrayOf(wr[0] - m, wr[1] - m, cw, ch), webCells, ::webPx, spillPad, webNeighbour)
                        .map { r -> intArrayOf(r[0] - (wr[0] - m), r[1] - (wr[1] - m), r[2], r[3]) } +
                        NeighbourSpill.masks(vd, vi, intArrayOf(vr[0] - m, vr[1] - m, cw, ch), vitroCells, ::vitroPx, spillPad, vitroNeighbour)
                            .map { r -> intArrayOf(r[0] - (vr[0] - m), r[1] - (vr[1] - m), r[2], r[3]) }
                    // The card answers for its own overflow past the margin, which no crop judges ([CardOverflow]).
                    val webReach = if (si == null) null else webReach(wi)
                    val vitroReach = if (si == null) null else vitroReach(vi)
                    val overflow = if (webReach == null || vitroReach == null) null else CardOverflow.worst(webReach, vitroReach, m)
                    // On a packed screen, ink that crosses the crop's outer edge too, on either side, where a packed
                    // neighbour's reach holds it and this card's doesn't: a neighbour's overflow with no text in the crop
                    // decided a card's shape (#3043). The card's own ink running out, and ink no card holds, stay in.
                    val webOthers = if (si == null) emptyList() else ws.indices.filter { it != wi && webNeighbour(it) }.map(::webReach)
                    val vitroOthers = if (si == null) emptyList() else vs.indices.filter { it != vi && vitroNeighbour(it) }.map(::vitroReach)
                    val own = listOf<(Int, Int) -> Boolean>(
                        { x, y -> webReach?.owns(wr[0] - m + x, wr[1] - m + y) == true }, { x, y -> vitroReach?.owns(vr[0] - m + x, vr[1] - m + y) == true },
                    )
                    val foreign = listOf(NeighbourSpill.foreign(webOthers, wr[0] - m, wr[1] - m), NeighbourSpill.foreign(vitroOthers, vr[0] - m, vr[1] - m))
                    val entering = NeighbourSpill.entering(cw, ch, packed = si != null, own = own, foreign = foreign)
                    val outside = NeighbourSpill.leftOut(spill, entering, cw, ch)
                    covered = maxOf(covered, outside.covered)
                    val masked = maskBoxes + outside.masks
                    val webRegs = if (n == 0) webChrome else emptyList()
                    val vitroRegs = if (n == 0) vitroChrome else emptyList()
                    val webRuns = DeviceTextRuns.read(wd, wi, webRegs, screenHeight = wb.height, toPx = ::webPx)
                    val vitroRuns = DeviceTextRuns.read(vd, vi, vitroRegs, screenHeight = vb.height, toPx = ::vitroPx)
                    // Each side's text boxes, in the crop: the text gates judge text, so ink share and shape leave
                    // them out (a glyph's subpixel placement differs between the engines by design).
                    val described = vd.optJSONArray("described")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                        .orEmpty().filter { it.optInt("slot", -1) == vi }.map { it.optString("text") }
                    val island = vs[vi].optBoolean("island")
                    val pairs = if (island) emptyList() else ParityGates.matchTexts(webRuns, vitroRuns, described, wr, vr)
                    // A text cut where the text gate allows it ([ParityGates.cutWithinSlack]): its characters past
                    // the shorter cut differ by design, so the region color leaves both its boxes out, as the ink and the
                    // shape leave every text box out. Device px in the crop.
                    val slackCuts = pairs.filter { p -> p.problems.isEmpty() && p.vitro != null && !ParityGates.samePairedText(p) &&
                        (p.web.visible.trimEnd().endsWith('…') || p.vitro.visible.trimEnd().endsWith('…')) }
                        .flatMap { p -> listOfNotNull(
                            p.web.box?.let { r -> intArrayOf(r[0] - (wr[0] - m), r[1] - (wr[1] - m), r[2], r[3]) },
                            p.vitro?.box?.let { r -> intArrayOf(r[0] - (vr[0] - m), r[1] - (vr[1] - m), r[2], r[3]) },
                        ) }
                    val regionMasks = masked + slackCuts
                    val fill = FlatArea.worst(
                        FlatArea.Screen(wpx, wb.width, wb.height, wr), FlatArea.Screen(vpx, vb.width, vb.height, vr),
                        density, regionMasks, m,
                    )
                    val unread = regionMasks.map { b ->
                        Rect(floor(b[0] / density).toInt(), floor(b[1] / density).toInt(), ceil((b[0] + b[2]) / density).toInt(), ceil((b[1] + b[3]) / density).toInt())
                    }
                    val pixel = ParityDiff.compare(ab, cb, sw, sh, unread)
                    if (maskBoxes.isNotEmpty() && n == 0) notes += "masked as the case says: ${caseMaskWhy(id).joinToString("; ")}"
                    // Text Vitro shows and the web doesn't stays in the ink and shape checks: only text both sides show
                    // is left to the text gates. A Vitro run that holds both keeps its matched part masked.
                    val extra = pairs.filter { p -> p.problems.any { it.startsWith(ParityGates.EXTRA) } }.associate { it.web to it.extra }
                    val textBoxes = (webRuns.mapNotNull { it.box } + textMasks(wd, wi, dpr, vx, vy)).map { r -> intArrayOf(r[0] - (wr[0] - m), r[1] - (wr[1] - m), r[2], r[3]) } +
                        vitroRuns.flatMap { run -> extra[run]?.let { ParityGates.matchedBoxes(run, it) } ?: listOfNotNull(run.box) }
                            .map { r -> intArrayOf(r[0] - (vr[0] - m), r[1] - (vr[1] - m), r[2], r[3]) }
                    val inkMask = TextEdgeMask.forInk(textBoxes + masked, TextEdgeMask.matched(pairs, wr, vr, m), a, c, cw, ch, sw, sh)
                    val ink = ParityGates.inkShare(ParityDiff.downsample(ab, sw, sh), ParityDiff.downsample(cb, sw, sh), pixel.differs, sw, inkMask)
                    val inkAll = ParityGates.inkShare(ParityDiff.downsample(ab, sw, sh), ParityDiff.downsample(cb, sw, sh), pixel.differs, sw)
                    val behindFooter = if (wi == ws.lastIndex || !wr.contentEquals(vr)) emptyList() else footerText.map { r ->
                        intArrayOf(r[0] - (wr[0] - m), r[1] - (wr[1] - m), r[2], r[3])
                    }
                    val shapeBoxes = textBoxes + masked + behindFooter
                    val shape = ParityGates.worstSsim(a, c, cw, ch, density, shapeBoxes)
                    if (island && n == 0) notes += "an island: its web page draws its text inside Vitro, so the text gates don't apply"
                    // A run of this card that lies on another card's cell, or under another card's text band or incoming ink
                    // on either side, is weighed over that card's pixels too: not weighed (its text is still checked as text).
                    fun webBox(r: ParityGates.Run) = (r.weighBox ?: r.box)?.let { intArrayOf(it[0] - (wr[0] - m), it[1] - (wr[1] - m), it[2], it[3]) }
                    fun vitroBox(r: ParityGates.Run) = (r.weighBox ?: r.box)?.let { intArrayOf(it[0] - (vr[0] - m), it[1] - (vr[1] - m), it[2], it[3]) }
                    // A line HA draws in several texts is measured as the one Vitro draws (JoinedTexts).
                    val lines = JoinedTexts.of(pairs, webRuns)
                    notes += lines.colors
                    val weighed = lines.pairs.filter { p ->
                        !NeighbourSpill.onAnotherCard(p.web.box, wi, webCells, webNeighbour) && !NeighbourSpill.onAnotherCard(p.vitro?.box, vi, vitroCells, vitroNeighbour) &&
                            !outside.under(webBox(p.web)) && !outside.under(p.vitro?.let(::vitroBox))
                    }
                    val (unseen, seen) = weighed.partition { CoveredText.hidden(it, wr, vr) }
                    if (unseen.isNotEmpty()) notes += "Weight and color not judged for ${unseen.size} texts hidden on both sides: ${unseen.joinToString { it.web.visible.trim() }}"
                    val counts = WeightCounts()
                    val prof = profiles(seen, wpx, wb.width, wb.height, vpx, vb.width, vb.height, density, lines.runs, vitroRuns, counts)
                    val unjudged = counts.unjudged + counts.rowEnds
                    if (counts.flat > 0) notes += "Flat background for ${counts.flat} paired runs"
                    if (unjudged.isNotEmpty()) notes += "Weight and width not judged for ${unjudged.size} runs: ${unjudged.joinToString()}"
                    val leftOut = lines.pairs.filter { it !in weighed }
                    // A run drawn off its place or cut off at the bottom is a text problem in every case, and one off the
                    // web's rows at either edge in a case that gates them (`text_rows`).
                    val rows = if (caseTextRows(id)) {
                        ParityGates.rowProblems(weighed, wpx, wb.width, wb.height, wr[1], vpx, vb.width, vb.height, vr[1], density, notes, lines.runs, vitroRuns)
                    } else {
                        ParityGates.placeProblems(weighed, wpx, wb.width, wb.height, wr[1], vpx, vb.width, vb.height, vr[1], density, notes, lines.runs, vitroRuns, lefts = wr[0] to vr[0])
                    }
                    val webSide = CutInk.Side(wpx, wb.width, wb.height, wr[0], wr[1])
                    val vitroSide = CutInk.Side(vpx, vb.width, vb.height, vr[0], vr[1])
                    val cuts = ParityGates.cutProblems(pairs) { CutInk.rows(it, webSide, vitroSide) }
                    val colors = DeviceTextColor.check(seen, webSide, vitroSide)
                    val fragments = FragmentInk.measure(seen, webSide, vitroSide, density)
                    val fragmentsNotChecked = lines.pairs.count { it.problems.isEmpty() && !ParityGates.samePairedText(it) } - fragments.checked
                    if (fragmentsNotChecked > 0) notes += "Ink not judged for $fragmentsNotChecked text fragments"
                    val fadedNotChecked = lines.pairs.count { it.web.faded } - colors.faded - fragments.fadedColors
                    if (fadedNotChecked > 0) notes += "Color not judged for $fadedNotChecked faded runs"
                    // Neither a pass nor a fail where it isn't measured ([Gates.unmeasured]).
                    if (leftOut.isNotEmpty()) notes += (if (prof.isEmpty()) "weight and width not measured" else "weight and width not measured for some of its text") +
                        ": on or under a neighbour's spill (${leftOut.joinToString { "\"${it.web.visible.trim()}\"" }})"
                    val wt = worstWeight(prof); val wd2 = worstWidth(prof)
                    // Badge and panel row corners count as size (#2225, #4541). A faint border can pass the pixel gates even when square.
                    val corners = CssRect.cornersOff(CssRect.cornersOf(ws[wi]), CssRect.cornersOf(vs[vi]))
                    if (corners > 2.0) notes += "corners ${vs[vi].opt("corners")} px, the web's ${ws[wi].opt("corners")}"
                    val size = max(max(abs(wr[2] - vr[2]), abs(wr[3] - vr[3])) / density.toDouble(), corners)
                    val chrome = if (webRegs.isNotEmpty() || vitroRegs.isNotEmpty() || ((dialog || toast || popup) && n == 0)) {
                        ParityGates.compareChromeRegions(
                            webRegs, vitroRegs, wr, vr, wpx, wb.width, wb.height, vpx, vb.width, vb.height, density,
                            checkSlotOrigin = (dialog || toast || popup) && n == 0,
                        )
                    } else null
                    val g = Gates(pixel.tolerant, ink.share, pixel.region, shape.ssim, wt?.first, wt?.second, wd2?.first, wd2?.second,
                        pairs.flatMap { it.problems } + rows + cuts + colors.problems + fragments.problems +
                            (if (island) emptyList() else ChartTexts.problems(wd, vd, wr, vr, density, notes)), size, wt?.third ?: ParityGates.MAX_WEIGHT, widthTol = ParityGates.widthTolerance(density),
                        colorsChecked = colors.checked + fragments.colors, fadedNotChecked = fadedNotChecked,
                        fragmentsChecked = fragments.checked, fragmentsNotChecked = fragmentsNotChecked,
                        unmeasured = weightUnmeasured(leftOut.size + counts.rowEnds.size, prof.size, unjudged.size),
                        chromePos = chrome?.takeIf { it.posName != null }?.maxPos, chromePosName = chrome?.posName,
                        chromeColor = chrome?.takeIf { it.colorName != null }?.maxColor, chromeColorName = chrome?.colorName,
                        chromeMissing = chrome?.missing.orEmpty(), overflow = overflow?.first, overflowSide = overflow?.second,
                        stray = pixel.stray.delta, fill = fill)
                    gates = gates?.let { old -> worse(old, g) } ?: g
                    val accepted = if (!PixelShift.sameSize(ws[wi], dpr, vr) || !PixelShift.textsInPlace(pairs, wr, vr)) null else
                        PixelShift.judge(g, PixelShift.Crop(a, c, cw, ch, density, unread, shapeBoxes, inkMask)) {
                            reweigh(g, seen, wpx, wb.width, wb.height, wr, vpx, vb.width, vb.height, vr, density, lines.runs, vitroRuns)
                        }
                    accepted?.let { moves += it.moves }
                    unshifted = (accepted?.gates ?: g).let { next -> unshifted?.let { old -> worse(old, next) } ?: next }
                    fun JSONObject.nonNullType(): String? = if (isNull("type")) null else optString("type").ifBlank { null }
                    val slotType = ws[wi].nonNullType() ?: vs[vi].nonNullType()
                    if (g.checks().isNotEmpty()) failingSlots += Triple(n, slotType, g)
                    val prevWorst = worstSlot
                    if (prevWorst == null || isWorseSlot(g, prevWorst.gates)) {
                        prevWorst?.recycle()
                        worstSlot = SlotCapture(n, slotType, ab, cb, pixel, ink, inkAll, g)
                    } else {
                        ab.recycle(); cb.recycle(); pixel.image.recycle()
                    }
                }
                worstSlot?.let { best ->
                    val unit = viewport ?: if (dialog) DIALOG else widthKey(width)
                    image = "img/$unit/$id.png"
                    val caption = slotCaption(unit, best.index, pairCount, best.type, best.pixel, best.ink, best.inkAll)
                    val side = ParityDiff.sideBySide(best.web, best.vitro, best.pixel.image, caption, density, listOf("Web (GeckoView)", "Vitro", "Diff"))
                    // Under the screen's name until the lists are joined: where two screens hold a case at one width, the later one's stays.
                    val file = File(outDir, "$image.${b.name}").apply { parentFile?.mkdirs() }
                    file.outputStream().use { side.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    images += file to File(outDir, image)
                    side.recycle()
                    best.recycle()
                }
                if (pairCount > 1) failingSlotsNote(failingSlots, pairCount)?.let { notes += it }
                if (covered > 0) notes += "another card's content runs into it: that band, ${pct(covered)} of its crop, is left out"
                // An island of the card that wasn't drawn (DeviceParityRun's `undrawnIslands`, slot indices): one that was
                // missed at the capture (`missedIslands`) leaves the card uncompared; one whose page draws nothing where
                // HA's card shows more leaves it unsettled (IslandMiss, #1442).
                val islands = islandOutcome(vit, wIdx, vIdx, Capture(wpx, wb.width, wb.height) { webPx(ws[it]) }, Capture(vpx, vb.width, vb.height) { vitroPx(vs[it]) })
                if (islands == IslandMiss.Outcome.MISSED) {
                    cards += card(null, image, notes, islandMissError(vit, batch, vIdx))
                    continue
                }
                // A card still changing between the last two screenshots on either side (DeviceParityRun's `moving`, slot
                // indices), or an island of it that draws nothing: its capture is a moment, not its look.
                fun flagged(r: JSONObject, key: String, idx: List<Int>) = r.optJSONArray(key)?.let { a -> (0 until a.length()).any { a.getInt(it) in idx } } == true
                // What lies in HA's picture alone can't fail a pull request that read it from the stored set (device.mjs's
                // `cachedWeb`): every run of it reads the same one, until a full run draws HA's side again.
                val stored = web.optBoolean("cachedWeb")
                val ofHa = listOfNotNull(
                    "it moved on the web side".takeIf { flagged(web, "moving", wIdx) },
                    // HA's masonry view kept a card where a size that answered past HA's 500 ms put it, even after the
                    // probe had it lay the view out again (lib/devicepage.mjs, masonrySettle): the web capture is a layout
                    // of that timeout, not of the cards.
                    masonryOff(wd).takeIf { si == null && it > 0 }?.let { "HA's masonry view never placed $it card(s) where their settled sizes put them (${wd.optInt("masonryRelayouts")} re-layouts)" },
                ).map { if (stored) "$it, in its stored picture" else it }
                // Most of its crop another card's content: what's left can't stand for the card ([NeighbourSpill.MAX_COVERED]).
                val spill = listOfNotNull(NeighbourSpill.unjudged(covered))
                val ofVitro = listOfNotNull(
                    "it moved in Vitro".takeIf { flagged(vit, "moving", vIdx) },
                    "its island drew nothing where HA's card shows more".takeIf { islands == IslandMiss.Outcome.UNSETTLED },
                    // Vitro's window drew no frame after the layout its dump holds (DeviceParityRun's `framed`): the
                    // screenshot shows an older layout, so every crop may be another card's (CI: five cards a card off).
                    "Vitro's screen never drew the layout its dump holds, so its crop can't be trusted".takeIf { !vit.optBoolean("framed", true) },
                )
                val unsettled = (ofHa + ofVitro + spill).joinToString("; ").ifEmpty { null }
                val onlyWarns = unsettled != null && ofVitro.isEmpty() && (stored || ofHa.isEmpty())
                if (columnFinding != null && slotFinding == null) {
                    notes += "the gates aren't scored: slots pair up in order, and the columns differ"
                    cards += card(null, image, notes, finding = columnFinding, unsettled = unsettled, covered = covered, onlyWarns = onlyWarns)
                    continue
                }
                val shift = unshifted?.takeIf { slotFinding == null && moves.isNotEmpty() && it.checks().isEmpty() }?.let { PixelShift.Accepted(it, moves) }
                cards += card(gates, image, notes, finding = slotFinding, unsettled = unsettled, covered = covered, shift = shift, onlyWarns = onlyWarns)
            }
            Screen(cards, skipped, images)
        }
        for ((b, result) in screens.zip(judged)) {
            result.onSuccess {
                cards += it.cards
                skipped += it.skipped
                for ((from, to) in it.images) Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }.onFailure { e ->
                // Its cards are in the report as cards that couldn't be compared, which fails the run: report_issues.py
                // takes a report as whole, and one that lacks a card's width could close that card's issue.
                cards += crashedCards(b, e)
                File(outDir, "img").walk().filter { it.name.endsWith(".png.${b.name}") }.forEach { it.delete() }
                println("Vitro device parity: comparing ${b.name} crashed: " + e.stackTraceToString())
            }
        }
        cards += unsettled
        if (unsettled.isNotEmpty()) println("::warning title=Vitro device parity::${unsettled.size} card-width(s) not judged: " +
            unsettled.groupBy { it.unsettled }.entries.joinToString("; ") { (why, of) -> "$why: ${of.joinToString { it.key }}" })
        for ((id, why) in failed) {
            cards += Card(id, null, "", null, null, emptyList(), "the device run's $why: this card alone")
            errors += "$id: $why" + failedLog[id]?.let { log -> "\n" + log.lines().takeLast(25).joinToString("\n") { "    $it" } }.orEmpty()
        }
        cards.filter { it.error != null && it.case !in failed }.forEach { errors += "${it.key}: ${it.error}" }

        val verdicts = cards.associateWith { known.judge(it) }
        // A pull request's own cases (affected.py's, not the smoke set): a stale entry of one of them fails the run, since
        // that pull request is what can have fixed it. Elsewhere (a push, the nightly, the smoke set) it's reported only.
        val affected = affectedPath?.let { path ->
            File(path).takeIf { it.isFile }?.readLines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
                ?: throw AssertionError("Vitro device parity: -PvitroDeviceAffected names $path, which isn't a file")
        }
        val staleFails = DeviceKnown.staleFailing(verdicts, affected)
        if (System.getProperty("vitro.device.updateKnown") == "true") {
            known.write(cards)
            println("Vitro device parity: rewrote ${knownFile.name} from ${cards.size} cards")
        } else if (System.getProperty("vitro.device.pruneKnown") == "true") {
            val n = known.prune(verdicts)
            println("Vitro device parity: dropped ${n.first} stale check(s), ${n.second} whole entr${if (n.second == 1) "y" else "ies"}, from ${knownFile.name}")
        }
        write(outDir, cards, verdicts, skipped, staleFails, affected != null, adbRedrawn)
        val counts = verdicts.values.groupingBy { it.status }.eachCount()
        println("Vitro device parity: ${cards.size} cards; " + counts.entries.joinToString { "${it.value} ${it.key}" } +
            "; ${skipped.size} not run on the device; report: ${File(outDir, "index.html")}")
        cards.associateWith { ChartTexts.leftOut(it.notes) }.filterValues { it > 0 }.let { out ->
            if (out.isNotEmpty()) println("Vitro device parity: ${out.values.sum()} chart(s) whose texts weren't judged: ${out.keys.joinToString { it.key }}")
        }
        cards.associateWith { ChartTexts.rebroken(it.notes) }.filterValues { it > 0 }.let { out ->
            if (out.isNotEmpty()) println("Vitro device parity: ${out.values.sum()} chart label(s) broken a letter apart, too small to read: ${out.keys.joinToString { it.key }}")
        }
        val shifted = cards.filter { verdicts.getValue(it).status == "shifted" }
        if (shifted.isNotEmpty()) println("Vitro device parity: accepted, a part one device px from HA's place (PixelShift.MAX_PX): " + shifted.joinToString("; ") { "${it.key}: ${it.shift}" })
        // Loud, not judged: a Vitro screen that drew no frame after its layout is a capture problem the gate can't see
        // through, and hiding it as "unsettled" alone would let a card go unjudged run after run. A pull request's own
        // case fails below, with every other reason another run could clear (DeviceKnown.unjudgedFailing).
        val unframed = cards.filter { it.unsettled?.contains("never drew the layout") == true }
        if (unframed.isNotEmpty()) println("::warning title=Vitro device parity::${unframed.size} card-width(s) not judged: Vitro's screen " +
            "drew no frame after its layout: " + unframed.joinToString { it.key })
        // Not judged either: cards another card's content mostly covers on this run's screens ([NeighbourSpill.unjudged]).
        val covered = cards.filter { it.unsettled?.contains(NeighbourSpill.UNJUDGED) == true }
        // A warning, not a failure, even for a pull request's own case, when it's the only reason (DeviceKnown.unjudgedFailing).
        val ownCovered = covered.filter { affected != null && it.case in affected && it.onlyWarns }
        if (covered.isNotEmpty()) println("::warning title=Vitro device parity::${covered.size} card-width(s) not judged: another card's content " +
            "covers most of their crop on this run's screens: " + covered.joinToString { "${it.key} (${pct(it.covered)})" } +
            (if (ownCovered.isNotEmpty()) "; ${ownCovered.size} of them this pull request's own case(s), reported, not failed: " + ownCovered.joinToString { it.key } else ""))
        // Nor what HA's stored picture shows moving or unsettled: only a full run draws that picture again.
        val stored = cards.filter { it.onlyWarns && it !in covered }
        if (stored.isNotEmpty()) println("::warning title=Vitro device parity::${stored.size} card-width(s) not judged: HA's stored picture can't be " +
            "compared, and the next full run draws it again: " + stored.joinToString { "${it.key} (${it.unsettled})" })
        val stale = verdicts.filter { it.value.stale.isNotEmpty() }
        if (stale.isNotEmpty()) {
            val checks = stale.values.sumOf { it.stale.size }
            println("::warning title=Vitro device parity::$checks stale check(s) on ${stale.size} card-width(s): ${knownFile.name} lists them and they " +
                "pass by a clear margin now. Remove them from ${knownFile.name} (device.sh --prune-known)" +
                (if (staleFails.isNotEmpty()) "; ${staleFails.size} of the cards are this pull request's own, which fails the run" else "") + ".")
            println("Vitro device parity: stale: remove from ${knownFile.name}:\n" +
                stale.entries.joinToString("\n") { (c, v) -> "  ${c.key}: ${v.stale.joinToString()}${if (v.staleEntry) " (the whole entry)" else ""}" })
        }
        staleFails.forEach { c ->
            val v = verdicts.getValue(c)
            errors += "${c.key}: ${knownFile.name} lists ${v.stale.joinToString()}, which pass${if (v.stale.size == 1) "es" else ""} by a clear margin now " +
                "in a case this pull request can affect: remove ${if (v.staleEntry) "the entry" else "${if (v.stale.size == 1) "it" else "them"} from the entry"} (device.sh --prune-known)"
        }
        errors += DeviceKnown.unjudgedFailing(cards.filter { it.unsettled != null }, affected)
        errors += PanelWords.unjudged(
            PanelWords.marked(corpus), PanelWords.planned(dir), judged = cards.filter { it.gates != null }.map { it.case }.toSet(),
            unsettled = cards.filter { it.unsettled != null }.associate { it.case to it.unsettled!! }, skipped = skipped,
        )
        val regressions = verdicts.filter { it.value.status == "regression" }
        regressions.forEach { (c, v) -> errors += known.regressionMessage(c, v, knownFile.name) }
        // Printed as well: Gradle shows a failed test's message only in its report, not in CI's log.
        if (errors.isNotEmpty()) println("Vitro device parity: failing:\n" + errors.joinToString("\n"))
        if (errors.isNotEmpty()) throw AssertionError("Vitro device parity: ${errors.size} card(s) couldn't be compared or differ in a way ${knownFile.name} doesn't list:\n" + errors.joinToString("\n"))
    }

    /**
     * Where a masonry view's columns differ: each side's slots' `column` (HA's from the web probe, Vitro's from its
     * dump), in slot order, when both sides give every slot one; null when they agree or either side has none.
     */
    private fun masonryColumns(ws: List<JSONObject>, wIdx: List<Int>, vs: List<JSONObject>, vIdx: List<Int>): String? {
        if (wIdx.size != vIdx.size || wIdx.isEmpty()) return null
        if (!wIdx.all { ws[it].has("column") } || !vIdx.all { vs[it].has("column") }) return null
        val web = wIdx.map { ws[it].getInt("column") + 1 }
        val vitro = vIdx.map { vs[it].getInt("column") + 1 }
        if (web == vitro) return null
        return "the masonry columns differ: the web's cards sit in columns ${web.joinToString(",")}, Vitro's in ${vitro.joinToString(",")}"
    }

    /** Case [id]'s `masks`, each [x, y, w, h] in CSS px from its slot (a negative x from the slot's right edge). */
    private fun caseMasks(id: String): List<DoubleArray> = caseJson(id)?.optJSONArray("masks")?.let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { o -> doubleArrayOf(o.getDouble("x"), o.getDouble("y"), o.getDouble("w"), o.getDouble("h")) }
    }.orEmpty()

    /** Why each of case [id]'s masks is there (its `why`). */
    private fun caseMaskWhy(id: String): List<String> = caseJson(id)?.optJSONArray("masks")?.let { a ->
        (0 until a.length()).map { a.getJSONObject(it).optString("why") }.filter { it.isNotBlank() }
    }.orEmpty()

    /**
     * Whether case [id] gates its texts' rows (its `text_rows`: [ParityGates.rowProblems]), where a text's place in its
     * own box is what the case is for: More Info's Hebrew title, which the text boxes the ink gates leave out hid (#3072).
     */
    private fun caseTextRows(id: String): Boolean = caseJson(id)?.optBoolean("text_rows") == true

    private fun caseJson(id: String): JSONObject? = File(corpus, "corpus/$id.json").takeIf { it.isFile }?.let { JSONObject(it.readText()) }

    /** Cards HA's masonry views left away from where their settled sizes put them, in the web dump (lib/devicepage.mjs). */
    private fun masonryOff(dump: JSONObject): Int = dump.optJSONArray("masonry")?.let { a -> (0 until a.length()).sumOf { a.optJSONObject(it)?.optInt("differs") ?: 0 } } ?: 0

    private class WeightCounts {
        var flat = 0
        val unjudged = mutableListOf<String>()

        /** The texts a row's end cuts or fades, not weighed ([ParityGates.rowEnd]). */
        val rowEnds = mutableListOf<String>()
    }

    /** A run's weight and width against the web's (ratios − 1), and the weight gate it has. */
    private class Weighed(val text: String, val weight: Double, val width: Double, val tol: Double)

    /** Each run of [pairs] weighed, each side's profile from its own screenshot. */
    private fun profiles(
        pairs: List<ParityGates.TextPair>, a: IntArray, aw: Int, ah: Int, b: IntArray, bw: Int, bh: Int, density: Float,
        webRuns: List<ParityGates.Run>, vitroRuns: List<ParityGates.Run>, counts: WeightCounts,
    ): List<Weighed> =
        pairs.mapNotNull { p ->
            val v = p.vitro ?: return@mapNotNull null
            if (p.problems.isNotEmpty() || !ParityGates.samePairedText(p)) return@mapNotNull null
            ParityGates.rowEnd(p.web)?.let { counts.rowEnds += "${p.web.visible.trim()} ($it)"; return@mapNotNull null }
            val (pw, pv) = ParityGates.pairedProfiles(p, a, aw, ah, b, bw, bh, density, webRuns, vitroRuns)
                ?: return@mapNotNull null
            if (pw == null || pv == null) return@mapNotNull null
            if (!pw.local) counts.flat++
            if (pw.unjudged != null) counts.unjudged += "${p.web.visible} (${pw.unjudged})"
            // Under 6 CSS px of ink (a "°", a dot) a run's weight and width are a few pixels' noise: not judged.
            if (pw.width < 6 * density || pv.width < 6 * density) return@mapNotNull null
            // A width within a glyph's rounding counts as the same ([ParityGates.widthSlackCss]).
            val width = if (abs(pv.width - pw.width) <= ParityGates.widthSlackCss(density) * density) 0.0 else pv.width.toDouble() / pw.width - 1
            Weighed(p.web.visible, pv.weight / pw.weight - 1, width, ParityGates.weightTolerance(p.web.visible, density))
        }

    /** [g] with its texts weighed again, each line that fails its weight and sits one device px off back in HA's place ([PixelShift]), and those moves. */
    private fun reweigh(
        g: Gates, pairs: List<ParityGates.TextPair>, web: IntArray, ww: Int, wh: Int, wr: IntArray, vitro: IntArray, vw: Int, vh: Int, vr: IntArray,
        density: Float, webRuns: List<ParityGates.Run>, vitroRuns: List<ParityGates.Run>,
    ): PixelShift.Accepted? {
        val px = vitro.copyOf()
        val moves = ArrayList<PixelShift.Move>()
        val back = pairs.map { p ->
            val heavy = profiles(listOf(p), web, ww, wh, vitro, vw, vh, density, webRuns, vitroRuns, WeightCounts()).any { abs(it.weight) > it.tol }
            val move = (if (heavy) PixelShift.lineMove(p, wr, vr) else null) ?: return@map p
            moves += move
            PixelShift.putBack(p, move, web, ww, wh, wr, vr, px, vw, vh)
        }
        if (moves.isEmpty()) return null
        val runs = vitroRuns.map { r -> back.getOrNull(pairs.indexOfFirst { it.vitro === r })?.vitro ?: r }
        // A line put back has to be weighed there: one that can't be isn't excused.
        val counts = WeightCounts()
        val lines = back.filterIndexed { i, p -> p !== pairs[i] }
        if (profiles(lines, web, ww, wh, px, vw, vh, density, webRuns, runs, counts).size < lines.size || counts.unjudged.isNotEmpty()) return null
        val prof = profiles(back, web, ww, wh, px, vw, vh, density, webRuns, runs, WeightCounts())
        val weight = worstWeight(prof); val width = worstWidth(prof)
        return PixelShift.Accepted(g.copy(weight = weight?.first, weightText = weight?.second, weightTol = weight?.third ?: ParityGates.MAX_WEIGHT,
            width = width?.first, widthText = width?.second), moves)
    }

    private fun worstWidth(list: List<Weighed>): Pair<Double, String>? = list.maxByOrNull { abs(it.width) }?.let { it.width to it.text }

    /** The run whose weight is furthest past its own gate ([ParityGates.weightTolerance]), with that gate. */
    private fun worstWeight(list: List<Weighed>): Triple<Double, String, Double>? =
        list.maxByOrNull { abs(it.weight) / it.tol }?.let { Triple(it.weight, it.text, it.tol) }

    /** A corpus case's declared `route`, for the note on a case the device routes elsewhere. */
    private object ParityCaseRoute {
        fun declared(corpus: File, id: String): String =
            File(corpus, "corpus/$id.json").takeIf { it.isFile }?.let { JSONObject(it.readText()).optString("route", "native") } ?: "native"
    }

    private fun write(dir: File, cards: List<Card>, verdicts: Map<Card, DeviceKnown.Verdict>, skipped: Map<String, String>,
                      staleFails: Set<Card> = emptySet(), staleFailsRun: Boolean = false, adbRedrawn: Map<String, String> = emptyMap()) {
        val order = listOf("error", "regression", "open", "borderline", "unsettled", "shifted", "match")
        val sorted = cards.sortedWith(compareBy<Card> { order.indexOf(verdicts.getValue(it).status) }.thenBy { it.case }.thenBy { it.width ?: Int.MAX_VALUE }.thenBy { it.dialog }.thenBy { it.viewport ?: "" })
        // The host harness's shape too (`results`, with a status per card), for tools/vitro-parity/summary.py and
        // report_issues.py: `width` (w320, or view) where the host's has its frame, and each card's failing `checks`.
        val results = JSONArray(sorted.map { c ->
            val v = verdicts.getValue(c)
            JSONObject().put("width", c.unit).put("case", c.case).put("batch", c.batch).put("status", v.status)
                .put("checks", JSONArray(c.checks.sorted())).put("clearChecks", JSONArray(c.clearChecks.sorted())).put("issues", JSONObject(v.issues as Map<*, *>))
                .put("reasons", JSONArray(listOfNotNull(c.error) + c.fails + c.gates?.textProblems.orEmpty().take(3)))
                .put("image", c.image ?: JSONObject.NULL)
                .put("islands", c.islandFrames ?: JSONObject.NULL)
                .apply {
                    // Why it wasn't judged (`status` "unsettled"): reusecheck.mjs says it in the run's summary.
                    c.unsettled?.let { put("unsettled", it) }
                    // device-known.json's checks this card passes by a clear margin now: summary.py lists them to remove.
                    c.shift?.let { put("shift", JSONObject().put("px", it.px).put("text", it.toString()).put("ink", it.gates.ink).put("ssim", it.gates.ssim)) }
                    if (v.stale.isNotEmpty()) put("stale", JSONArray(v.stale)).put("staleEntry", v.staleEntry).put("staleFails", c in staleFails)
                }
        })
        // staleRule: whether a stale entry of a pull request's own case fails this run ("fail") or is only reported ("warn").
        File(dir, "report.json").writeText(JSONObject().put("source", "device").put("widths", JSONArray(WIDTHS))
            .put("staleRule", if (staleFailsRun) "fail" else "warn").put("chartsNotJudged", cards.sumOf { ChartTexts.leftOut(it.notes) })
            .put("colorsChecked", cards.sumOf { it.gates?.colorsChecked ?: 0 })
            .put("fadedNotChecked", cards.sumOf { it.gates?.fadedNotChecked ?: 0 })
            .put("fragmentsChecked", cards.sumOf { it.gates?.fragmentsChecked ?: 0 })
            .put("fragmentsNotChecked", cards.sumOf { it.gates?.fragmentsNotChecked ?: 0 })
            .put("chartLabelsRebroken", cards.sumOf { ChartTexts.rebroken(it.notes) }).put("results", results).put("cards", JSONArray(sorted.map { c ->
            JSONObject().put("case", c.case).put("width", c.unit).put("batch", c.batch).put("verdict", verdicts.getValue(c).status)
                .put("device", c.gates?.json() ?: JSONObject.NULL).put("covered", c.covered).put("notes", JSONArray(c.notes + listOfNotNull(c.unsettled?.let { "unsettled, not judged: $it" }))).put("error", c.error ?: JSONObject.NULL)
                .put("image", c.image ?: JSONObject.NULL)
        })).put("skipped", JSONObject(skipped as Map<*, *>)).toString(1) + "\n")
        val counts = sorted.groupingBy { verdicts.getValue(it).status }.eachCount().entries.joinToString(", ") { "${it.value} ${it.key}" }
        val gatesLine = "Gates: ink ≤ ${pct(ParityGates.MAX_INK_SHARE)}, shape SSIM ≥ ${ParityGates.MIN_SSIM}, region color Δ ≤ ${ParityGates.MAX_REGION}, stray color Δ ≤ ${f2(StrayColor.LIMIT)}, weight ±${pct(ParityGates.MAX_WEIGHT)}, width ±${pct(ParityGates.MAX_WIDTH)}, visible text exact (a cut within ${ParityGates.CUT_SLACK_CHARS} characters), size ≤ 2 px, chrome pos ≤ ${f1(ParityGates.MAX_CHROME_POS)} px, chrome color Δ ≤ ${f2(ParityGates.MAX_CHROME_COLOR)}. " +
            "Widths ${WIDTHS.joinToString("/")} CSS px; viewports ${VIEWPORT_UNITS.joinToString("/")}."
        File(dir, "report.md").writeText(buildString {
            appendLine("# Vitro device parity")
            appendLine()
            appendLine("$counts. $gatesLine")
            appendLine()
            appendLine("| Status | Card | Ink | SSIM | Weight | Width | Text | Fails | Known |")
            appendLine("|---|---|---:|---:|---:|---:|---:|---|---|")
            for (c in sorted) {
                val d = c.gates; val v = verdicts.getValue(c)
                val fails = (c.fails + listOfNotNull(c.error)).joinToString("; ").replace("|", "\\|")
                appendLine("| ${v.status} | ${c.key} | ${d?.let { pct(it.ink) } ?: ""} | ${d?.let { f2(it.ssim) } ?: ""} | ${d?.weight?.let(::signed) ?: ""} | ${d?.width?.let(::signed) ?: ""} | ${d?.textProblems?.size ?: ""} | $fails | ${v.issues.entries.joinToString { "${it.key} ${it.value}" }} |")
            }
            val stale = sorted.filter { verdicts.getValue(it).stale.isNotEmpty() }
            if (stale.isNotEmpty()) {
                appendLine(); appendLine("Stale: remove from device-known.json (listed, and passes by a clear margin now):"); appendLine()
                stale.forEach { c ->
                    val v = verdicts.getValue(c)
                    appendLine("- ${c.key}: ${v.stale.joinToString()}${if (v.staleEntry) " (the whole entry)" else ""}${if (c in staleFails) " (fails the run: this pull request's own case)" else ""}")
                }
            }
            if (adbRedrawn.isNotEmpty()) {
                appendLine(); appendLine("Drawn again after the emulator's adb connection dropped (each capture kept is one without a drop):"); appendLine()
                adbRedrawn.forEach { (k, v) -> appendLine("- $k: $v") }
            }
            if (skipped.isNotEmpty()) {
                appendLine(); appendLine("Not run on the device:"); appendLine()
                skipped.forEach { (k, v) -> appendLine("- $k: $v") }
            }
        })
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        File(dir, "index.html").writeText(buildString {
            append("""<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Vitro device parity</title><style>
:root{--bg:#fafafa;--fg:#18181b;--mu:#71717a;--card:#fff;--line:#e4e4e7}
@media (prefers-color-scheme:dark){:root{--bg:#0b0b0f;--fg:#f4f4f5;--mu:#a1a1aa;--card:#18181b;--line:#27272a}}
body{margin:0;padding:16px;background:var(--bg);color:var(--fg);font:14px/1.5 system-ui,sans-serif}
h1{font-size:20px;margin:0 0 4px}p{color:var(--mu);margin:0 0 16px;max-width:900px}
.r{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:12px;margin:0 0 12px}
.h{display:flex;flex-wrap:wrap;gap:8px 16px;align-items:baseline}.h b{font-size:15px}.m{color:var(--mu)}
.s{font-weight:600;padding:1px 8px;border-radius:99px;font-size:12px;background:#e4e4e7;color:#18181b}
.v-error,.v-regression{background:#fee2e2;color:#991b1b}.v-open,.v-borderline,.v-unsettled{background:#fef3c7;color:#92400e}.v-shifted{background:#dbeafe;color:#1e40af}.v-match{background:#dcfce7;color:#166534}
img{max-width:100%;height:auto;margin-top:8px;border-radius:6px}
ul{margin:6px 0 0;padding-left:18px;color:var(--mu)}
</style></head><body>""")
            append("<h1>Vitro device parity</h1><p>${esc(counts)}. ${esc(gatesLine)} Each card drawn on one emulator by HA's frontend in GeckoView and by Vitro, at each width. Regression: a card device-known.json doesn't hold that fails a gate (including borderline differences, which need an issue in device-known.json). Open: a card the list holds, with its issue. Unsettled: it moved, or its island drew nothing where HA's card shows more, so its capture isn't judged. Error: the run couldn't draw or compare it (a side never ready, a blank capture, an island the emulator never put on the screen, even after a second draw). Diff: red differs even with a 1 px shift, orange only by a shift.</p>")
            for (c in sorted) {
                val v = verdicts.getValue(c)
                append("<div class=\"r\"><div class=\"h\"><span class=\"s v-${v.status}\">${esc(v.status)}</span><b>${esc(c.key)}</b><span class=\"m\">${esc(c.batch)}</span>")
                c.gates?.let { d ->
                    val chrome = listOfNotNull(
                        d.chromePos?.let { "chrome pos Δ${f1(it)} px (${d.chromePosName ?: "chrome"})" },
                        d.chromeColor?.let { "chrome color Δ${f2(it)} (${d.chromeColorName ?: "chrome"})" },
                    ).joinToString(", ")
                    append("<span>ink ${pct(d.ink)}, SSIM ${f2(d.ssim)}, weight ${d.weight?.let(::signed) ?: "–"}, width ${d.width?.let(::signed) ?: "–"}, pixels ${pct(d.pixel)}${if (chrome.isNotEmpty()) ", ${esc(chrome)}" else ""}</span>")
                }
                append("</div>")
                val lines = listOfNotNull(c.error) + c.fails + c.gates?.textProblems.orEmpty().take(8) +
                    v.issues.entries.map { "known: ${it.key} (${it.value})" } + v.stale.map { "stale: device-known.json lists $it, which passes by a clear margin now" } +
                    listOfNotNull(c.unsettled?.let { "unsettled, not judged: $it" }, c.shift?.let { "accepted: $it from HA's place, and a match there" }) + c.notes
                if (lines.isNotEmpty()) append("<ul>").append(lines.joinToString("") { "<li>${esc(it)}</li>" }).append("</ul>")
                c.image?.let { append("<img loading=\"lazy\" src=\"${esc(it)}\" alt=\"${esc(c.key)}\">") }
                append("</div>")
            }
            append("</body></html>\n")
        })
    }

    /**
     * device-known.json: the device run's known differences, real Vitro bugs only, each check of each card at each width
     * with the GitHub issue that tracks it: `{"w320/tile-light": {"text-cut": "#1070"}}`. A key's width is `w<css px>`
     * ([WIDTHS]), `view` (a whole view drawn on the canvas) or `dialog` (a More Info case's dialog). No entry is drift: what comes from the two engines
     * themselves, rather than Vitro, is the gates' to absorb, never this list's.
     */
    class DeviceKnown(private val file: File) {
        private val json: JSONObject = file.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }?.let(::JSONObject) ?: JSONObject()
        private val keys get() = json.keys().asSequence().filter { !it.startsWith("_") }.toList()

        fun entry(key: String): Map<String, String> =
            json.optJSONObject(key)?.let { o -> o.keys().asSequence().filter { it != LEVEL }.associateWith { o.optString(it) } }.orEmpty()

        /**
         * The issue that names [case]'s color as different, at any width (`region`, or `stray`, which is finer), or null. The
         * host's color check reads it ([ColorCheck]). Only a plain entry's: a borderline one excuses little, a pending one nothing.
         */
        fun colorIssue(case: String): String? = keys.filter { it.substringAfter('/', "") == case && isScoped(it) }.sorted()
            .firstNotNullOfOrNull { k -> entry(k).let { e -> listOf("region", "stray").firstNotNullOfOrNull { c -> e[c]?.takeIf(Regex("^#\\d+$")::matches) } } }

        /** The raw `"level"` metadata string when the key is present on [key] (even if blank or invalid), or null when omitted. */
        fun level(key: String): String? = json.optJSONObject(key)?.takeIf { it.has(LEVEL) }?.optString(LEVEL)

        /** Whether [key] is a borderline-ceiling entry (`"level": "borderline"`), excusing only borderline failures of its listed check(s). */
        fun isBorderline(key: String): Boolean = level(key) == BORDERLINE

        /** Whether [key] is a plain entry (no `"level"`, or `"scoped"`, which means the same), excusing any failure of its listed check(s) only. */
        fun isScoped(key: String): Boolean = json.has(key) && level(key).let { it == null || it == SCOPED }

        /** Whether [key] carries a `"level"` value outside [LEVELS] (e.g. a typo like `"scope"`): excuses nothing. */
        fun hasUnknownLevel(key: String): Boolean = level(key)?.let { it !in LEVELS } == true

        /** What's wrong with the list itself: an entry without an issue, an unknown check, case or width, or a bad level. */
        fun problems(cases: Set<String>): List<String> = keys.flatMap { k ->
            val width = k.substringBefore('/', "")
            val case = k.substringAfter('/', "")
            val raw = json.optJSONObject(k)
            val checks = entry(k)
            buildList {
                if (width != "view" && width != DIALOG && width !in VIEWPORT_UNITS && width.removePrefix("w").toIntOrNull() !in WIDTHS) add("device-known.json lists $k: `$width` isn't one of the run's widths (${WIDTHS.joinToString { "w$it" }}, view, $DIALOG, ${VIEWPORT_UNITS.joinToString()})")
                if (case !in cases) add("device-known.json lists $k: no case `$case` in the corpus")
                if (raw != null && raw.has(LEVEL)) {
                    val lv = raw.optString(LEVEL)
                    if (lv !in LEVELS) add("device-known.json $k: `$LEVEL` must be \"$BORDERLINE\" or \"$SCOPED\", not \"$lv\"")
                    else if (checks.isEmpty()) add("device-known.json $k: $lv entry must name at least one check")
                }
                for ((check, issue) in checks) {
                    if (check !in CHECKS) add("device-known.json $k: `$check` isn't a check (${CHECKS.joinToString()})")
                    if (!Regex("^#\\d+$").matches(issue)) add("device-known.json $k: `$check` needs the GitHub issue that tracks it (\"#123\"), not \"$issue\" (tools/vitro-parity/report_issues.py --write-device-known links them)")
                }
            }
        }

        /**
         * How the list judges [card]: its status, the issues it names for the card's failing checks, and [stale], the
         * listed checks it passes by a clear margin now ([Card.clearlyPasses]); [staleEntry] when that's every check the
         * entry lists and the card matches, so the whole entry goes.
         */
        data class Verdict(val status: String, val issues: Map<String, String>, val unlisted: List<String>, val stale: List<String>, val staleEntry: Boolean = false)

        /**
         * An entry excuses the checks it names and no other: failing any other check fails as a regression naming its
         * issue (#2340, #4070), as a new difference would pass unseen otherwise. `"level": "scoped"` says the same. A borderline entry
         * (`"level": "borderline"`) excuses only borderline failures of its listed check(s): going past the clear
         * margin ([Card.clearChecks]) or failing another check fails as a regression naming its issue. An unlisted card
         * fails whenever any gate fails. An unsettled card is reported and not judged. A card that fails only because a
         * part of it sits one device px from HA's place is `shifted`, listed or not: reported, and never a failure.
         */
        fun judge(card: Card): Verdict {
            val listed = entry(card.key)
            if (card.error != null) return Verdict("error", emptyMap(), emptyList(), emptyList())
            if (card.unsettled != null) return Verdict("unsettled", emptyMap(), emptyList(), emptyList())
            val checks = card.checks
            // A listed check passed by a clear margin is stale, on a card that matches or one that still fails another
            // check; a listed check nearer its gate stays (the next run can land on its other side).
            val stale = listed.keys.filter { card.clearlyPasses(it) }.sorted()
            if (checks.isEmpty()) return Verdict("match", emptyMap(), emptyList(), stale, stale.isNotEmpty() && stale.size == listed.size)
            // Its entry, if the list has one, stays: it's still the same bug once the rule goes ([PixelShift.MAX_PX]).
            if (card.shift != null) return Verdict("shifted", checks.mapNotNull { c -> listed[c]?.let { c to it } }.toMap(), emptyList(), emptyList())
            // An entry with an unknown/typo "level" value excuses nothing.
            if (hasUnknownLevel(card.key)) return Verdict("regression", emptyMap(), checks.sorted(), emptyList())
            val issue = listed.values.firstOrNull { it.isNotBlank() }
            if (issue != null && isBorderline(card.key)) {
                val excused = listed.filterValues { it.isNotBlank() }.keys
                val clear = card.clearChecks
                val escalated = (checks.filter { it !in excused } + checks.filter { it in clear }).distinct().sorted()
                if (escalated.isNotEmpty()) {
                    val refs = checks.mapNotNull { c -> listed[c]?.takeIf { it.isNotBlank() }?.let { c to it } }
                        .toMap().ifEmpty { listed.filterValues { it.isNotBlank() } }
                    return Verdict("regression", refs, escalated, emptyList())
                }
                return Verdict("open", checks.associateWith { listed.getValue(it) }, emptyList(),
                    stale.takeIf { it.size < listed.size }.orEmpty())
            }
            if (issue != null && isScoped(card.key)) {
                val excused = listed.filterValues { it.isNotBlank() }.keys
                val unlisted = checks.filter { it !in excused }.sorted()
                if (unlisted.isNotEmpty()) {
                    val refs = checks.mapNotNull { c -> listed[c]?.takeIf { it.isNotBlank() }?.let { c to it } }
                        .toMap().ifEmpty { listed.filterValues { it.isNotBlank() } }
                    return Verdict("regression", refs, unlisted, emptyList())
                }
                return Verdict("open", checks.associateWith { listed.getValue(it) }, emptyList(),
                    stale.takeIf { it.size < listed.size }.orEmpty())
            }
            return Verdict("regression", emptyMap(), checks.sorted(), emptyList())
        }

        /** Human-readable failure line for a regression verdict, naming the issue when a borderline or scoped ceiling was breached. */
        fun regressionMessage(card: Card, verdict: Verdict, listName: String): String {
            val refs = (verdict.issues.values + entry(card.key).values).filter { it.isNotBlank() }.distinct().joinToString()
            val clear = card.clearChecks
            val verb = if (verdict.unlisted.size == 1) "fails" else "fail"
            val why = when {
                hasUnknownLevel(card.key) ->
                    "because $listName has invalid level \"${level(card.key)}\""
                isBorderline(card.key) && refs.isNotEmpty() ->
                    "past the borderline ceiling ($refs)"
                isScoped(card.key) && refs.isNotEmpty() ->
                    "outside its entry, which names only ${entry(card.key).keys.sorted().joinToString()} ($refs)"
                clear.isEmpty() ->
                    "(borderline; needs an issue in $listName)"
                verdict.unlisted.all { it in clear } ->
                    "by a clear margin, and $listName doesn't hold the card"
                else -> {
                    val clearList = verdict.unlisted.filter { it in clear }.joinToString()
                    val nearList = verdict.unlisted.filter { it !in clear }.joinToString()
                    "($clearList by a clear margin, $nearList borderline), and $listName doesn't hold the card"
                }
            }
            return "${card.key}: ${verdict.unlisted.joinToString()} $verb $why (${card.fails.joinToString("; ")})" +
                card.islandFrames?.let { " [islands: $it]" }.orEmpty()
        }

        /**
         * Rewrites the list from [cards]: each card's failing checks, with the issue the list had for that check on that
         * card, else at another width of the same case, else none yet (the gate fails until report_issues.py links it).
         * New clear entries are written as `"level": "scoped"`, new borderline-only entries as `"level": "borderline"`,
         * unknown/typo levels are preserved verbatim so [problems] keeps rejecting them, and entries without one stay so.
         * Cards that matched lose their entry; cards this
         * run didn't draw, or drew unsettled, keep theirs.
         */
        fun write(cards: List<Card>) {
            // An unsettled capture says nothing either way, and a one-px shift adds nothing: such a card keeps its entry as it was.
            val drawn = cards.filter { it.error == null && it.unsettled == null && it.shift == null }.associateBy { it.key }
            val out = TreeMap<String, Map<String, String>>()
            val levels = HashMap<String, String>()
            for (k in keys) if (k !in drawn) {
                out[k] = entry(k)
                level(k)?.let { levels[k] = it }
            }
            for ((k, c) in drawn) {
                val mine = entry(k)
                // A known weight or width this capture couldn't measure ([Card.unmeasured]) stays until one does.
                val checks = c.checks + mine.keys.filter { it in c.unmeasured }
                if (checks.isEmpty()) continue
                val sibling = keys.filter { it.substringAfter('/') == c.case }.flatMap { entry(it).entries }.associate { it.key to it.value }
                out[k] = checks.sorted().associateWith { mine[it] ?: sibling[it] ?: "" }
                val existingLevel = level(k)
                when {
                    existingLevel != null && existingLevel !in LEVELS -> levels[k] = existingLevel
                    c.clearChecks.isEmpty() && (mine.isEmpty() || existingLevel == BORDERLINE) -> levels[k] = BORDERLINE
                    mine.isEmpty() || existingLevel == SCOPED || existingLevel == BORDERLINE -> levels[k] = SCOPED
                }
            }
            writeEntries(out, levels)
        }

        /**
         * Drops each card's stale checks ([Verdict.stale]) from the list, and an entry once none is left; everything else
         * stays as it is, issues and `"level"` included (unlike [write], it adds nothing). Returns (checks, entries) dropped.
         */
        fun prune(verdicts: Map<Card, Verdict>): Pair<Int, Int> {
            val drop = verdicts.entries.filter { it.value.stale.isNotEmpty() }.associate { it.key.key to it.value.stale.toSet() }
            var checks = 0; var entries = 0
            val out = TreeMap<String, Map<String, String>>()
            val levels = HashMap<String, String>()
            for (k in keys) {
                val gone = drop[k].orEmpty()
                val left = entry(k).filterKeys { it !in gone }
                checks += entry(k).size - left.size
                if (left.isEmpty()) entries++ else {
                    out[k] = left
                    level(k)?.let { levels[k] = it }
                }
            }
            writeEntries(out, levels)
            return checks to entries
        }

        private fun writeEntries(out: Map<String, Map<String, String>>, levels: Map<String, String> = emptyMap()) {
            // One line per card: a short diff when a fix or a new bug changes one.
            val body = out.entries.joinToString(",\n") { (k, v) ->
                val lv = levels[k]
                val pairs = v.toSortedMap().entries.map { JSONObject.quote(it.key) + ": " + JSONObject.quote(it.value) } +
                    (if (lv != null) listOf(JSONObject.quote(LEVEL) + ": " + JSONObject.quote(lv)) else emptyList())
                " " + JSONObject.quote(k) + ": {" + pairs.joinToString(", ") + "}"
            }
            // Android's JSONObject.quote writes "/" as "\/" (a key's "w150/…"), which every key would then differ by.
            val text = "{\n \"_comment\": " + JSONObject.quote(json.optString("_comment").ifBlank { COMMENT }) + (if (body.isEmpty()) "" else ",\n$body") + "\n}\n"
            file.writeText(text.replace("\\/", "/"))
        }

        companion object {
            /** Entry metadata key marking a check ceiling (`"level": "borderline"` or `"level": "scoped"`): never a check name. */
            const val LEVEL = "level"
            const val BORDERLINE = "borderline"
            const val SCOPED = "scoped"
            val LEVELS = setOf(BORDERLINE, SCOPED)

            /**
             * The cards whose stale checks fail the run: only a pull request's own cases ([affected], affected.py's, not
             * the smoke set), since that pull request is what can have fixed them. With no [affected] (a push, the nightly,
             * a run by hand) none: stale checks are reported only.
             */
            fun staleFailing(verdicts: Map<Card, Verdict>, affected: Set<String>?): Set<Card> =
                if (affected == null) emptySet() else verdicts.filter { (c, v) -> v.stale.isNotEmpty() && c.case in affected }.keys

            /**
             * What a pull request's run ([affected]: affected.py's cases, without the smoke set; null on a push, which
             * fails on none of this) fails on among the [unjudged] cards: a case of its own, whatever the reason, so a
             * regression can't hide in the very cases it can change. Its screen spent its halvings (#1447), was never drawn
             * or was still changing, its island was blank, or HA's masonry didn't settle (#1612): often one bad capture,
             * so the message says to run it again and names no difference.
             *
             * Not a card another run would leave unjudged for the same reasons ([Card.onlyWarns]): the run warns about it
             * instead. That is another case's spill past half ([NeighbourSpill.unjudged]), since any run's packing puts it
             * there and the card had only ever been scored with those pixels in it, and what moved or didn't settle in HA's
             * stored picture, since every run of the pull request reads that one until a full run draws it again.
             */
            fun unjudgedFailing(unjudged: List<Card>, affected: Set<String>?): List<String> {
                if (affected == null) return emptyList()
                return unjudged.filter { it.case in affected && !it.onlyWarns }.map { "${it.key}: not judged, run it again (${it.unsettled}). It's a case this pull request can affect, so it has to be compared" }
            }

            const val COMMENT = "The device parity run's known differences: real Vitro bugs only, each check of each card at each width with the " +
                "GitHub issue that tracks it. The run fails on a check that fails where this names no issue. Rewritten by " +
                "tools/vitro-parity/device.sh --update-known (keeps every issue, drops what matches now); new differences get their " +
                "issue from tools/vitro-parity/report_issues.py --write-device-known. Never drift: README.md, \"On the device\"."
        }
    }

    companion object {
        /** A CI runner has four cores. Each screen's pictures take a few hundred MB. */
        private const val SCREENS_AT_ONCE = 3

        /** A screen's cards: each one's case, width and section, or the one case a screen without sections draws. */
        private fun unitsOf(batch: JSONObject): List<Triple<String, Int?, Int?>> {
            val whole = listOf("more_info", "dialog", "panel", "chrome", "toast", "popup").any(batch::has)
            val sections = if (whole) null else batch.optJSONArray("sections")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            return sections?.mapIndexed { si, s -> Triple(s.getString("case"), s.getInt("width"), si) }
                ?: listOf(Triple(batch.getJSONArray("cases").getString(0), null, null))
        }

        /** Every card of a screen whose comparison threw [e]. */
        private fun crashedCards(screen: File, e: Throwable): List<Card> {
            val batch = JSONObject(File(screen, "batch.json").readText())
            return unitsOf(batch).map { (id, width) ->
                Card(id, width, screen.name, null, null, emptyList(), "comparing its screen, ${screen.name}, crashed: $e",
                    dialog = batch.has("more_info") || batch.has("dialog"), viewport = batch.optString("viewport").ifBlank { null })
            }
        }

        /** What one screen gave: its cards, the cases it leaves out, and its pictures with where each one goes. */
        private class Screen(val cards: List<Card>, val skipped: Map<String, String>, val images: List<Pair<File, File>>)

        // A neighbouring spill masks a check, and so does a row's end: a known difference may be in what's left out, so
        // the rest can't retire it. A low-contrast run leaves its measured siblings usable.
        internal fun weightUnmeasured(leftOut: Int, measured: Int, unjudged: Int): Boolean =
            leftOut > 0 || (measured == 0 && unjudged > 0)

        private val PLAN_FILE = Regex("""plan-(\d+)-of-(\d+)\.json""")

        /**
         * Each shard that left its plan (`plan-I-of-N.json`, which device.mjs writes as the shard starts) and no summary
         * in [dir], named with its planned screens (#2945). A plan with its summary, of no screens too, is a finished run.
         */
        internal fun unfinishedShards(dir: File): List<String> = dir.listFiles().orEmpty().sortedBy { it.name }.mapNotNull { f ->
            val (si, sn) = PLAN_FILE.matchEntire(f.name)?.destructured ?: return@mapNotNull null
            if (File(dir, "run-$si-of-$sn.json").isFile) return@mapNotNull null
            val screens = JSONObject(f.readText()).optJSONArray("screens")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
            val named = if (screens.isEmpty()) "" else " (${screens.take(8).joinToString(", ")}${if (screens.size > 8) ", …" else ""})"
            "shard $si/$sn planned ${screens.size} screen(s)$named and left no run summary (run-$si-of-$sn.json): its draw didn't finish, so none of them is judged"
        }

        /** The screens a run's summaries list as drawn ([drawn]) with no `batch.json` in [dir], as one error, or null. */
        internal fun missingScreens(dir: File, drawn: Set<String>): String? {
            val missing = drawn.filter { !File(File(dir, it), "batch.json").isFile }.sorted()
            if (missing.isEmpty()) return null
            val named = missing.take(8).joinToString(", ") + if (missing.size > 8) ", …" else ""
            return "the run's summary lists ${missing.size} drawn screen(s) with no folder here ($named): none of them is judged"
        }

        /**
         * Why a run's folder can't be judged (#2945), or null: screens drawn and no run summary (`run-*-of-*.json`, which
         * device.mjs writes last, so a draw killed by device.sh's timeout leaves none), no summary and nothing at all, or a
         * summary that drew none of the screens here. Without it the report would be green over nothing.
         */
        internal fun incompleteRun(manifests: Int, batches: Int, drawn: Int): String? = when {
            manifests == 0 && batches > 0 ->
                "the run left $batches drawn screen(s) and no run summary (run-*-of-*.json): its draw didn't finish (device.sh's draw timeout?), so none of it is judged"
            manifests == 0 -> "no run here: no run summary (run-*-of-*.json) and no drawn screen"
            drawn == 0 && batches > 0 -> "the run's summary lists none of the $batches screen(s) here: none of them is judged"
            else -> null
        }

        /**
         * Verifies that a batch with an expected `canvas` (especially viewport profiles: `phone`, `narrow`, `compact`, `wide`)
         * was actually captured at `canvas × density` and that GeckoView's page size (`innerWidth`/`innerHeight`)
         * matched the requested screen at Gecko's CSS scale, so a dropped `wm size` can never report `match` at the wrong layout (#2122).
         */
        internal fun viewportSizeError(
            batch: JSONObject,
            web: JSONObject,
            vit: JSONObject,
            wbW: Int, wbH: Int,
            vbW: Int, vbH: Int,
        ): String? {
            listOf("web" to web, "Vitro" to vit).forEach { (side, r) ->
                val ve = r.optString("viewportError")
                if (ve.isNotBlank()) return "$side $ve"
            }
            val canvas = batch.optJSONObject("canvas") ?: return null
            val wantCssW = canvas.optDouble("width", 0.0)
            val wantCssH = canvas.optDouble("height", 0.0)
            val d = canvas.optDouble("density", 0.0)
            if (wantCssW <= 0.0 || wantCssH <= 0.0 || d <= 0.0) return null
            val wantW = (wantCssW * d).roundToInt()
            val wantH = (wantCssH * d).roundToInt()
            val tol = 2
            val problems = ArrayList<String>()
            val wd = web.optJSONObject("dump")
            if (wd != null && wd.has("innerWidth") && wd.has("innerHeight")) {
                // EngineSettings and wm density use whole dpi. Gecko then rounds to whole app units per
                // device px: at 420 dpi a CSS px is 60/23 device px, not 2.625 (#5035).
                val dpi = (d.toFloat() * 160).roundToInt()
                val expectedDpr = 60.0 / GeckoTextCut.appUnitsPerDevPx(dpi / 160f)
                val dpr = wd.optDouble("dpr", d)
                if (dpr.toFloat() != expectedDpr.toFloat()) {
                    problems += "web dpr was $dpr (expected $expectedDpr at $dpi dpi)"
                }
                val cssW = wantW / expectedDpr
                val cssH = wantH / expectedDpr
                val iw = wd.optDouble("innerWidth", 0.0)
                val ih = wd.optDouble("innerHeight", 0.0)
                if (abs(iw - cssW) > tol || abs(ih - cssH) > tol) {
                    problems += "web page was ${iw.roundToInt()}x${ih.roundToInt()} CSS px (expected ${cssW.roundToInt()}x${cssH.roundToInt()})"
                }
            }
            // Capture height on default 1080x5400 card runs can follow a shorter local AVD skin (emulator.mjs displayWarning);
            // viewport profiles always fit inside the skin and must match exact capture dimensions on both engines.
            val checkCapture = batch.has("viewport")
            if (checkCapture) {
                if (wbW > 0 && wbH > 0 && (abs(wbW - wantW) > tol || abs(wbH - wantH) > tol)) {
                    problems += "web capture was ${wbW}x${wbH} px (expected ${wantW}x${wantH})"
                }
                if (vbW > 0 && vbH > 0 && (abs(vbW - wantW) > tol || abs(vbH - wantH) > tol)) {
                    problems += "Vitro capture was ${vbW}x${vbH} px (expected ${wantW}x${wantH})"
                }
                for ((side, r) in listOf("web" to web, "Vitro" to vit)) {
                    val sc = r.optJSONObject("screen") ?: continue
                    val sw = sc.optInt("w", 0); val sh = sc.optInt("h", 0)
                    if (sw > 0 && sh > 0 && (abs(sw - wantW) > tol || abs(sh - wantH) > tol)) {
                        problems += "$side screen was ${sw}x${sh} px (expected ${wantW}x${wantH})"
                    }
                }
            }
            return if (problems.isEmpty()) null else "wrong viewport size: ${problems.distinct().joinToString("; ")}"
        }

        /**
         * Verifies that a chrome parity screen (`batch.chrome`) actually opened and reported its requested surfaces
         * on BOTH renderers (header, open overflow menu, narrow overlay drawer, or docked expanded/collapsed sidebar).
         * Returns a comparison error naming the missing/wrong-state surface and renderer(s), or null when satisfied (#2211).
         */
        internal fun chromeSurfaceError(batch: JSONObject, wd: JSONObject, vd: JSONObject, density: Float): String? {
            val chrome = batch.optJSONObject("chrome") ?: return null
            val action = chrome.optString("action").ifBlank { null }
            val sidebar = chrome.optString("sidebar", "always_hidden").ifBlank { "always_hidden" }
            val viewport = batch.optString("viewport")
            fun regionsCss(dump: JSONObject, scale: Double): Map<String, Double> {
                val out = LinkedHashMap<String, Double>()
                val arr = dump.optJSONArray("regions") ?: return out
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name").ifBlank { continue }
                    val box = o.optJSONObject("box") ?: continue
                    val w = box.optDouble("w", 0.0) / scale
                    val h = box.optDouble("h", 0.0) / scale
                    if (w > 0.0 && h > 0.0) out[name] = w
                }
                return out
            }
            val webRegs = regionsCss(wd, 1.0)
            val vitRegs = regionsCss(vd, density.toDouble())
            val problems = ArrayList<String>()
            fun requireRegion(name: String) {
                val missing = listOfNotNull(
                    if (name !in webRegs) "web" else null,
                    if (name !in vitRegs) "Vitro" else null,
                )
                if (missing.isNotEmpty()) problems += "$name missing in ${missing.joinToString(" and ")}"
            }
            requireRegion("header")
            if (chrome.optBoolean("welcome")) {
                requireRegion("welcome")
                requireRegion("welcome-button")
            }
            when (action) {
                "overflow" -> requireRegion("overflow-menu")
                "drawer" -> requireRegion("sidebar")
                null -> if (viewport != "narrow" && (sidebar == "docked" || sidebar == "auto")) {
                    requireRegion("sidebar")
                    val wantExpanded = sidebar == "docked"
                    val wrong = listOfNotNull(
                        webRegs["sidebar"]?.let { w ->
                            val ok = if (wantExpanded) w >= 160.0 else w in 20.0..120.0
                            if (!ok) "web (${f1(w)} px)" else null
                        },
                        vitRegs["sidebar"]?.let { w ->
                            val ok = if (wantExpanded) w >= 160.0 else w in 20.0..120.0
                            if (!ok) "Vitro (${f1(w)} px)" else null
                        },
                    )
                    if (wrong.isNotEmpty()) {
                        val expected = if (wantExpanded) "docked expanded" else "docked collapsed"
                        problems += "sidebar not $expected in ${wrong.joinToString(" and ")}"
                    }
                }
            }
            return if (problems.isEmpty()) null else "couldn't be compared: requested chrome surface not open: ${problems.joinToString("; ")}"
        }

        /** Combines gate scores across multiple slots of a view, keeping the worst check on every axis. */
        internal fun worse(a: Gates, b: Gates): Gates {
            val aw = (a.weight?.let(::abs) ?: -1.0) / a.weightTol; val bw = (b.weight?.let(::abs) ?: -1.0) / b.weightTol
            val w = if (aw >= bw) a else b
            val cp = if ((a.chromePos ?: -1.0) >= (b.chromePos ?: -1.0)) a else b
            val cc = if ((a.chromeColor ?: -1.0) >= (b.chromeColor ?: -1.0)) a else b
            val ov = if ((a.overflow ?: -1.0) >= (b.overflow ?: -1.0)) a else b
            return Gates(
                max(a.pixel, b.pixel), max(a.ink, b.ink), max(a.region, b.region), minOf(a.ssim, b.ssim),
                w.weight, w.weightText,
                listOfNotNull(a.width, b.width).maxByOrNull(::abs), if ((a.width?.let(::abs) ?: -1.0) >= (b.width?.let(::abs) ?: -1.0)) a.widthText else b.widthText,
                a.textProblems + b.textProblems, listOfNotNull(a.size, b.size).maxOrNull(), w.weightTol, a.unmeasured || b.unmeasured,
                cp.chromePos, cp.chromePosName, cc.chromeColor, cc.chromeColorName, a.chromeMissing + b.chromeMissing,
                ov.overflow, ov.overflowSide, max(a.stray, b.stray), a.widthTol,
                a.colorsChecked + b.colorsChecked, a.fadedNotChecked + b.fadedNotChecked,
                a.fragmentsChecked + b.fragmentsChecked, a.fragmentsNotChecked + b.fragmentsNotChecked,
                listOfNotNull(a.fill, b.fill).maxByOrNull { it.score },
            )
        }

        /**
         * The web dump's `textMasks` of [slot] (lib/devicepage.mjs: what HA's clip lets show of characters no run reads,
         * such as the top device row of a logbook's last entry where the card cuts it), in screen px: CSS px times [dpr],
         * moved by the view's offset ([vx], [vy]), and widened to whole pixels so the row they touch is inside. The ink and
         * shape gates leave them out as they leave out every text box: GeckoView draws such a sliver or drops it by where
         * its picture tiles cut the card, so with it in the shape gate a card's score hung on its place on the screen.
         */
        internal fun textMasks(dump: JSONObject, slot: Int, dpr: Double, vx: Int, vy: Int): List<IntArray> {
            val a = dump.optJSONArray("textMasks") ?: return emptyList()
            return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optInt("slot", -1) == slot }.mapNotNull { it.optJSONObject("box") }.map { b ->
                val x0 = floor(b.getDouble("x") * dpr).toInt(); val y0 = floor(b.getDouble("y") * dpr).toInt()
                val x1 = ceil((b.getDouble("x") + b.getDouble("w")) * dpr).toInt(); val y1 = ceil((b.getDouble("y") + b.getDouble("h")) * dpr).toInt()
                intArrayOf(x0 + vx, y0 + vy, x1 - x0, y1 - y0)
            }
        }

        /** One slot's cropped bitmaps and scores, kept only for the worst slot of a case until its strip is written. */
        private class SlotCapture(
            val index: Int, val type: String?, val web: Bitmap, val vitro: Bitmap,
            val pixel: PixelDiff, val ink: ParityGates.Ink, val inkAll: ParityGates.Ink, val gates: Gates,
        ) {
            fun recycle() { web.recycle(); vitro.recycle(); pixel.image.recycle() }
        }

        /** Normalized distance to the strictest gate (> 1.0 fails, > 1.3 fails clearly), for picking a view's worst card. */
        internal fun slotSeverity(g: Gates): Double {
            val ink = g.ink / ParityGates.MAX_INK_SHARE
            val shape = (1.0 - g.ssim) / (1.0 - ParityGates.MIN_SSIM)
            val region = g.regionScore / ParityGates.MAX_REGION
            val stray = g.stray / StrayColor.LIMIT
            val weight = g.weight?.let { abs(it) / g.weightTol } ?: 0.0
            val width = g.width?.let { abs(it) / g.widthTol } ?: 0.0
            val size = g.size?.let { it / 2.0 } ?: 0.0
            val chromePos = if (g.chromeMissing.isNotEmpty()) 2.0 else (g.chromePos?.let { it / ParityGates.MAX_CHROME_POS } ?: 0.0)
            val chromeColor = g.chromeColor?.let { it / ParityGates.MAX_CHROME_COLOR } ?: 0.0
            val text = if (g.textProblems.isNotEmpty()) 1.0 + g.textProblems.size else 0.0
            return maxOf(ink, shape, region, stray, weight, width, size, chromePos, chromeColor, text)
        }

        /** Whether [candidate] is a worse card than [current]: clear fail > any fail > highest [slotSeverity]. */
        internal fun isWorseSlot(candidate: Gates, current: Gates): Boolean {
            val cClear = candidate.checks(clear = true).isNotEmpty(); val curClear = current.checks(clear = true).isNotEmpty()
            if (cClear != curClear) return cClear
            val cFail = candidate.checks().isNotEmpty(); val curFail = current.checks().isNotEmpty()
            if (cFail != curFail) return cFail
            return slotSeverity(candidate) > slotSeverity(current)
        }

        /** Strip caption for a slot: single-slot cases keep their unit; multi-slot views also name which card is shown. */
        internal fun slotCaption(unit: String, slotIndex: Int, slotCount: Int, slotType: String?, pixel: PixelDiff, ink: ParityGates.Ink, inkAll: ParityGates.Ink): String {
            val where = if (slotCount > 1) "$unit (slot ${slotIndex + 1}/$slotCount${slotType?.let { " $it" } ?: ""})" else unit
            return "$where: ${pct(pixel.tolerant)} differ, ink ${pct(ink.share)} (${pct(inkAll.share)} with text)"
        }

        /** Which cards of a multi-slot view failed their gates, in order, for the report's notes. */
        internal fun failingSlotsNote(failing: List<Triple<Int, String?, Gates>>, slotCount: Int): String? {
            if (failing.isEmpty()) return null
            val listed = failing.take(5).joinToString("; ") { (idx, type, g) ->
                "slot ${idx + 1}/$slotCount${type?.let { " ($it)" } ?: ""}: ${g.failures().joinToString(", ")}"
            }
            val more = if (failing.size > 5) "; …" else ""
            return "failing cards (${failing.size}/$slotCount): $listed$more"
        }

        /** One side's capture: its pixels, [w] x [h], and each slot's rect in them ([rect]: x, y, w, h in screen px). */
        class Capture(val px: IntArray, val w: Int, val h: Int, val rect: (slot: Int) -> IntArray)

        /**
         * What [vIdx]'s islands make of their card ([IslandMiss.outcome]), from Vitro's result [vit]: its `undrawnIslands`
         * (inside one flat fill or only partly composited at the capture) and `missedIslands` (of those, the ones that
         * weren't drawn at the capture). An undrawn island is judged when the web's card it pairs with shows the same
         * ([drewLikeHa], from the two captures [web] and [vitro]).
         */
        internal fun islandOutcome(vit: JSONObject, wIdx: List<Int>, vIdx: List<Int>, web: Capture, vitro: Capture): IslandMiss.Outcome =
            islandOutcome(vit, wIdx, vIdx) { wi, vi, inset -> drewLikeHa(web, web.rect(wi), vitro, vitro.rect(vi), inset, islandRects(vit, vi)) }

        /** Slot [k]'s island rects in Vitro's result [vit] (DeviceParityRun's dump, `islandRects`, screen px); none in an older result. */
        private fun islandRects(vit: JSONObject, k: Int): List<IntArray> =
            vit.optJSONObject("dump")?.optJSONArray("slots")?.optJSONObject(k)?.optJSONArray("islandRects")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optJSONArray(i)?.let { q -> IntArray(4) { q.optInt(it) } } }
            }.orEmpty()

        /**
         * Whether an undrawn island at [vr] in [vitro] shows what HA's card at [wr] in [web] does, inside the [inset]. One
         * flat fill where HA's card shows the same one (a Bubble Card with nothing in it but its empty pill): the island
         * drew what HA draws, so its capture is the card's look. Or black to its bottom on both sides (#1442's test,
         * IslandComposite): HA's card is that black too, so the island drew it, and its capture is judged.
         *
         * For a card holding one or more islands ([islands], their rects in [vitro]), the run checks each island on its
         * own (#1599, #4840: a stack with a native sibling or a lit gap between two islands). Every island black to its
         * bottom or filled with one flat color must match the same place in HA's card, at its offset in the slot.
         */
        internal fun drewLikeHa(web: Capture, wr: IntArray, vitro: Capture, vr: IntArray, inset: Int, islands: List<IntArray> = emptyList()): Boolean {
            if (islands.isEmpty()) {
                return sameFlatFill(flatFill(web.px, web.w, web.h, wr, inset), flatFill(vitro.px, vitro.w, vitro.h, vr, inset)) ||
                    blackBottom(web.px, web.w, web.h, wr, inset) && blackBottom(vitro.px, vitro.w, vitro.h, vr, inset)
            }
            fun offset(ir: IntArray) = intArrayOf(wr[0] + ir[0] - vr[0], wr[1] + ir[1] - vr[1], ir[2], ir[3])
            val black = islands.filter { blackBottom(vitro.px, vitro.w, vitro.h, it, inset) }
            val flat = islands.mapNotNull { ir -> flatFill(vitro.px, vitro.w, vitro.h, ir, inset)?.let { ir to it } }
            if (black.isEmpty() && flat.isEmpty()) {
                return blackBottom(web.px, web.w, web.h, wr, inset) && blackBottom(vitro.px, vitro.w, vitro.h, vr, inset)
            }
            return black.all { ir -> blackBottom(web.px, web.w, web.h, offset(ir), inset) } &&
                flat.all { (ir, fill) -> sameFlatFill(flatFill(web.px, web.w, web.h, offset(ir), inset), fill) }
        }

        private fun islandOutcome(vit: JSONObject, wIdx: List<Int>, vIdx: List<Int>, drewLikeHa: (wi: Int, vi: Int, inset: Int) -> Boolean): IslandMiss.Outcome {
            fun ints(key: String) = vit.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }.orEmpty()
            val undrawn = ints("undrawnIslands")
            if (undrawn.isEmpty()) return IslandMiss.Outcome.DRAWN
            val inset = (8 * vit.getJSONObject("screen").getDouble("density")).toInt()
            return IslandMiss.outcome(undrawn, ints("missedIslands"), wIdx, vIdx) { wi, vi -> drewLikeHa(wi, vi, inset) }
        }

        /**
         * Why a card with a missed island couldn't be compared: why each of its slots [vIdx] that was missed wasn't drawn
         * (DeviceParityRun's `missedWhy`), the island wait's count from [vit], and whether [batch] was drawn a second time
         * (for any reason). The cause is the run's best guess: an emulator miss and a page that never finishes look alike.
         */
        /**
         * What a screen's batch.json (or the manifest's `adb` entry) says of the draws the emulator's adb connection
         * dropped during (device.mjs, lib/adbdrop.mjs: `{redraws, drops, gaveUp?}`), for each of its cards, or null when
         * none did. The capture judged is always one whose draw saw no drop.
         */
        fun adbRedrawNote(batch: JSONObject): String? {
            val adb = batch.optJSONObject("adb") ?: batch.takeIf { it.has("redraws") } ?: return null
            val n = adb.optInt("redraws")
            if (n <= 0) return null
            val drops = adb.optJSONArray("drops")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val what = if (drops.isEmpty()) "" else " (${drops.joinToString("; ")})"
            return if (adb.optBoolean("gaveUp")) "the emulator's adb connection dropped during each of its ${n + 1} draws$what: not compared"
            else "drawn again $n time${if (n == 1) "" else "s"} after the emulator's adb connection dropped while it drew$what"
        }

        fun islandMissError(vit: JSONObject, batch: JSONObject, vIdx: List<Int>): String {
            val missed = vit.optJSONArray("missedIslands")
            val why = vit.optJSONArray("missedWhy")
            val whys = (0 until (missed?.length() ?: 0)).filter { missed!!.getInt(it) in vIdx }.mapNotNull { why?.optString(it)?.takeIf { w -> w.isNotEmpty() } }.distinct()
            val w = vit.optJSONObject("islands")
            return "couldn't be compared: an island of it wasn't drawn at the capture" +
                (if (whys.isNotEmpty()) " (${whys.joinToString("; ")})" else "") +
                (w?.let { "; the screen's islands: ${it.optInt("drawn")} of ${it.optInt("total")} drawn when the ${it.optLong("ms") / 1000} s wait ended, ${it.optString("outcome")}" } ?: "") +
                (if (batch.optString("redrawn").isNotEmpty()) ", on the screen's second draw too" else "")
        }

        /** The one color a slot's inside ([r] less [inset] on every side) is filled with, or null when it holds more (DeviceParityRun's `flat`). */
        private fun flatFill(px: IntArray, w: Int, h: Int, r: IntArray, inset: Int): Int? {
            val x = r[0] + inset; val y = r[1] + inset; val rw = r[2] - 2 * inset; val rh = r[3] - 2 * inset
            if (rw <= 0 || rh <= 0 || w <= 0 || h <= 0) return null
            val x0 = maxOf(x, 0); val y0 = maxOf(y, 0)
            val x1 = minOf(x + rw, w); val y1 = minOf(y + rh, h)
            if (x1 <= x0 || y1 <= y0) return null
            val first = px[y0 * w + x0]
            for (yy in y0 until y1 step 3) for (xx in x0 until x1 step 3) if (!near(px[yy * w + xx], first)) return null
            return first
        }

        private fun sameFlatFill(a: Int?, b: Int?): Boolean = a != null && b != null && near(a, b)

        /** Whether a slot's inside ([r] less [inset]) is pure black over its bottom [inset] rows or more (DeviceParityRun's `partlyComposited`). */
        private fun blackBottom(px: IntArray, w: Int, h: Int, r: IntArray, inset: Int): Boolean =
            dev.glassworks.engine.vitro.device.IslandComposite.partlyComposited(px, w, h, r[0] + inset, r[1] + inset, r[2] - 2 * inset, r[3] - 2 * inset, inset)

        /** Within 24 levels over the three channels (`Color.red` and so on as bit masks, so plain JVM tests run it). */
        private fun near(a: Int, b: Int): Boolean =
            abs((a shr 16 and 0xff) - (b shr 16 and 0xff)) + abs((a shr 8 and 0xff) - (b shr 8 and 0xff)) + abs((a and 0xff) - (b and 0xff)) <= 24

        /** How far past a gate a card the known list doesn't hold must be to fail the run ([Gates.checks]). */
        const val CLEAR_MARGIN = 1.3

        /** The card widths, CSS px: tools/vitro-parity/lib/batches.mjs's WIDTHS (batches.test.mjs checks they agree). */
        val WIDTHS = listOf(150, 324, 498, 672)

        /** Every check a card can fail, as device-known.json and report_issues.py name them. */
        val CHECKS = listOf("cards", "ink", "shape", "region", "stray", "weight", "width", "size", "chrome-pos", "chrome-color", "overflow", "text-missing", "text-extra", "text-cut", "text-chars", "text")

        /** Panel and bottom-sheet viewport unit keys (lib/batches.mjs's VIEWPORTS, #2122). */
        val VIEWPORT_UNITS = listOf("small", "handset", "phone", "square", "narrow", "compact", "wide", "phone-tall", "wide-tall")

        fun widthKey(width: Int?) = if (width == null) "view" else "w$width"

        /**
         * When the two sides' More Info dialogs took different modes (HA's dialog against a bottom-sheet), what each
         * page's `ha-more-info-dialog` saw each time it connected: the parity extension's `dialogMounts` (content.js
         * recordDialogMounts), where HA's `ha-adaptive-dialog` picks its mode (#2884). Null when the modes agree or a
         * side has none. A note for the next catch, never a verdict: [judge] reads no notes.
         */
        internal fun dialogModeNote(webSlot: JSONObject, webDump: JSONObject, vitroSlot: JSONObject, vitroDump: JSONObject): String? {
            val web = webSlot.optString("mode"); val vitro = vitroSlot.optString("mode")
            if (web.isEmpty() || vitro.isEmpty() || web == vitro) return null
            fun connects(dump: JSONObject): String {
                val a = dump.optJSONArray("dialogMounts")
                val mounts = if (a == null) emptyList() else (0 until a.length()).mapNotNull(a::optJSONObject)
                if (mounts.isEmpty()) return "none noted"
                return mounts.joinToString(", ") { m ->
                    "${m.optLong("at")} ms ${m.optInt("w")}x${m.optInt("h")} query ${if (m.optBoolean("sheetQuery")) "yes" else "no"} ${m.optString("mode")}"
                }
            }
            return "More Info's mode differs (diagnostic only): the web's $web, Vitro's $vitro. ha-more-info-dialog connects " +
                "(ms after navigation, CSS window, HA's bottom-sheet query, mode): web ${connects(webDump)}; Vitro ${connects(vitroDump)}"
        }

        /**
         * When HA's page on both sides (a hand-off: Vitro's own sheet has no video list) leaves its camera videos in states
         * that draw differently, paused or playing, with or without controls (GeckoView draws a play button on a paused
         * video with controls, whoever paused it), each side's videos as the probe left them (devicepage.mjs `videos`,
         * #2884). Null when they draw the same. A note, never a verdict: [judge] reads no notes.
         */
        internal fun videoStateNote(webDump: JSONObject, vitroDump: JSONObject): String? {
            val webList = webDump.optJSONArray("videos") ?: return null
            val vitroList = vitroDump.optJSONArray("videos") ?: return null
            fun list(a: JSONArray) = (0 until a.length()).mapNotNull(a::optJSONObject)
            val web = list(webList); val vitro = list(vitroList)
            fun look(v: JSONObject) = v.optBoolean("paused") to v.optBoolean("controls")
            if (web.map(::look) == vitro.map(::look)) return null
            fun line(videos: List<JSONObject>) = if (videos.isEmpty()) "none" else videos.joinToString(", ") { v ->
                "${v.optString("player")} ${if (v.optBoolean("paused")) "paused" else "playing"} ${v.optInt("readyState")} " +
                    "${if (v.optBoolean("controls")) "controls" else "no controls"} ${if (v.optBoolean("held")) "held" else "not held"} " +
                    if (v.optBoolean("refused")) "refused" else "not refused"
            }
            return "A camera video differs at capture (diagnostic only; player, paused, readyState, controls, held by the probe, " +
                "play refused): web ${line(web)}; Vitro ${line(vitro)}"
        }

        /** A More Info case's one comparison, its dialog, in keys and reports (lib/batches.mjs's DIALOG_KEY). */
        const val DIALOG = "dialog"

        /** [ParityGates.weightTolerance] at 1.5x. */
        fun weightTolerance(text: String): Double = ParityGates.weightTolerance(text, 1.5f)

        /** A text problem's check (report_issues.py's TEXT_KINDS). */
        fun textCheck(problem: String) = when {
            problem.startsWith("not in Vitro") -> "text-missing"
            problem.startsWith(ParityGates.EXTRA.trim()) || problem.startsWith("extra in Vitro") -> "text-extra"
            problem.startsWith("cut differently") -> "text-cut"
            problem.startsWith("shows other characters") -> "text-chars"
            else -> "text"
        }

        // Number, not Double: a JSON value can come back as an Integer.
        fun pct(v: Number) = "%.1f%%".format(v.toDouble() * 100)
        fun signed(v: Number) = (if (v.toDouble() >= 0) "+" else "") + "%.1f%%".format(v.toDouble() * 100)
        fun f1(v: Number) = "%.1f".format(v.toDouble())
        fun f2(v: Number) = "%.2f".format(v.toDouble())
    }
}
