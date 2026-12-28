/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale
import java.util.TimeZone

/**
 * The parity harness (#793): every corpus case drawn by Vitro at each panel's size and density, compared with the
 * render Home Assistant's own frontend made of it (refs/, from tools/vitro-parity/capture.mjs), on structure: the
 * card's bounds and slots, its texts and their sizes, taps on controls HA disables. How a card looks is the device
 * run's to judge (DeviceParityReportTest), on Android: desktop Chromium against Robolectric can't tell a Vitro bug from
 * how two hosts rasterize. One thing about looks is judged here: a fill in a color the other side doesn't have there
 * ([ColorCheck]). Writes build/reports/vitro-parity/index.html (and report.md, report.json) and fails when a
 * case drifts past its threshold and isn't listed in open.json or baseline.json, or further than they say it does.
 *
 * Needs no device and no Home Assistant: CI runs it on the committed references. Regenerating them needs HA:
 * tools/vitro-parity/run.sh. Options (Gradle -P): vitroParityCases, vitroParityFrames, vitroParityOut,
 * vitroParityLocal (a local corpus of real dashboards), vitroParityCollect, vitroParityUpdateBaseline. CI draws the
 * generated cases in shards, a subclass each (ParityShards.kt).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class VitroParityHarnessTest {
    /** The shard of the selected cases this class draws, with a report of its own beside the others'. Null: all of them. */
    protected open val shard: Int? = null

    @Test
    fun corpusMatchesHomeAssistant() {
        val fontFile = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        Inter.load = { fontFile.readBytes() }
        val roots = listOfNotNull("committed" to ParityFiles.committed, ParityFiles.local?.let { "local" to it })
        val allFrames = ParityFrame.load()
        val unknown = ParityFiles.unknownSelections(
            ParityFiles.onlyCases, roots.flatMap { (_, root) -> ParityCase.loadAll(root).map { it.id } }.toSet(),
            ParityFiles.onlyFrames, allFrames.map { it.id }.toSet(),
        )
        val badCases = roots.flatMap { (_, root) -> ParityCase.loadAll(root) }.mapNotNull { c ->
            c.unknownFrames(allFrames.map { it.id }.toSet()).takeIf { it.isNotEmpty() }?.let { "case ${c.id} lists unknown frame(s) $it" }
        }
        // An open.json entry for a case or frame that no longer exists, or a frame its case doesn't run on (checked
        // against every frame, whatever this run selects), would never be checked again.
        val staleOpen = roots.flatMap { (_, root) ->
            val cases = ParityCase.loadAll(root).associateBy { it.id }
            ParityOpen(File(root, "open.json")).keys.filter { k ->
                val frame = allFrames.firstOrNull { it.id == k.substringBefore('/') }
                val case = cases[k.substringAfter('/')]
                frame == null || case == null || !case.runsOn(frame)
            }.map { "open.json lists $it, which isn't a frame/case pair the corpus runs" }
        }
        if (unknown.isNotEmpty() || badCases.isNotEmpty() || staleOpen.isNotEmpty()) fail("Vitro parity: " + (unknown + badCases + staleOpen).joinToString("; "))
        val frames = allFrames.filter { ParityFiles.onlyFrames == null || it.id in ParityFiles.onlyFrames!! }
        val outDir = shard?.let { File(ParityFiles.out, "shard-$it") } ?: ParityFiles.out
        HostTextColor.stats.reset()
        val tz = TimeZone.getDefault()
        val locale = Locale.getDefault()
        val results = ArrayList<ParityResult>()

        var haVersion = "?"
        // Baselines to write, staged until every selected corpus has run: one written before another corpus fails
        // (an error, a missing reference) would accept its drift without the full run passing.
        val staged = ArrayList<Pair<ParityBaseline, List<ParityResult>>>()
        try {
            Locale.setDefault(Locale.US)
            for ((label, root) in roots) {
                val shared = ParityShared.load(root)
                shared?.let { haVersion = it.haVersion }
                // Each corpus starts from the harness's own zone: one without a zone doesn't inherit the last one's.
                TimeZone.setDefault(tz)
                dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
                shared?.haConfig?.optString("time_zone")?.takeIf { it.isNotBlank() }?.let { TimeZone.setDefault(TimeZone.getTimeZone(it)) }
                dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
                val cases = ParityCase.loadAll(root).filter { ParityFiles.selects(it.id) && ParityFiles.inShard(it.id, shard) }
                val baseline = ParityBaseline(File(root, "baseline.json"))
                val open = ParityOpen(File(root, "open.json"))
                val wanted = LinkedHashMap<String, LinkedHashSet<String>>()
                val mine = ArrayList<ParityResult>()
                for (frame in frames) {
                    val runs = cases.filter { it.runsOn(frame) }
                    if (runs.isEmpty()) continue
                    RuntimeEnvironment.setQualifiers(frame.qualifiers)
                    // Each case in an activity of its own, which ends with it (#1943's follow-up): one activity for a
                    // frame's whole corpus held native drawing memory for every case it drew.
                    for (case in runs) mine += ParityActivity.use(frame) { activity ->
                        ParityHarnessCase.run(label, root, frame, case, ParityRenderer(activity, frame, root, shared)::renderForHarness, baseline, open, outDir, wanted)
                    }
                }
                if (ParityFiles.collect) writeWanted(label, wanted)
                if (ParityFiles.updateBaseline && !ParityFiles.collect) staged += baseline to mine
                results += mine
            }
        } finally {
            TimeZone.setDefault(tz)
            dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
            Locale.setDefault(locale)
        }
        // Cases and frames that pass the ID checks can still pair up to nothing (a case only for s1, run on tablet).
        if (results.isEmpty()) fail("Vitro parity: the selected cases and frames give no runs (a case runs only on the frames it lists)")
        ParityBaseline.writeStaged(staged)
        if (!ParityFiles.collect) ParityReportWriter.write(outDir, results, haVersion)
        println("Vitro parity: ${results.count { it.status == ParityStatus.MATCH }} match, " +
            "${results.count { it.status == ParityStatus.DRIFT }} known drift, ${results.count { it.status == ParityStatus.OPEN }} open (open.json), ${fatalResults(results, false).size} failing; report: ${File(outDir, "index.html")}")
        println("Vitro host text color: ${HostTextColor.stats.summary()}")
        // A baseline update (and a collect run) accepts visual drift, never a case it couldn't measure.
        val fatal = fatalResults(results, acceptDrift = ParityFiles.collect || ParityFiles.updateBaseline)
            .map { r -> "${r.key} [${r.corpus}]: ${r.status.label}: ${(r.reasons + r.notes).joinToString("; ")}" }
        if (fatal.isNotEmpty()) {
            fail("Vitro parity: ${fatal.size} case(s) failed (report: ${File(outDir, "index.html")}):\n" + fatal.joinToString("\n"))
        }
    }

    /** Collect mode: the templates Vitro asked for, per case, for capture.mjs to render in HA. */
    private fun writeWanted(label: String, wanted: Map<String, Set<String>>) {
        val f = File(RepoFiles.root, "engines/engine-vitro/build/vitro-parity/" + if (label == "local") "templates-wanted-local.json" else "templates-wanted.json")
        f.parentFile.mkdirs()
        val o = JSONObject()
        wanted.forEach { (k, v) -> o.put(k, JSONArray(v.toList())) }
        f.writeText(o.toString(1) + "\n")
        println("Vitro parity: templates Vitro asks for -> $f")
    }
}

