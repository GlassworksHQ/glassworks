/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The device parity run's comparison (tools/vitro-parity/device.mjs draws the screens on an emulator): for every card,
 * the web engine's render (HA's frontend in GeckoView) against Vitro's, from the same emulator, with [ParityDiff]'s
 * pixels and [ParityGates]' strict gates: ink share, the visible text exactly, each text run's weight and width, and
 * the worst ink square's shape.
 *
 * With the host harness's report (`-PvitroDeviceParityHost=<dir>`, VitroParityHarnessTest's output for the same cases)
 * it also scores the host's own crops with the same gates, and sorts each card's differences into real on the device,
 * only on the host (desktop Chromium against Robolectric), or both.
 *
 *   ./gradlew :engine-vitro:testDebugUnitTest --tests '*DeviceParityReportTest*' -PvitroDeviceParity=<device.mjs --out>
 *
 * Writes build/reports/vitro-parity-device/<frame>/index.html (report.md, report.json). Fails on a card the run
 * couldn't draw or measure; a difference past a gate is reported, not failed, until the device run has a baseline.
 * Skipped without `-PvitroDeviceParity`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityReportTest {
    private val corpus = File(RepoFiles.root, "engines/engine-vitro/src/test/parity")

    /** One side's text run, in screen px. */
    private fun runs(dump: JSONObject, slot: Int, toPx: (JSONObject) -> IntArray?): List<ParityGates.Run> {
        val out = ArrayList<ParityGates.Run>()
        val a = dump.optJSONArray("texts") ?: return out
        for (i in 0 until a.length()) {
            val t = a.getJSONObject(i)
            if (t.optInt("slot", -1) != slot) continue
            out += ParityGates.Run(
                visible = t.optString("visible"), text = t.optString("text"), lines = t.optInt("lines", 1),
                box = t.optJSONObject("box")?.let(toPx), size = t.optDouble("size", 0.0), weight = t.optInt("weight", 400),
            )
        }
        return out
    }

    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    private fun crop(px: IntArray, w: Int, h: Int, x: Int, y: Int, cw: Int, ch: Int): IntArray {
        val fill = px[(y.coerceIn(0, h - 1)) * w + x.coerceIn(0, w - 1)]
        return IntArray(cw * ch) { i ->
            val xx = x + i % cw; val yy = y + i / cw
            if (xx in 0 until w && yy in 0 until h) px[yy * w + xx] else fill
        }
    }

    private fun bitmap(px: IntArray, w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }

    /** A card's gates on one side pair (device or host), in numbers. */
    data class Gates(
        val pixel: Double, val ink: Double, val region: Double, val ssim: Double,
        /** Worst weight and width ratio − 1 among runs with the same visible text, and the run it is. */
        val weight: Double?, val weightText: String?, val width: Double?, val widthText: String?,
        val textProblems: List<String>, val size: Double?,
    ) {
        fun failures(): List<String> = buildList {
            if (ink > ParityGates.MAX_INK_SHARE) add("ink ${pct(ink)}")
            if (ssim < ParityGates.MIN_SSIM) add("shape SSIM ${f2(ssim)}")
            if (weight != null && abs(weight) > ParityGates.MAX_WEIGHT) add("weight ${signed(weight)} (“${weightText?.take(30)}”)")
            if (width != null && abs(width) > ParityGates.MAX_WIDTH) add("width ${signed(width)} (“${widthText?.take(30)}”)")
            if (textProblems.isNotEmpty()) add("text: ${textProblems.size}")
            if (size != null && size > 2.0) add("size Δ${f1(size)} px")
        }
        fun json() = JSONObject().put("pixel", pixel).put("ink", ink).put("region", region).put("ssim", ssim)
            .put("weight", weight ?: JSONObject.NULL).put("weightText", weightText ?: JSONObject.NULL)
            .put("width", width ?: JSONObject.NULL).put("widthText", widthText ?: JSONObject.NULL)
            .put("textProblems", JSONArray(textProblems)).put("size", size ?: JSONObject.NULL).put("fails", JSONArray(failures()))
    }

    data class Card(
        val frame: String, val case: String, val batch: String, val gates: Gates?, val host: Gates?, val hostStatus: String?,
        val image: String?, val notes: List<String>, val error: String? = null,
        /** A difference the gates can't score: a card one side draws and the other doesn't. */
        val finding: String? = null,
    ) {
        /** What fails on the device: the gates' failures and [finding]. */
        val deviceFails: List<String> get() = listOfNotNull(finding) + gates?.failures().orEmpty()

        val verdict: String get() {
            if (error != null) return "error"
            val d = deviceFails.isNotEmpty()
            val h = host?.failures().orEmpty().isNotEmpty() || hostStatus in setOf("regression", "drift", "open")
            return when {
                host == null && hostStatus == null -> if (d) "differs" else "match"
                d && h -> "both"
                d -> "device only"
                h -> "host only"
                else -> "match"
            }
        }
    }

    /** The worst weight and width ratios over [pairs], each side's profile from its own screenshot. */
    private fun profiles(pairs: List<ParityGates.TextPair>, a: IntArray, aw: Int, ah: Int, b: IntArray, bw: Int, bh: Int, sameBox: Boolean, density: Float): List<Pair<String, Pair<Double, Double>>> =
        pairs.mapNotNull { p ->
            val v = p.vitro ?: return@mapNotNull null
            if (p.problems.isNotEmpty() || p.web.visible.trim() != v.visible.trim()) return@mapNotNull null
            val wb = p.web.box ?: return@mapNotNull null
            val vb = (if (sameBox) wb else v.box) ?: return@mapNotNull null
            val pw = ParityGates.inkProfile(a, aw, ah, wb) ?: return@mapNotNull null
            val pv = ParityGates.inkProfile(b, bw, bh, vb) ?: return@mapNotNull null
            if (pw.width < 4 || pv.width < 4) return@mapNotNull null
            // A width within a glyph's rounding counts as the same ([ParityGates.MIN_WIDTH_SLACK_CSS]).
            val width = if (abs(pv.width - pw.width) <= ParityGates.MIN_WIDTH_SLACK_CSS * density) 0.0 else pv.width.toDouble() / pw.width - 1
            p.web.visible to ((pv.weight / pw.weight - 1) to width)
        }

    private fun worst(list: List<Pair<String, Pair<Double, Double>>>, pick: (Pair<Double, Double>) -> Double): Pair<Double, String>? =
        list.maxByOrNull { abs(pick(it.second)) }?.let { pick(it.second) to it.first }

    @Test
    fun report() {
        val dirName = System.getProperty("vitro.device.dir")
        assumeTrue("no -PvitroDeviceParity: tools/vitro-parity/device.sh runs this after the emulator", dirName != null)
        val dir = File(dirName!!)
        val hostDir = System.getProperty("vitro.device.host")?.let(::File)
        val outRoot = System.getProperty("vitro.device.report")?.let(::File) ?: File(RepoFiles.root, "engines/engine-vitro/build/reports/vitro-parity-device")
        val errors = ArrayList<String>()
        val hostResults = hostDir?.let { File(it, "report.json") }?.takeIf { it.isFile }?.let { f ->
            val a = JSONObject(f.readText()).getJSONArray("results")
            (0 until a.length()).map { a.getJSONObject(it) }.associateBy { "${it.getString("frame")}/${it.getString("case")}" }
        }.orEmpty()
        for (frameDir in dir.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }) {
            val frame = frameDir.name
            val cards = ArrayList<Card>()
            val skipped = LinkedHashMap<String, String>()
            val failed = LinkedHashMap<String, String>()
            // What the app's log said when a card failed alone (device.mjs: its last crash, kill and error lines).
            val failedLog = HashMap<String, String>()
            // The screens this run drew: the ones its shards' manifests list (an output folder can hold an older run's).
            val drawn = HashSet<String>()
            frameDir.listFiles().orEmpty().filter { it.name.startsWith("run-") && it.name.endsWith(".json") }.forEach { f ->
                val o = JSONObject(f.readText())
                o.optJSONObject("screenMs")?.keys()?.forEach { drawn += it }
                o.optJSONObject("skipped")?.let { s -> s.keys().forEach { skipped[it] = s.getString(it) } }
                o.optJSONObject("failures")?.let { s ->
                    s.keys().forEach {
                        val f = s.getJSONObject(it)
                        failed[it] = f.optString("why") + if (f.optInt("attempts") > 1) " (${f.optInt("attempts")} attempts)" else ""
                        f.optString("log").takeIf { l -> l.isNotBlank() }?.let { l -> failedLog[it] = l }
                    }
                }
            }
            val outDir = File(outRoot, frame).apply { mkdirs() }
            for (b in frameDir.listFiles().orEmpty().filter { File(it, "batch.json").isFile && it.name in drawn }.sortedBy { it.name }) {
                val batch = JSONObject(File(b, "batch.json").readText())
                val web = JSONObject(File(b, "web.json").readText())
                val vit = JSONObject(File(b, "vitro.json").readText())
                val wb = BitmapFactory.decodeFile(File(b, "web.png").path)
                val vb = BitmapFactory.decodeFile(File(b, "vitro.png").path)
                val wpx = pixels(wb); val vpx = pixels(vb)
                val density = web.getJSONObject("screen").getDouble("density").toFloat()
                val wd = web.getJSONObject("dump"); val vd = vit.getJSONObject("dump")
                val dpr = wd.optDouble("dpr", density.toDouble())
                val vx = wd.optInt("viewX", 0); val vy = wd.optInt("viewY", 0)
                fun webPx(o: JSONObject) = intArrayOf((o.getDouble("x") * dpr).roundToInt() + vx, (o.getDouble("y") * dpr).roundToInt() + vy, (o.getDouble("w") * dpr).roundToInt(), (o.getDouble("h") * dpr).roundToInt())
                fun vitroPx(o: JSONObject) = intArrayOf(o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h"))
                val ws = wd.getJSONArray("slots").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                val vs = vd.getJSONArray("slots").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                val ids = batch.getJSONArray("cases").let { a -> (0 until a.length()).map { a.getString(it) } }
                val view = ids.size == 1 && batch.getJSONObject("view").optString("type") != "sections" || ws.all { it.optInt("section", -1) < 0 }
                for ((k, id) in ids.withIndex()) {
                    val notes = ArrayList<String>()
                    if (!web.optBoolean("stable")) notes += "the web render was still moving"
                    if (!vit.optBoolean("stable")) notes += "Vitro's render was still moving"
                    if (!vd.optBoolean("native", true)) {
                        // Not a failure: Vitro's compat rule hands this card's view to HA's frontend on the device, as a
                        // panel would. Listed with the cards the device run doesn't compare.
                        skipped[id] = "HA's frontend draws it on the device: Vitro's compat rule hands its view over" +
                            (if (ParityCaseRoute.declared(corpus, id) == "native") " (the case says `route: native`)" else "")
                        continue
                    }
                    // A side that never became ready (its budget ran out first) shows nothing to score: its cards couldn't
                    // be compared, which fails the run (a card Vitro hands to HA's frontend is the exception, above).
                    val unready = listOf("web" to web, "Vitro" to vit).filter { !it.second.optBoolean("ready", true) }
                    if (unready.isNotEmpty()) {
                        cards += Card(frame, id, b.name, null, null, null, null, notes,
                            unready.joinToString { (side, r) -> "the $side side never became ready (${r.optLong("ms")} ms)" })
                        continue
                    }
                    val wIdx = ws.indices.filter { view || ws[it].optInt("section") == k }
                    val vIdx = vs.indices.filter { view || vs[it].optInt("section") == k }
                    // Unequal slot counts: the unpaired slots aren't scored below, so the count itself is the finding.
                    val slotFinding = if (wIdx.size != vIdx.size) "the web shows ${wIdx.size} card slot(s), Vitro ${vIdx.size}" else null
                    if (wIdx.isEmpty() && vIdx.isEmpty()) { cards += Card(frame, id, b.name, null, null, null, null, notes + "no card on either side"); continue }
                    // A card one side draws and the other doesn't (HA's "Configuration error" card for a config it refuses,
                    // where Vitro draws nothing): a difference to report, not a card the run couldn't compare.
                    if (wIdx.isEmpty() || vIdx.isEmpty()) {
                        val only = if (wIdx.isEmpty()) "Vitro draws a card the web doesn't" else "the web draws a card Vitro doesn't"
                        cards += Card(frame, id, b.name, null, null, null, null, notes, finding = only)
                        continue
                    }
                    // One row per case: its slots, worst over them.
                    var gates: Gates? = null
                    var image: String? = null
                    for ((n, pair) in wIdx.zip(vIdx).withIndex()) {
                        val (wi, vi) = pair
                        val wr = webPx(ws[wi]); val vr = vitroPx(vs[vi])
                        val m = (8 * density).roundToInt()
                        val cw = max(wr[2], vr[2]) + 2 * m; val ch = max(wr[3], vr[3]) + 2 * m
                        val a = crop(wpx, wb.width, wb.height, wr[0] - m, wr[1] - m, cw, ch)
                        val c = crop(vpx, vb.width, vb.height, vr[0] - m, vr[1] - m, cw, ch)
                        val sw = max(1, (cw / density).roundToInt()); val sh = max(1, (ch / density).roundToInt())
                        val ab = bitmap(a, cw, ch); val cb = bitmap(c, cw, ch)
                        val pixel = ParityDiff.compare(ab, cb, sw, sh)
                        val webRuns = runs(wd, wi, ::webPx); val vitroRuns = runs(vd, vi, ::vitroPx)
                        // Each side's text boxes, in the crop: the text gates judge text, so ink share and shape leave
                        // them out (a glyph's subpixel placement differs between the engines by design).
                        val described = vd.optJSONArray("described")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                            .orEmpty().filter { it.optInt("slot", -1) == vi }.map { it.optString("text") }
                        val island = vs[vi].optBoolean("island")
                        val pairs = if (island) emptyList() else ParityGates.matchTexts(webRuns, vitroRuns, described)
                        // Text Vitro shows and the web doesn't stays in the ink and shape checks: only text both sides show
                        // is left to the text gates. A Vitro run that holds both keeps its matched part masked.
                        val extra = pairs.filter { p -> p.problems.any { it.startsWith(ParityGates.EXTRA) } }.associate { it.web to it.extra }
                        val textBoxes = webRuns.mapNotNull { it.box?.let { r -> intArrayOf(r[0] - (wr[0] - m), r[1] - (wr[1] - m), r[2], r[3]) } } +
                            vitroRuns.flatMap { run -> extra[run]?.let { ParityGates.matchedBoxes(run, it) } ?: listOfNotNull(run.box) }
                                .map { r -> intArrayOf(r[0] - (vr[0] - m), r[1] - (vr[1] - m), r[2], r[3]) }
                        val ink = ParityGates.inkShare(ParityDiff.downsample(ab, sw, sh), ParityDiff.downsample(cb, sw, sh), pixel.differs,
                            ParityGates.boxMask(textBoxes, sw, sh, cw.toDouble() / sw, ch.toDouble() / sh))
                        val inkAll = ParityGates.inkShare(ParityDiff.downsample(ab, sw, sh), ParityDiff.downsample(cb, sw, sh), pixel.differs)
                        val shape = ParityGates.worstSsim(a, c, cw, ch, density, textBoxes)
                        if (island) notes += "an island: its web page draws its text inside Vitro, so the text gates don't apply"
                        val prof = profiles(pairs, wpx, wb.width, wb.height, vpx, vb.width, vb.height, sameBox = false, density = density)
                        val wt = worst(prof) { it.first }; val wd2 = worst(prof) { it.second }
                        val size = max(abs(wr[2] - vr[2]), abs(wr[3] - vr[3])) / density.toDouble()
                        val g = Gates(pixel.tolerant, ink.share, pixel.region, shape.ssim, wt?.first, wt?.second, wd2?.first, wd2?.second,
                            pairs.flatMap { it.problems }, size)
                        gates = gates?.let { old -> worse(old, g) } ?: g
                        if (n == 0) {
                            image = "img/$id.png"
                            val side = ParityDiff.sideBySide(ab, cb, pixel.image, "${pct(pixel.tolerant)} differ, ink ${pct(ink.share)} (${pct(inkAll.share)} with text)", density, listOf("Web (GeckoView)", "Vitro", "Diff"))
                            File(outDir, image).apply { parentFile.mkdirs() }.outputStream().use { side.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                    }
                    val hostEntry = hostResults["$frame/$id"]
                    val host = hostEntry?.let { hostGates(frame, id, it, hostDir!!) }
                    cards += Card(frame, id, b.name, gates, host, hostEntry?.optString("status")?.let(::hostStatus), image, notes, finding = slotFinding)
                }
            }
            for ((id, why) in failed) {
                cards += Card(frame, id, "", null, null, null, null, emptyList(), "the device run's $why: this card alone")
                errors += "$frame/$id: $why" + failedLog[id]?.let { log -> "\n" + log.lines().takeLast(25).joinToString("\n") { "    $it" } }.orEmpty()
            }
            cards.filter { it.error != null && it.case !in failed }.forEach { errors += "${it.frame}/${it.case}: ${it.error}" }
            write(outDir, frame, cards, skipped)
            println("Vitro device parity ($frame): ${cards.size} cards; " + cards.groupingBy { it.verdict }.eachCount().entries.joinToString { "${it.value} ${it.key}" } +
                "; ${skipped.size} not run on the device; report: ${File(outDir, "index.html")}")
        }
        // Printed as well: Gradle shows a failed test's message only in its report, not in CI's log.
        if (errors.isNotEmpty()) println("Vitro device parity: couldn't compare:\n" + errors.joinToString("\n"))
        if (errors.isNotEmpty()) throw AssertionError("Vitro device parity: ${errors.size} card(s) couldn't be compared:\n" + errors.joinToString("\n"))
    }

    /** A corpus case's declared `route`, for the note on a case the device routes elsewhere. */
    private object ParityCaseRoute {
        fun declared(corpus: File, id: String): String =
            File(corpus, "corpus/$id.json").takeIf { it.isFile }?.let { JSONObject(it.readText()).optString("route", "native") } ?: "native"
    }

    private fun hostStatus(s: String) = when (s) { "known drift", "drift" -> "drift"; "open bug", "open" -> "open"; else -> s }

    private fun worse(a: Gates, b: Gates) = Gates(
        max(a.pixel, b.pixel), max(a.ink, b.ink), max(a.region, b.region), minOf(a.ssim, b.ssim),
        listOfNotNull(a.weight, b.weight).maxByOrNull(::abs), if ((a.weight?.let(::abs) ?: -1.0) >= (b.weight?.let(::abs) ?: -1.0)) a.weightText else b.weightText,
        listOfNotNull(a.width, b.width).maxByOrNull(::abs), if ((a.width?.let(::abs) ?: -1.0) >= (b.width?.let(::abs) ?: -1.0)) a.widthText else b.widthText,
        a.textProblems + b.textProblems, listOfNotNull(a.size, b.size).maxOrNull(),
    )

    /**
     * The same gates on the host harness's crops: HA's reference (desktop Chromium) and Vitro's Robolectric render,
     * which the host report's side-by-side image holds next to it. Both crops sit at HA's card position, so each text
     * run's box is HA's on both sides. The host has no visible-text dump of Vitro's, so its text gate is left out.
     */
    private fun hostGates(frame: String, id: String, entry: JSONObject, hostDir: File): Gates? {
        val img = entry.optString("image").takeIf { it.isNotBlank() } ?: return null
        val side = BitmapFactory.decodeFile(File(hostDir, img).path) ?: return null
        val refPng = File(corpus, "refs/$frame/$id.png"); val refJson = File(corpus, "refs/$frame/$id.json")
        if (!refPng.isFile || !refJson.isFile) return null
        val ref = BitmapFactory.decodeFile(refPng.path)
        val density = ParityFrame.load().first { it.id == frame }.density
        val gap = (8 * density).roundToInt(); val head = (22 * density).roundToInt()
        if (side.width < ref.width * 2 + gap * 2 || side.height < head + ref.height) return null
        val w = ref.width; val h = ref.height
        val a = pixels(ref)
        val c = IntArray(w * h).also { side.getPixels(it, 0, w, gap * 2 + w, head, w, h) }
        val sw = max(1, (w / density).roundToInt()); val sh = max(1, (h / density).roundToInt())
        val ab = bitmap(a, w, h); val cb = bitmap(c, w, h)
        val pixel = ParityDiff.compare(ab, cb, sw, sh)
        val rj = JSONObject(File(refJson.path).readText())
        val clip = rj.getJSONObject("clip")
        val slots = rj.getJSONArray("slots")
        val texts = rj.optJSONArray("texts") ?: JSONArray()
        val runs = (0 until texts.length()).map { texts.getJSONObject(it) }.mapNotNull { t ->
            val s = slots.optJSONObject(t.optInt("slot", 0)) ?: return@mapNotNull null
            val x = ((s.getDouble("x") + t.getDouble("x") - clip.getDouble("x")) * density).roundToInt()
            val y = ((s.getDouble("y") + t.getDouble("y") - clip.getDouble("y")) * density).roundToInt()
            ParityGates.Run(t.getString("text"), t.getString("text"), 1, intArrayOf(x, y, (t.getDouble("w") * density).roundToInt(), (t.getDouble("h") * density).roundToInt()), t.optDouble("size"), t.optInt("weight"))
        }
        val boxes = runs.mapNotNull { it.box }
        val inkText = ParityGates.inkShare(ParityDiff.downsample(ab, sw, sh), ParityDiff.downsample(cb, sw, sh), pixel.differs,
            ParityGates.boxMask(boxes, sw, sh, w.toDouble() / sw, h.toDouble() / sh))
        val shapeText = ParityGates.worstSsim(a, c, w, h, density, boxes)
        val pairs = runs.map { ParityGates.TextPair(it, it, emptyList()) }
        val prof = profiles(pairs, a, w, h, c, w, h, sameBox = true, density = density)
        val wt = worst(prof) { it.first }; val wd = worst(prof) { it.second }
        return Gates(pixel.tolerant, inkText.share, pixel.region, shapeText.ssim, wt?.first, wt?.second, wd?.first, wd?.second, emptyList(),
            entry.opt("bounds").let { if (it is Number) it.toDouble() else null })
    }

    private fun write(dir: File, frame: String, cards: List<Card>, skipped: Map<String, String>) {
        val order = listOf("error", "device only", "both", "differs", "host only", "match")
        val sorted = cards.sortedWith(compareBy<Card> { order.indexOf(it.verdict) }.thenBy { it.case })
        // The host harness's shape too (`results`, with a status per card), for tools/vitro-parity/summary.py: a card
        // the run couldn't draw or compare is an error, a device difference open.json already lists is open, any other
        // device difference is listed as a regression (a finding; the job fails only on errors), the rest match.
        val open = File(corpus, "open.json").takeIf { it.isFile }?.let { JSONObject(it.readText()) }
        fun status(c: Card) = when {
            c.error != null -> "error"
            c.deviceFails.isEmpty() -> "match"
            open?.has("$frame/${c.case}") == true -> "open"
            else -> "regression"
        }
        val results = JSONArray(sorted.map { c ->
            JSONObject().put("frame", frame).put("case", c.case).put("status", status(c))
                .put("reasons", JSONArray(listOfNotNull(c.error) + c.deviceFails + c.gates?.textProblems.orEmpty().take(3)))
                .put("image", c.image ?: JSONObject.NULL)
        })
        File(dir, "report.json").writeText(JSONObject().put("frame", frame).put("results", results).put("cards", JSONArray(sorted.map { c ->
            JSONObject().put("case", c.case).put("batch", c.batch).put("verdict", c.verdict)
                .put("device", c.gates?.json() ?: JSONObject.NULL).put("host", c.host?.json() ?: JSONObject.NULL)
                .put("hostStatus", c.hostStatus ?: JSONObject.NULL).put("notes", JSONArray(c.notes)).put("error", c.error ?: JSONObject.NULL)
                .put("image", c.image ?: JSONObject.NULL)
        })).put("skipped", JSONObject(skipped as Map<*, *>)).toString(1) + "\n")
        val counts = sorted.groupingBy { it.verdict }.eachCount().entries.joinToString(", ") { "${it.value} ${it.key}" }
        File(dir, "report.md").writeText(buildString {
            appendLine("# Vitro device parity: $frame")
            appendLine()
            appendLine("$counts. Gates: ink ≤ ${pct(ParityGates.MAX_INK_SHARE)}, shape SSIM ≥ ${ParityGates.MIN_SSIM}, weight ±${pct(ParityGates.MAX_WEIGHT)}, width ±${pct(ParityGates.MAX_WIDTH)}, visible text exact, size ≤ 2 px.")
            appendLine()
            appendLine("| Verdict | Case | Device ink | Device SSIM | Device weight | Device width | Text | Host ink | Host SSIM | Host weight | Host width | Host status | Fails |")
            appendLine("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---|")
            for (c in sorted) {
                val d = c.gates; val h = c.host
                val fails = (c.deviceFails.map { "device $it" } + h?.failures().orEmpty().map { "host $it" } + listOfNotNull(c.error)).joinToString("; ").replace("|", "\\|")
                appendLine("| ${c.verdict} | ${c.case} | ${d?.let { pct(it.ink) } ?: ""} | ${d?.let { f2(it.ssim) } ?: ""} | ${d?.weight?.let(::signed) ?: ""} | ${d?.width?.let(::signed) ?: ""} | ${d?.textProblems?.size ?: ""} | ${h?.let { pct(it.ink) } ?: ""} | ${h?.let { f2(it.ssim) } ?: ""} | ${h?.weight?.let(::signed) ?: ""} | ${h?.width?.let(::signed) ?: ""} | ${c.hostStatus ?: ""} | $fails |")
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
.v-error,.v-device-only,.v-both,.v-differs{background:#fee2e2;color:#991b1b}.v-host-only{background:#fef3c7;color:#92400e}.v-match{background:#dcfce7;color:#166534}
img{max-width:100%;height:auto;margin-top:8px;border-radius:6px}
ul{margin:6px 0 0;padding-left:18px;color:var(--mu)}
</style></head><body>""")
            append("<h1>Vitro device parity: ${esc(frame)}</h1><p>${esc(counts)}. Each card drawn on one emulator by HA's frontend in GeckoView and by Vitro. Device only: the difference shows on the device and the host harness misses it. Host only: the host harness (desktop Chromium against Robolectric) shows it and the device doesn't. Diff: red differs even with a 1 px shift, orange only by a shift.</p>")
            for (c in sorted) {
                append("<div class=\"r\"><div class=\"h\"><span class=\"s v-${c.verdict.replace(' ', '-')}\">${esc(c.verdict)}</span><b>${esc(c.case)}</b><span class=\"m\">${esc(c.batch)}</span>")
                c.gates?.let { d -> append("<span>device: ink ${pct(d.ink)}, SSIM ${f2(d.ssim)}, weight ${d.weight?.let(::signed) ?: "–"}, width ${d.width?.let(::signed) ?: "–"}, pixels ${pct(d.pixel)}</span>") }
                c.host?.let { h -> append("<span class=\"m\">host: ink ${pct(h.ink)}, SSIM ${f2(h.ssim)}, weight ${h.weight?.let(::signed) ?: "–"}, width ${h.width?.let(::signed) ?: "–"}${c.hostStatus?.let { ", $it" } ?: ""}</span>") }
                append("</div>")
                val lines = listOfNotNull(c.error) + c.deviceFails.map { "device: $it" } + c.host?.failures().orEmpty().map { "host: $it" } +
                    c.gates?.textProblems.orEmpty().take(8) + c.notes
                if (lines.isNotEmpty()) append("<ul>").append(lines.joinToString("") { "<li>${esc(it)}</li>" }).append("</ul>")
                c.image?.let { append("<img loading=\"lazy\" src=\"${esc(it)}\" alt=\"${esc(c.case)}\">") }
                append("</div>")
            }
            append("</body></html>\n")
        })
    }

    companion object {
        // Number, not Double: a JSON value can come back as an Integer.
        fun pct(v: Number) = "%.1f%%".format(v.toDouble() * 100)
        fun signed(v: Number) = (if (v.toDouble() >= 0) "+" else "") + "%.1f%%".format(v.toDouble() * 100)
        fun f1(v: Number) = "%.1f".format(v.toDouble())
        fun f2(v: Number) = "%.2f".format(v.toDouble())
    }
}