/** One case of the parity harness: drawn, measured against HA's reference and judged (VitroParityHarnessTest). */
internal object ParityHarnessCase {
    fun writeStrip(file: File, pixel: PixelDiff, side: Bitmap) {
        try {
            file.parentFile.mkdirs()
            file.outputStream().use { side.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            // The report only reads the diff's numbers.
            side.recycle()
            pixel.image.recycle()
        }
    }

    fun run(
        label: String,
        root: File,
        frame: ParityFrame,
        case: ParityCase,
        renderer: (ParityCase, ParityReference?) -> VitroRender,
        baseline: ParityBaseline,
        open: ParityOpen,
        outDir: File,
        wanted: MutableMap<String, LinkedHashSet<String>>,
        colors: ColorCheck = ColorCheck.of(label, root),
        onCi: Boolean = System.getenv("CI") == "true",
    ): ParityResult {
        var rendered: VitroRender? = null
        return try {
            // The strict compat rule decides first: a case whose view opens in HA's frontend has nothing of Vitro's to
            // compare, and a case that routes elsewhere than it says is a change in what Vitro claims to draw.
            ParityRoute.of(case, root, frame)?.let { (route, why) ->
                if (route != case.route && !ParityFiles.routeAuto) {
                    return ParityResult(label, frame, case, ParityStatus.ERROR, null,
                        listOf("Vitro routes it `$route`" + (why?.let { " ($it)" } ?: "") + ", the case says `${case.route}`"), emptyList(), null)
                }
                if (route == ParityRoute.FRONTEND || (case.compareRouteOnly && route != ParityRoute.NATIVE) || (ParityFiles.routeAuto && route == ParityRoute.ISLAND && !case.islands)) {
                    // An open entry here names a bug nothing checks: never reported as an ordinary match.
                    val note = if (route == ParityRoute.FRONTEND) "HA's frontend draws its view: $why" else "its route alone is checked (an island draws it): $why"
                    open.judgeFrontend("${frame.id}/${case.id}")?.let { (status, reasons) ->
                        return ParityResult(label, frame, case, status, null, reasons, listOf(note), null)
                    }
                    return ParityResult(label, frame, case, ParityStatus.MATCH, null, emptyList(), listOf(note), null)
                }
            }
            // A case whose islands Chromium draws can't be drawn without it: said, never compared with a stand-in.
            // Only where islands can be drawn (GW_VITRO_ISLAND_E2E=1: pr.yml's app and vitro-parity-generated jobs, which set up Chromium and the
            // cards), as IslandEndToEndTest: a test build's `./gradlew test` has neither and reports them not drawn.
            if (case.islands && !ParityIslands.available) {
                return ParityResult(label, frame, case, ParityStatus.MATCH, null, emptyList(),
                    listOf("not drawn: its islands need GW_VITRO_ISLAND_E2E=1 (node, npm ci --prefix tools/vitro-parity, cards.py fetch)"), null)
            }
            // Inside the try: unreadable reference metadata is this case's error, not the end of the run.
            val ref = case.panelWords?.inputs(fixtureNowMs) ?: ParityReference.find(root, frame, case)
            val render = renderer(case, ref)
            rendered = render
            wanted.getOrPut(case.id) { LinkedHashSet() }.addAll(render.templatesAsked)
            // An island that found its card drawing with HA's elements the page doesn't have hands the card's view to
            // HA's frontend on a panel (frontend-watch.js): what the panel shows is HA's own render, as for a case routed
            // `frontend`. The island's page as Chromium drew it is never on screen there, so it isn't compared.
            if (render.needsFrontend.isNotEmpty()) {
                val note = "HA's frontend draws its view on a panel: its island draws with HA's elements an island page doesn't have (${render.needsFrontend.joinToString("; ")})"
                open.judgeFrontend("${frame.id}/${case.id}")?.let { (status, reasons) ->
                    return ParityResult(label, frame, case, status, null, reasons, listOf(note), null)
                }
                return ParityResult(label, frame, case, ParityStatus.MATCH, null, emptyList(), listOf(note), null)
            }
            val notes = ArrayList<String>()
            if (ref != null && !ref.stable) notes += "HA's render was still moving when captured"
            // Collect mode is how templates are found without a reference: they're only checked after it.
            if (ParityFiles.collect) return ParityResult(label, frame, case, ParityStatus.COLLECTED, null, emptyList(), notes, null)
            case.panelWords?.let { words ->
                val drawn = render.slotViews.indices.flatMap { i -> render.texts(i).map { it.normalized } + render.describedTexts(i) }
                val missing = words.missing(drawn).map { "Vitro doesn't draw “$it”, but: ${drawn.joinToString("  |  ").take(600)}" }
                return ParityResult(label, frame, case, if (missing.isEmpty()) ParityStatus.MATCH else ParityStatus.ERROR, null, missing,
                    notes + "its words alone are checked here, and the device run compares it: ${words.why} (#${words.issue})", null)
            }
            if (ref == null) return ParityResult(label, frame, case, ParityStatus.NO_REFERENCE, null, listOf("no refs/${frame.id}/${case.id}.png: run tools/vitro-parity/run.sh"), notes, null)
            // A template Vitro asked for with no result in the reference is a gap in the inputs, like a missing image:
            // grading would compare a card that never got its text.
            if (render.templatesMissing.isNotEmpty()) {
                return ParityResult(label, frame, case, ParityStatus.ERROR, null,
                    listOf("capture input missing: ${render.templatesMissing.size} template(s) Vitro asked for have no rendered result in the reference (rerun tools/vitro-parity/run.sh --refresh)"), notes, null)
            }
            // An image Vitro asks for that the capture didn't save is a gap in the inputs, not drift: comparing would
            // charge Vitro with a picture it was never given. One HA couldn't load either is no gap.
            val (gaps, alsoMissingInHa) = ParityInputs.missingImages(render.assetsMissing, ref)
            if (alsoMissingInHa.isNotEmpty()) notes += "images HA couldn't load either: ${alsoMissingInHa.joinToString()}"
            if (gaps.isNotEmpty()) {
                return ParityResult(label, frame, case, ParityStatus.ERROR, null,
                    listOf("capture input missing: Vitro asked for ${gaps.joinToString()}, which the capture didn't save (rerun tools/vitro-parity/run.sh --refresh)"), notes, null)
            }
            // A history or statistics call HA's page never made: Vitro asked for other data than HA drew.
            if (render.wsUnmatched.isNotEmpty()) {
                return ParityResult(label, frame, case, ParityStatus.ERROR, null,
                    listOf("Vitro's graph call differs from every call HA made (or the capture predates it): ${render.wsUnmatched.distinct().joinToString(" | ").take(600)}"), notes, null)
            }
            // A More Info case Vitro hands to HA's dialog (`more_info_handoff`, #1908): checked to hand off (one that
            // drew a sheet failed in the render), and its inputs checked above as any case's, with nothing of Vitro's
            // to compare here. The device run compares HA's dialog in Vitro's frontend tab with GeckoView's.
            render.handedOff?.let { reason ->
                return ParityResult(label, frame, case, ParityStatus.MATCH, null, emptyList(),
                    notes + "Vitro hands More Info to HA's dialog ($reason): the device run compares that dialog", null)
            }
            val structural = ParityCompare.measureStructure(case, ref, render)
            if (structural.slotsHa != structural.slotsVitro) notes += "HA shows ${structural.slotsHa} card slot(s), Vitro ${structural.slotsVitro}"
            if (structural.extraUnjudged) notes += "HA's reference holds ${ParityReference.TEXT_CAP} texts, as many as the capture keeps: text only Vitro shows isn't judged"
            if (structural.cutTexts.isNotEmpty()) notes += "cut by Vitro's ellipsis on the host (the device run judges where text is cut): " + structural.cutTexts.take(3).joinToString { "“$it”" }
            // No slots to compare: the host checks nothing of it (the device run judges how it looks).
            if (structural.slotsHa == 0 && structural.slotsVitro == 0) notes += if (case.card != null) "HA and Vitro both hide the card after the change: nothing structural to check"
                else "no card slots to compare (not a Sections view): bounds and texts weren't checked here; the device run draws it"
            // A tap on a control HA disables that acts in Vitro is a mismatch like a wrong pixel.
            val over = structural.over(case.threshold) + render.disabledTaps.distinct().map { "a tap on a control HA's card disables called $it" }
            val known = baseline.entry("${frame.id}/${case.id}")
            val isOpen = open.entry("${frame.id}/${case.id}") != null
            // A color one side lacks is judged where the structure matches: a card a row taller has its fills elsewhere.
            // On CI, clean matches never upload or display side-by-side PNGs (the device run judges how a card looks), so
            // the color is read alone. Any regression, drift, open bug, or local run still generates the full strip.
            val quickPair = if (onCi && over.isEmpty() && known == null && !isOpen) {
                ParityCompare.measureColors(case, frame, ref, render, structural.textColorEntries)
            } else null
            val quick = quickPair?.let { colors.judge(case.id, it.first) }
            val quickText = quickPair?.second
            val needVisual = quick == null || quick.wrong != null || quickText != null
            var color = quick
            var textColor = quickText
            val m: ParityMeasure
            val img: String?
            if (needVisual) {
                val (pixel, side, tc) = ParityCompare.measureVisualWithTextColor(
                    case, frame, ref, render, if (over.isEmpty()) structural.textColorEntries else emptyList(),
                )
                if (over.isEmpty()) {
                    color = colors.judge(case.id, pixel.stray)
                    textColor = tc
                }
                m = structural.copy(
                    pixel = pixel,
                    strayColor = color?.failure,
                    textColor = textColor?.why,
                    textColorDelta = textColor?.delta,
                    textColorEntries = emptyList(),
                )
                img = "img/$label/${frame.id}/${case.id}.png"
                writeStrip(File(outDir, img), pixel, side)
            } else {
                m = structural.copy(textColorEntries = emptyList())
                img = null
            }
            open.judge("${frame.id}/${case.id}", over, known != null, m, case.threshold)?.let { (status, why) ->
                // A tap that acts on a control HA disables is never an open bug's: open.json records pictures, and a
                // known one can't hide a new behavior in the same card.
                // An entry names the taps its bug makes (`taps`); any other is new.
                val known = open.entry("${frame.id}/${case.id}")?.optJSONArray("taps")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()
                val acted = render.disabledTaps.distinct().filter { it !in known }
                if (acted.isNotEmpty() && status == ParityStatus.OPEN) return ParityResult(label, frame, case, ParityStatus.REGRESSION, m, why + acted.map { "a tap on a control HA's card disables called $it" }, notes, img)
                return ParityResult(label, frame, case, status, m, why, notes, img)
            }
            when {
                over.isEmpty() && (color?.failure != null || textColor != null) -> {
                    val colorReasons = listOfNotNull(color?.failure, textColor?.why) + ColorCheck.HINT
                    ParityResult(label, frame, case, ParityStatus.REGRESSION, m, colorReasons, notes, img)
                }
                over.isEmpty() && color?.wrong != null ->
                    ParityResult(label, frame, case, ParityStatus.DRIFT, m, listOf(color.wrong), notes, img)
                over.isEmpty() -> {
                    color?.stale?.let { notes += it }
                    if (known != null) notes += "now within threshold: drop it from baseline.json"
                    ParityResult(label, frame, case, ParityStatus.MATCH, m, emptyList(), notes, img)
                }
                else -> {
                    val worse = baseline.worse("${frame.id}/${case.id}", m, case.threshold)
                    val reason = known?.optString("reason")?.takeIf { it.isNotBlank() }?.let { listOf("known: $it") }.orEmpty()
                    // A tap on a control HA disables that acts is never drift, whatever the baseline accepts of the picture.
                    if (worse.isEmpty() && render.disabledTaps.isEmpty()) ParityResult(label, frame, case, ParityStatus.DRIFT, m, over + reason, notes, img)
                    else ParityResult(label, frame, case, ParityStatus.REGRESSION, m, over + worse, notes, img)
                }
            }
        } catch (t: Throwable) {
            ParityResult(label, frame, case, ParityStatus.ERROR, null, listOf("${t.javaClass.simpleName}: ${t.message}"), emptyList(), null)
        } finally {
            rendered?.bitmap?.recycle()
        }
    }
}
