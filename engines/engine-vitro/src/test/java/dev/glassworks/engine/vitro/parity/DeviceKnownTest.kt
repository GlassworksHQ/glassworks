/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.parity.DeviceParityReportTest.Card
import dev.glassworks.engine.vitro.parity.DeviceParityReportTest.DeviceKnown
import dev.glassworks.engine.vitro.parity.DeviceParityReportTest.Gates
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The device run's gate (device-known.json) and its short-run weight tolerance, on made-up cards: no device. */
class DeviceKnownTest {
    @Test
    fun aFlatFillSurvivesSlotAggregationAndAnAlignmentRetry() {
        val clean = Gates(0.0, 0.0, 0.0, 1.0, null, null, null, null, emptyList(), 0.0)
        val dark = FlatArea.Fill(0xff111111.toInt(), 0xff1c1c1c.toInt(), 64)
        val combined = DeviceParityReportTest.worse(clean.copy(fill = dark), clean.copy(region = 0.04))
        assertEquals(setOf("region"), combined.checks(clear = true))
        assertEquals(dark.score, combined.json().getDouble("region"), 0.0)
        assertTrue(combined.failures().single().contains("4096 CSS px²"))
        assertTrue(!combined.clearlyPasses("region"))
        assertEquals(setOf("region"), combined.copy(region = 0.0).checks())
    }

    @Test
    fun oneWrongColorIsOneCheck() {
        fun gates(region: Double, stray: Double) = Gates(0.0, 0.0, region, 1.0, null, null, null, null, emptyList(), 0.0, stray = stray)
        assertEquals(setOf("stray"), gates(0.02, 0.12).checks())
        assertEquals("not by a clear margin", emptySet<String>(), gates(0.02, 0.12).checks(clear = true))
        assertEquals(listOf("stray color Δ0.12"), gates(0.02, 0.12).failures())
        assertEquals(emptySet<String>(), gates(0.02, 0.10).checks())
        // The region color names it already, near its own gate too.
        assertEquals(setOf("region"), gates(0.72, 0.83).checks())
        assertEquals(emptySet<String>(), gates(0.05, 0.0).checks())
        assertEquals(setOf("region"), gates(0.051, 0.83).checks())
        assertEquals(emptySet<String>(), gates(0.051, 0.83).checks(clear = true))
        assertEquals(setOf("region"), gates(0.11, 0.83).checks(clear = true))
        assertTrue(gates(0.0, 0.07).clearlyPasses("stray"))
        assertTrue(!gates(0.0, 0.09).clearlyPasses("stray"))
    }

    @Test
    fun oneUnjudgedRunLeavesTheOtherRunsMeasurable() {
        assertEquals(false, DeviceParityReportTest.weightUnmeasured(leftOut = 0, measured = 1, unjudged = 1))
        assertEquals(true, DeviceParityReportTest.weightUnmeasured(leftOut = 0, measured = 0, unjudged = 1))
        assertEquals(true, DeviceParityReportTest.weightUnmeasured(leftOut = 1, measured = 1, unjudged = 0))
        assertEquals(false, DeviceParityReportTest.weightUnmeasured(leftOut = 0, measured = 0, unjudged = 0))
    }

    private fun gates(ink: Double = 0.0, weight: Double? = null, text: String? = null, problems: List<String> = emptyList(), unmeasured: Boolean = false) = Gates(
        0.0, ink, 0.0, 0.95, weight, text, null, null, problems, 0.0,
        text?.let { DeviceParityReportTest.weightTolerance(it) } ?: ParityGates.MAX_WEIGHT, unmeasured,
    )

    private fun card(case: String, width: Int?, g: Gates?, finding: String? = null, error: String? = null) =
        Card(case, width, "b000", g, null, emptyList(), error, finding)

    private fun file(vararg entries: Pair<String, Map<String, String>>) = File.createTempFile("device-known", ".json").apply {
        writeText(JSONObject().put("_comment", "x").apply { entries.forEach { (k, v) -> put(k, JSONObject(v as Map<*, *>)) } }.toString())
    }

    @Test
    fun aCardTheListHoldsIsOpenForItsChecksAndAnUnlistedOneFailsAtAnyGate() {
        val known = DeviceKnown(file("w150/tile-a" to mapOf("ink" to "#1071")))
        // Listed: open for the check it names, however far off it is.
        assertEquals("open", known.judge(card("tile-a", 150, gates(ink = 0.2))).status)
        assertEquals("open", known.judge(card("tile-a", 150, gates(ink = 0.9))).status)
        // Another check is a new difference, with the listed one or without it (#4070).
        val other = card("tile-a", 150, gates(ink = 0.2, problems = listOf("not in Vitro: “On”")))
        val both = known.judge(other)
        assertEquals("regression", both.status)
        assertEquals(listOf("text-missing"), both.unlisted)
        assertEquals(mapOf("ink" to "#1071"), both.issues)
        val message = known.regressionMessage(other, both, "device-known.json")
        assertTrue(message, "text-missing fails outside its entry, which names only ink (#1071)" in message)
        // As `w324/s-history-graph-max_y_axis-2` was: listed for its shape, which passes, and only a chart's text is off (#4068).
        val alone = known.judge(card("tile-a", 150, gates(problems = listOf("drawn off its place: “hPa” in the chart, 2.9 device px up"))))
        assertEquals("regression", alone.status)
        assertEquals(listOf("text"), alone.unlisted)
        // Not listed: any failing gate — past the clear margin or borderline — fails as a regression until tracked.
        assertEquals("regression", known.judge(card("tile-a", 324, gates(ink = 0.25))).status)
        val borderline = known.judge(card("tile-a", 324, gates(ink = 0.17)))
        assertEquals("regression", borderline.status)
        assertEquals(listOf("ink"), borderline.unlisted)
        assertEquals("regression", known.judge(card("tile-a", 324, gates(problems = listOf("not in Vitro: “On”")))).status)  // text is exact
        // Fixed: a match, with the stale entry noted (not failed).
        val fixed = known.judge(card("tile-a", 150, gates()))
        assertEquals("match", fixed.status)
        assertEquals(listOf("ink"), fixed.stale)
        // A card one side doesn't draw is the `cards` check; a card that couldn't be drawn is an error, never open; a card
        // that moved or whose island never drew is unsettled, not judged.
        assertEquals(setOf("cards"), card("tile-b", 498, null, finding = "the web draws a card Vitro doesn't").checks)
        assertEquals("error", known.judge(card("tile-a", 150, null, error = "the web side never became ready")).status)
        assertEquals("unsettled", known.judge(Card("tile-c", 324, "b000", gates(ink = 0.9), null, emptyList(), unsettled = "it moved in Vitro")).status)
    }

    @Test
    fun aCardOnePixelOffHasItsOwnStatusAndKeepsItsEntry() {
        val f = file("w150/tile-a" to mapOf("ink" to "#1071"))
        val known = DeviceKnown(f)
        val moved = PixelShift.Accepted(gates(), listOf(PixelShift.Move(0, -1, intArrayOf(0, 0, 9, 9)), PixelShift.Move(0, -1, intArrayOf(20, 0, 9, 9)), PixelShift.Move(1, 0, intArrayOf(0, 20, 9, 9))))
        assertEquals("drawn 1 px up, 1 px right", moved.toString())
        assertEquals(1, moved.px)
        val unlisted = card("tile-a", 324, gates(ink = 0.2)).copy(shift = moved)
        val listed = card("tile-a", 150, gates(ink = 0.2)).copy(shift = moved)
        assertEquals("shifted", known.judge(unlisted).status)
        assertEquals(emptyList<String>(), known.judge(unlisted).unlisted)
        assertEquals(DeviceKnown.Verdict("shifted", mapOf("ink" to "#1071"), emptyList(), emptyList()), known.judge(listed))
        assertEquals("unsettled", known.judge(listed.copy(unsettled = "it moved in Vitro")).status)
        // Rewriting the list neither drops the entry nor adds one.
        known.write(listOf(unlisted, listed))
        val after = JSONObject(f.readText())
        assertEquals("#1071", after.getJSONObject("w150/tile-a").getString("ink"))
        assertTrue(!after.has("w324/tile-a"))
    }

    @Test
    fun theListNamesAnIssueForEveryCheckAndOnlyRealWidthsAndCases() {
        val known = DeviceKnown(file(
            "w150/tile-a" to mapOf("ink" to "#1071"), "w150/tile-b" to mapOf("ink" to ""), "w999/tile-a" to mapOf("ink" to "#1"),
            "view/gone" to mapOf("ink" to "#1"), "w324/tile-a" to mapOf("pixels" to "#1"),
        ))
        val problems = known.problems(setOf("tile-a", "tile-b"))
        assertEquals(problems.toString(), 4, problems.size)
        // Only an issue's number counts: "pending", which the list's first build wrote, is refused like any other word (#1612).
        assertTrue(DeviceKnown(file("w150/tile-a" to mapOf("ink" to "pending"))).problems(setOf("tile-a")).single().let { "w150/tile-a" in it && "issue" in it })
        assertTrue(problems.any { "w150/tile-b" in it && "issue" in it })
        assertTrue(problems.any { "w999" in it })
        assertTrue(problems.any { "gone" in it })
        assertTrue(problems.any { "`pixels` isn't a check" in it })
    }

    @Test
    fun aMoreInfoDialogIsKeyedDialogAndTheListTakesIt() {
        // A More Info case's one comparison is its dialog, at no card width: `dialog/<case>` in reports and in the list.
        val dialog = Card("mi-a", null, "b000", gates(ink = 0.2), null, emptyList(), dialog = true)
        assertEquals("dialog/mi-a", dialog.key)
        assertEquals("view/mi-a", card("mi-a", null, gates()).key)
        val known = DeviceKnown(file("dialog/mi-a" to mapOf("ink" to "#1012"), "dialog/gone" to mapOf("ink" to "#1")))
        assertEquals(listOf("device-known.json lists dialog/gone: no case `gone` in the corpus"), known.problems(setOf("mi-a")))
        assertEquals("open", known.judge(dialog).status)
        // The same case's cards at a width aren't the dialog's entry.
        assertEquals("regression", known.judge(card("mi-a", 150, gates(ink = 0.25))).status)
    }

    @Test
    fun anUpdateKeepsIssuesDropsMatchesAndLeavesNewOnesUnlinked() {
        val f = file("w150/tile-a" to mapOf("ink" to "#1071"), "w498/other" to mapOf("shape" to "#1083"))
        DeviceKnown(f).write(listOf(
            card("tile-a", 150, gates()), // fixed: dropped
            card("tile-a", 672, gates(ink = 0.2)), // a sibling width: takes the case's issue for the same check
            card("tile-c", 324, gates(problems = listOf("cut differently: web “Hall…”, Vitro “Hallw…”"))), // new: unlinked
        ))
        val o = JSONObject(f.readText())
        assertTrue(!o.has("w150/tile-a"))
        assertEquals("#1071", o.getJSONObject("w672/tile-a").getString("ink"))
        assertEquals("", o.getJSONObject("w324/tile-c").getString("text-cut"))
        assertEquals("#1083", o.getJSONObject("w498/other").getString("shape")) // not drawn this run: kept
        assertTrue(f.readText().lines().any { it.startsWith(" \"w672/tile-a\": {") })
    }

    @Test
    fun aListedCheckIsStaleOnlyWhenItPassesByAClearMargin() {
        val known = DeviceKnown(file("w150/tile-a" to mapOf("ink" to "#1071", "shape" to "#1071"), "w324/tile-a" to mapOf("ink" to "#1071")))
        // Every listed check well inside its gate (ink ≤ 11.5%, SSIM ≥ 0.65): the whole entry is stale.
        val fixed = known.judge(card("tile-a", 150, gates(ink = 0.10)))
        assertEquals("match", fixed.status)
        assertEquals(listOf("ink", "shape"), fixed.stale)
        assertTrue(fixed.staleEntry)
        // Inside the gate but not by the margin (ink 13%, gate 15%): a match, and the entry stays (the next run can land
        // on the gate's other side).
        val near = known.judge(card("tile-a", 324, gates(ink = 0.13)))
        assertEquals("match", near.status)
        assertEquals(emptyList<String>(), near.stale)
        assertTrue(!near.staleEntry)
        // A card that still fails one listed check: open, and only the check it passes clearly is stale.
        val half = known.judge(card("tile-a", 150, gates(ink = 0.30)))
        assertEquals("open", half.status)
        assertEquals(listOf("shape"), half.stale)
        assertTrue(!half.staleEntry)
        // A card that passes every check it lists clearly but fails one the list doesn't name is a regression, and nothing
        // is called stale until that's settled.
        val other = known.judge(card("tile-a", 150, gates(problems = listOf("shows other characters: web “On”, Vitro “Off”"))))
        assertEquals("regression", other.status)
        assertEquals(listOf("text-chars"), other.unlisted)
        assertEquals(emptyList<String>(), other.stale)
        // An unsettled or broken card says nothing either way.
        assertEquals(emptyList<String>(), known.judge(Card("tile-a", 150, "b000", gates(), null, emptyList(), unsettled = "it moved in Vitro")).stale)
        assertEquals(emptyList<String>(), known.judge(card("tile-a", 150, null, error = "the web side never became ready")).stale)
    }

    @Test
    fun eachGatesClearPassMirrorsTheClearFail() {
        fun g(ink: Double = 0.0, region: Double = 0.0, ssim: Double = 0.95, weight: Double? = null, width: Double? = null, size: Double? = 0.0,
              problems: List<String> = emptyList(), text: String = "Kitchen") =
            Gates(0.0, ink, region, ssim, weight, weight?.let { text }, width, width?.let { text }, problems, size, DeviceParityReportTest.weightTolerance(text))
        assertTrue(g(ink = 0.115).clearlyPasses("ink")); assertTrue(!g(ink = 0.12).clearlyPasses("ink"))
        assertTrue(g(ssim = 0.66).clearlyPasses("shape")); assertTrue(!g(ssim = 0.6).clearlyPasses("shape"))
        assertTrue(g(region = 0.035).clearlyPasses("region"))
        assertTrue(!g(region = 0.045).clearlyPasses("region"))
        assertTrue(g(weight = -0.04).clearlyPasses("weight")); assertTrue(!g(weight = -0.05).clearlyPasses("weight"))
        // A short run's own wider gate: "°C" is ±12%, so 9% is clear of it.
        assertTrue(g(weight = 0.09, text = "°C").clearlyPasses("weight"))
        assertTrue(g(width = 0.02).clearlyPasses("width")); assertTrue(!g(width = 0.025).clearlyPasses("width"))
        assertTrue(g(size = 1.5).clearlyPasses("size")); assertTrue(!g(size = 1.6).clearlyPasses("size")); assertTrue(!g(size = null).clearlyPasses("size"))
        // No run weighed: clear only when the texts match (else the runs weren't compared at all).
        assertTrue(g().clearlyPasses("weight"))
        assertTrue(!g(problems = listOf("not in Vitro: “On”")).clearlyPasses("weight"))
        // Text is exact: it passes when the card shows none of that kind.
        assertTrue(!g(problems = listOf("not in Vitro: “On”")).clearlyPasses("text-missing"))
        assertTrue(g(problems = listOf("not in Vitro: “On”")).clearlyPasses("text-cut"))
        // A card one side doesn't draw fails `cards`; a card with nothing compared passes nothing.
        assertTrue(!card("tile-a", 150, null, finding = "the web draws a card Vitro doesn't").clearlyPasses("cards"))
        assertTrue(card("tile-a", 150, g()).clearlyPasses("cards"))
        assertTrue(!card("tile-a", 150, null).clearlyPasses("cards"))
        assertTrue(!card("tile-a", 150, null).clearlyPasses("ink"))
    }

    @Test
    fun aStaleCheckFailsOnlyAPullRequestsOwnCases() {
        val known = DeviceKnown(file("w150/tile-a" to mapOf("ink" to "#1071"), "w150/glance-a" to mapOf("ink" to "#1072")))
        val tile = card("tile-a", 150, gates()); val glance = card("glance-a", 150, gates())
        val verdicts = listOf(tile, glance).associateWith { known.judge(it) }
        // A push, the nightly or a run by hand: reported only.
        assertEquals(emptySet<Card>(), DeviceKnown.staleFailing(verdicts, null))
        // A pull request that can affect tiles (glance-a came with the smoke set): only the tile fails.
        assertEquals(setOf(tile), DeviceKnown.staleFailing(verdicts, setOf("tile-a")))
    }

    @Test
    fun aPruneDropsOnlyStaleChecksAndAddsNothing() {
        val f = file(
            "w150/tile-a" to mapOf("ink" to "#1071", "shape" to "#1071"), // fixed: the entry goes
            "w324/tile-a" to mapOf("ink" to "#1071", "shape" to "#1071"), // still fails ink: shape goes
            "w498/tile-a" to mapOf("ink" to "#1071"), // near the gate: stays
            "w672/tile-a" to mapOf("ink" to "#1071"), // unsettled: stays
            "w150/other" to mapOf("shape" to "#1083"), // still fails another check: stays
        )
        val known = DeviceKnown(f)
        val cards = listOf(
            card("tile-a", 150, gates()), card("tile-a", 324, gates(ink = 0.3)), card("tile-a", 498, gates(ink = 0.13)),
            Card("tile-a", 672, "b000", gates(), null, emptyList(), unsettled = "it moved in Vitro"),
            card("tile-b", 150, gates(ink = 0.4)), // new: never added by a prune
            card("other", 150, gates(problems = listOf("not in Vitro: “On”"))), // passes shape, fails text: stays whole
        )
        assertEquals(3 to 1, known.prune(cards.associateWith { known.judge(it) }))
        val o = JSONObject(f.readText())
        assertTrue(!o.has("w150/tile-a"))
        assertEquals(setOf("ink"), o.getJSONObject("w324/tile-a").keys().asSequence().toSet())
        assertEquals("#1071", o.getJSONObject("w498/tile-a").getString("ink"))
        assertEquals("#1071", o.getJSONObject("w672/tile-a").getString("ink"))
        assertEquals("#1083", o.getJSONObject("w150/other").getString("shape"))
        assertTrue(!o.has("w150/tile-b"))
        assertEquals("x", o.getString("_comment"))
        assertTrue(f.readText().lines().any { it == " \"w324/tile-a\": {\"ink\": \"#1071\"}," })
    }

    @Test
    fun aWeightNoRunMeasuredIsNeitherStaleNorPruned() {
        // A known weight entry (#1481's kind), and on this capture the card's only run lay under a neighbour's spill, so
        // nothing weighed it (NeighbourSpill): no weight, no width, nothing else failing.
        val f = file(
            "w150/s-layout-a" to mapOf("weight" to "#1481"),
            "w150/s-layout-b" to mapOf("weight" to "#1481", "width" to "#1481"),
        )
        val known = DeviceKnown(f)
        val unweighed = card("s-layout-a", 150, gates(unmeasured = true))
        val v = known.judge(unweighed)
        assertEquals("not stale: the text was never measured", emptyList<String>(), v.stale)
        assertTrue(!v.staleEntry)
        assertTrue(!unweighed.clearlyPasses("weight") && !unweighed.clearlyPasses("width"))
        // The other gates still judge it: its ink passes clearly.
        assertTrue(unweighed.clearlyPasses("ink"))
        // A capture that weighed it clean: stale, as before.
        val weighed = card("s-layout-b", 150, gates())
        assertEquals(listOf("weight", "width"), known.judge(weighed).stale)
        // A prune keeps the unmeasured card's entry.
        known.prune(listOf(unweighed).associateWith { known.judge(it) })
        assertEquals("#1481", JSONObject(f.readText()).getJSONObject("w150/s-layout-a").getString("weight"))
        // So does a rewrite from the run (device.sh --update-known), which drops a matching card's entry.
        DeviceKnown(f).write(listOf(unweighed, weighed))
        val o = JSONObject(f.readText())
        assertEquals("#1481", o.getJSONObject("w150/s-layout-a").getString("weight"))
        assertTrue("a card weighed clean loses its entry", !o.has("w150/s-layout-b"))
    }

    @Test
    fun aPullRequestWarnsOnASpillCoveredCaseAndFailsOnAHalvedOne() {
        // Its own cases: one whose screen spent its halvings (never judged: a regression could hide there), and one a
        // neighbour's spill covers past half (only ever scored with the neighbour's pixels in it).
        val halved = Card("tile-a", 150, "b000", null, null, emptyList(), unsettled = "its screen spent its halvings")
        val covered = Card("tile-b", 150, "b001", null, null, emptyList(),
            unsettled = NeighbourSpill.unjudged(0.89), covered = 0.89, onlyWarns = true)
        val affected = setOf("tile-a", "tile-b")
        val errors = DeviceKnown.unjudgedFailing(listOf(halved, covered), affected)
        assertEquals(listOf("w150/tile-a: not judged, run it again (its screen spent its halvings). It's a case this pull request can affect, so it has to be compared"), errors)
        assertTrue("the covered case only warns", errors.none { "tile-b" in it })
        // A push fails on neither.
        assertEquals(emptyList<String>(), DeviceKnown.unjudgedFailing(listOf(halved, covered), null))
    }

    @Test
    fun aShortRunHasAWeightGateThatFitsItsSize() {
        assertEquals(0.24, DeviceParityReportTest.weightTolerance("3"), 1e-9)
        assertEquals(0.12, DeviceParityReportTest.weightTolerance("°C"), 1e-9)
        assertEquals(0.08, DeviceParityReportTest.weightTolerance("74%"), 1e-9)
        assertEquals(ParityGates.MAX_WEIGHT, DeviceParityReportTest.weightTolerance("Kitchen"), 1e-9)
        assertTrue(gates(weight = 0.10, text = "°C").checks().isEmpty())
        assertEquals(setOf("weight"), gates(weight = 0.10, text = "Kitchen").checks())
    }

    @Test
    fun aCardsSizeGateReadsTheCardsSizeNotTheCountOfItsFailures() {
        // Three gates failing and boxes 0.7 px apart: no size failure (a bare `size` inside buildList once read the
        // list's own size, 3, and failed every card with three other failures as "size Δ3.0 px").
        val g = Gates(0.0, 0.5, 0.5, 0.0, null, null, null, null, emptyList(), 0.67)
        assertEquals(setOf("ink", "region", "shape"), g.checks())
        assertTrue(g.failures().none { it.startsWith("size") })
        // A box 2.7 px off fails on its own, and only by the clear margin when it must.
        val off = Gates(0.0, 0.0, 0.0, 0.95, null, null, null, null, emptyList(), 2.7)
        assertEquals(setOf("size"), off.checks())
        assertEquals(setOf("size"), off.checks(clear = true))
        assertEquals(listOf("size Δ2.7 px"), off.failures())
    }

    @Test
    fun viewportUnitsAndChromeChecksAreAcceptedAndJudged() {
        val narrow = Card("history-panel-narrow", null, "b000", gates(), null, emptyList(), viewport = "narrow")
        val compact = Card("history-panel-picker-layout-dark", null, "b001",
            Gates(0.0, 0.0, 0.0, 0.95, null, null, null, null, emptyList(), 0.0, chromePos = 3.0, chromePosName = "search"),
            null, emptyList(), viewport = "compact")
        val recolored = Card("history-panel-picker-layout-dark", null, "b002",
            Gates(0.0, 0.0, 0.0, 0.95, null, null, null, null, emptyList(), 0.0, chromeColor = 0.19, chromeColorName = "handle"),
            null, emptyList(), viewport = "compact")
        val borderlinePos = Card("history-panel-picker-layout-dark", null, "b003",
            Gates(0.0, 0.0, 0.0, 0.95, null, null, null, null, emptyList(), 0.0, chromePos = 2.3, chromePosName = "search"),
            null, emptyList(), viewport = "wide")
        val missingChrome = Card("history-panel-picker-layout-dark", null, "b004",
            Gates(0.0, 0.0, 0.0, 0.95, null, null, null, null, emptyList(), 0.0, chromeMissing = listOf("handle missing in Vitro")),
            null, emptyList(), viewport = "compact")
        assertEquals("narrow/history-panel-narrow", narrow.key)
        assertEquals("compact/history-panel-picker-layout-dark", compact.key)
        assertEquals("wide/history-panel-picker-layout-dark", borderlinePos.key)
        val known = DeviceKnown(file(
            "narrow/history-panel-narrow" to mapOf("chrome-pos" to "#2122", "chrome-color" to "#2122"),
            "wide/history-panel-picker-layout-dark" to mapOf("ink" to "#2122"),
        ))
        assertEquals(emptyList<String>(), known.problems(setOf("history-panel-narrow", "history-panel-picker-layout-dark")))
        // Unlisted regressions caught at any gate (clear or borderline); missing chrome is exact.
        assertEquals("regression", known.judge(compact).status)
        assertEquals(listOf("chrome-pos"), known.judge(compact).unlisted)
        assertEquals("regression", known.judge(recolored).status)
        assertEquals(listOf("chrome-color"), known.judge(recolored).unlisted)
        val unlistedBorderline = DeviceKnown(file()).judge(borderlinePos)
        assertEquals("regression", unlistedBorderline.status)
        assertEquals(listOf("chrome-pos"), unlistedBorderline.unlisted)
        assertEquals("regression", known.judge(missingChrome).status)
        assertEquals(listOf("chrome-pos"), known.judge(missingChrome).unlisted)
        // Passing clearly marks listed chrome checks stale.
        val pass = known.judge(narrow)
        assertEquals("match", pass.status)
        assertEquals(listOf("chrome-color", "chrome-pos"), pass.stale)
    }

    @Test
    fun aBorderlineDifferenceNeedsAnIssueAndAClearPassMarksItStale() {
        fun shapeCard(ssim: Double) = card("tile-b", 324, Gates(0.0, 0.0, 0.0, ssim, null, null, null, null, emptyList(), 0.0))
        // Unlisted borderline (SSIM 0.45: below 0.50 gate, above 0.35 clear fail): fails as regression.
        val borderline = shapeCard(0.45)
        val unlisted = DeviceKnown(file()).judge(borderline)
        assertEquals("regression", unlisted.status)
        assertEquals(listOf("shape"), unlisted.unlisted)
        // An entry with no issue number ("") does not excuse a borderline difference.
        val blank = DeviceKnown(file("w324/tile-b" to mapOf("shape" to ""))).judge(borderline)
        assertEquals("regression", blank.status)
        assertEquals(listOf("shape"), blank.unlisted)
        // Listed with an issue: passes as open.
        val known = DeviceKnown(file("w324/tile-b" to mapOf("shape" to "#2201")))
        val tracked = known.judge(borderline)
        assertEquals("open", tracked.status)
        assertEquals(mapOf("shape" to "#2201"), tracked.issues)
        assertEquals(emptyList<String>(), tracked.stale)
        // Inside the gate but not by the clear margin (SSIM 0.55 < 0.65): match, not stale.
        val nearPass = known.judge(shapeCard(0.55))
        assertEquals("match", nearPass.status)
        assertEquals(emptyList<String>(), nearPass.stale)
        assertTrue(!nearPass.staleEntry)
        // Clear pass (SSIM 0.80 >= 0.65): match, marked stale (and fails affected PRs).
        val clearCard = shapeCard(0.80)
        val clearPass = known.judge(clearCard)
        assertEquals("match", clearPass.status)
        assertEquals(listOf("shape"), clearPass.stale)
        assertTrue(clearPass.staleEntry)
        assertEquals(setOf(clearCard), DeviceKnown.staleFailing(mapOf(clearCard to clearPass), setOf("tile-b")))
        assertEquals(emptySet<Card>(), DeviceKnown.staleFailing(mapOf(clearCard to clearPass), setOf("other")))
    }

    @Test
    fun aBorderlineListedEntryExcusesOnlyBorderlineFailuresOfThatCheck() {
        fun shapeCard(case: String, width: Int, ssim: Double, ink: Double = 0.0) =
            card(case, width, Gates(0.0, ink, 0.0, ssim, null, null, null, null, emptyList(), 0.0))

        val f = file(
            "w324/tile-b" to mapOf("shape" to "#2201", "level" to "borderline"),
            "w324/tile-c" to mapOf("ink" to "#2204", "shape" to "#2204", "level" to "borderline"),
            "w150/tile-a" to mapOf("shape" to "#1333"),
        )
        val known = DeviceKnown(f)
        // Valid level: "borderline" passes problems(); bad level or check-less borderline entry fails.
        assertEquals(emptyList<String>(), known.problems(setOf("tile-a", "tile-b", "tile-c")))
        val bad = DeviceKnown(file(
            "w324/tile-a" to mapOf("shape" to "#2201", "level" to "bogus"),
            "w324/tile-b" to mapOf("level" to "borderline"),
        )).problems(setOf("tile-a", "tile-b"))
        assertEquals(bad.toString(), 2, bad.size)

        // Borderline-listed card that stays borderline on its listed check: passes as open.
        val stillBorderline = known.judge(shapeCard("tile-b", 324, ssim = 0.45))
        assertEquals("open", stillBorderline.status)
        assertEquals(mapOf("shape" to "#2201"), stillBorderline.issues)
        assertEquals(emptyList<String>(), stillBorderline.stale)

        // Borderline-listed card whose check escalates past the clear margin (SSIM 0.20 < 0.35): fails as regression, naming the issue.
        val wentClear = shapeCard("tile-b", 324, ssim = 0.20)
        val clearVerdict = known.judge(wentClear)
        assertEquals("regression", clearVerdict.status)
        assertEquals(listOf("shape"), clearVerdict.unlisted)
        assertEquals(mapOf("shape" to "#2201"), clearVerdict.issues)
        val msg = known.regressionMessage(wentClear, clearVerdict, "device-known.json")
        assertTrue(msg, "#2201" in msg && "borderline ceiling" in msg)

        // Borderline-listed card that trips a different, unlisted check (ink = 17%): fails as regression, naming the issue.
        val otherCheck = shapeCard("tile-b", 324, ssim = 0.45, ink = 0.17)
        val otherVerdict = known.judge(otherCheck)
        assertEquals("regression", otherVerdict.status)
        assertEquals(listOf("ink"), otherVerdict.unlisted)
        val otherMsg = known.regressionMessage(otherCheck, otherVerdict, "device-known.json")
        assertTrue(otherMsg, "#2201" in otherMsg && "borderline ceiling" in otherMsg)

        // An entry without a level excuses its check past the clear margin too, and no other check.
        assertEquals("open", known.judge(shapeCard("tile-a", 150, ssim = 0.10)).status)
        assertEquals("regression", known.judge(shapeCard("tile-a", 150, ssim = 0.95, ink = 0.40)).status)

        // Clear pass on a borderline-listed entry marks it stale (never counting "level" as a check), and prune drops/preserves level cleanly.
        val clearPass = shapeCard("tile-b", 324, ssim = 0.80)
        val passVerdict = known.judge(clearPass)
        assertEquals("match", passVerdict.status)
        assertEquals(listOf("shape"), passVerdict.stale)
        assertTrue(passVerdict.staleEntry)
        val halfPass = shapeCard("tile-c", 324, ssim = 0.80, ink = 0.17)
        val halfVerdict = known.judge(halfPass)
        assertEquals("open", halfVerdict.status)
        assertEquals(listOf("shape"), halfVerdict.stale)
        known.prune(mapOf(clearPass to passVerdict, halfPass to halfVerdict))
        val pruned = JSONObject(f.readText())
        assertTrue(!pruned.has("w324/tile-b"))
        assertEquals("#2204", pruned.getJSONObject("w324/tile-c").getString("ink"))
        assertEquals("borderline", pruned.getJSONObject("w324/tile-c").getString("level"))
        assertTrue(!pruned.getJSONObject("w324/tile-c").has("shape"))
    }

    @Test
    fun regressionMessageWordsClearBorderlineMixedAndCeilingFailuresAccurately() {
        val empty = DeviceKnown(file())
        val clearOnly = card("tile-a", 324, Gates(0.0, 0.25, 0.0, 0.95, null, null, null, null, emptyList(), 0.0))
        val clearMsg = empty.regressionMessage(clearOnly, empty.judge(clearOnly), "device-known.json")
        assertTrue(clearMsg, "ink fails by a clear margin, and device-known.json doesn't hold the card" in clearMsg)

        val borderlineOnly = card("tile-a", 324, Gates(0.0, 0.17, 0.0, 0.95, null, null, null, null, emptyList(), 0.0))
        val nearMsg = empty.regressionMessage(borderlineOnly, empty.judge(borderlineOnly), "device-known.json")
        assertTrue(nearMsg, "ink fails (borderline; needs an issue in device-known.json)" in nearMsg)

        // Mixed: ink past clear margin (25% > 19.5%) + shape borderline (SSIM 0.45 in [0.35, 0.50)).
        val mixed = card("tile-a", 324, Gates(0.0, 0.25, 0.0, 0.45, null, null, null, null, emptyList(), 0.0))
        val mixedMsg = empty.regressionMessage(mixed, empty.judge(mixed), "device-known.json")
        assertTrue(mixedMsg, "ink, shape fail (ink by a clear margin, shape borderline), and device-known.json doesn't hold the card" in mixedMsg)
    }

    @Test
    fun aScopedEntryExcusesOnlyItsListedChecksAndRejectsAnyOtherCheck() {
        fun metricsCard(case: String, width: Int, ink: Double = 0.0, region: Double = 0.0, ssim: Double = 0.95) =
            card(case, width, Gates(0.0, ink, region, ssim, null, null, null, null, emptyList(), 0.0))

        val f = file(
            "w324/tile-b" to mapOf("region" to "#2338", "shape" to "#2338", "level" to "scoped"),
            "w150/tile-a" to mapOf("shape" to "#1333"),
        )
        val known = DeviceKnown(f)
        assertEquals(emptyList<String>(), known.problems(setOf("tile-a", "tile-b")))
        val bad = DeviceKnown(file(
            "w324/tile-a" to mapOf("shape" to "#2338", "level" to "bogus"),
            "w324/tile-b" to mapOf("level" to "scoped"),
        )).problems(setOf("tile-a", "tile-b"))
        assertEquals(bad.toString(), 2, bad.size)

        // Listed checks failing clearly (or borderline) stay open under the scoped entry.
        val clearListed = known.judge(metricsCard("tile-b", 324, region = 0.40, ssim = 0.10))
        assertEquals("open", clearListed.status)
        assertEquals(mapOf("region" to "#2338", "shape" to "#2338"), clearListed.issues)
        assertEquals(emptyList<String>(), clearListed.stale)
        val borderlineListed = known.judge(metricsCard("tile-b", 324, region = 0.0, ssim = 0.45))
        assertEquals("open", borderlineListed.status)
        assertEquals(mapOf("shape" to "#2338"), borderlineListed.issues)
        assertEquals(listOf("region"), borderlineListed.stale)

        // A recolored body tripping an unlisted check (ink) fails as a regression naming the entry's issue.
        val recolored = metricsCard("tile-b", 324, ink = 0.25, region = 0.40, ssim = 0.10)
        val recVerdict = known.judge(recolored)
        assertEquals("regression", recVerdict.status)
        assertEquals(listOf("ink"), recVerdict.unlisted)
        val recMsg = known.regressionMessage(recolored, recVerdict, "device-known.json")
        assertTrue(recMsg, "#2338" in recMsg && "outside its entry, which names only region, shape" in recMsg)

        // Even a borderline failure on an unlisted check (ink = 17%) fails as a regression.
        val borderlineOther = known.judge(metricsCard("tile-b", 324, ink = 0.17, region = 0.40, ssim = 0.10))
        assertEquals("regression", borderlineOther.status)
        assertEquals(listOf("ink"), borderlineOther.unlisted)

        // Unlisted check alone while listed checks pass still fails and names #2338.
        val onlyOther = metricsCard("tile-b", 324, ink = 0.25)
        val onlyOtherVerdict = known.judge(onlyOther)
        assertEquals("regression", onlyOtherVerdict.status)
        assertEquals(listOf("ink"), onlyOtherVerdict.unlisted)
        assertTrue(known.regressionMessage(onlyOther, onlyOtherVerdict, "device-known.json").contains("#2338"))

        // A blank check value on a scoped entry never excuses that check.
        val blankScoped = DeviceKnown(file("w324/tile-c" to mapOf("region" to "#2338", "ink" to "", "level" to "scoped")))
        assertEquals("regression", blankScoped.judge(metricsCard("tile-c", 324, ink = 0.25, region = 0.40)).status)

        // An entry without a level covers its checks alone, as a scoped one does.
        assertEquals("open", known.judge(metricsCard("tile-a", 150, ssim = 0.10)).status)
        assertEquals("regression", known.judge(metricsCard("tile-a", 150, ink = 0.40, ssim = 0.10)).status)

        // Clear pass marks listed checks stale, and prune drops stale checks while preserving "level": "scoped".
        val halfPass = metricsCard("tile-b", 324, region = 0.40, ssim = 0.90)
        val halfVerdict = known.judge(halfPass)
        assertEquals("open", halfVerdict.status)
        assertEquals(listOf("shape"), halfVerdict.stale)
        known.prune(mapOf(halfPass to halfVerdict))
        val pruned = JSONObject(f.readText())
        assertEquals("#2338", pruned.getJSONObject("w324/tile-b").getString("region"))
        assertEquals("scoped", pruned.getJSONObject("w324/tile-b").getString("level"))
        assertTrue(!pruned.getJSONObject("w324/tile-b").has("shape"))

        // When every listed check on a scoped entry passes by a clear margin, staleEntry is true and prune removes the whole entry.
        val fullPassKnown = DeviceKnown(file("w324/tile-b" to mapOf("region" to "#2338", "shape" to "#2338", "level" to "scoped")))
        val fullPass = metricsCard("tile-b", 324, region = 0.0, ssim = 0.95)
        val fullVerdict = fullPassKnown.judge(fullPass)
        assertEquals("match", fullVerdict.status)
        assertEquals(listOf("region", "shape"), fullVerdict.stale)
        assertTrue(fullVerdict.staleEntry)
        val f2 = file("w324/tile-b" to mapOf("region" to "#2338", "shape" to "#2338", "level" to "scoped"))
        val k2 = DeviceKnown(f2)
        k2.prune(mapOf(fullPass to k2.judge(fullPass)))
        assertTrue("prune removes fully-stale scoped entry", !JSONObject(f2.readText()).has("w324/tile-b"))

        // Unknown/typo "level" values (e.g. "scope", "scoped ", "") must excuse nothing in judge (as an entry without a level does its checks).
        for (typo in listOf("scope", "scoped ", "")) {
            val badKnown = DeviceKnown(file("w324/tile-b" to mapOf("region" to "#2338", "level" to typo)))
            val c = metricsCard("tile-b", 324, region = 0.40)
            val v = badKnown.judge(c)
            assertEquals("typo level '$typo' must fail as regression", "regression", v.status)
            assertEquals(listOf("region"), v.unlisted)
            assertTrue(badKnown.regressionMessage(c, v, "device-known.json").contains("invalid level"))
        }
    }

    @Test
    fun updateKnownWritesNewClearEntriesAsScopedAndLeavesAnEntryWithoutALevelSo() {
        fun metricsCard(case: String, width: Int, ink: Double = 0.0, ssim: Double = 0.95) =
            card(case, width, Gates(0.0, ink, 0.0, ssim, null, null, null, null, emptyList(), 0.0))

        val f = file(
            "w150/legacy-clear" to mapOf("ink" to "#1071"),
            "w150/existing-scoped" to mapOf("ink" to "#2337", "level" to "scoped"),
            "w150/existing-borderline" to mapOf("shape" to "#2201", "level" to "borderline"),
            "w150/undrawn-scoped" to mapOf("region" to "#2338", "level" to "scoped"),
            "w150/typo-level" to mapOf("ink" to "#2338", "level" to "scope"),
        )
        DeviceKnown(f).write(listOf(
            metricsCard("new-clear", 324, ink = 0.30),
            metricsCard("new-borderline", 324, ssim = 0.45),
            metricsCard("legacy-clear", 150, ink = 0.30),
            metricsCard("existing-scoped", 150, ink = 0.30),
            metricsCard("existing-borderline", 150, ssim = 0.10),
            metricsCard("typo-level", 150, ink = 0.30),
        ))
        val written = JSONObject(f.readText())
        assertEquals("scoped", written.getJSONObject("w324/new-clear").optString("level"))
        assertEquals("borderline", written.getJSONObject("w324/new-borderline").optString("level"))
        assertTrue("an entry without a level stays so", !written.getJSONObject("w150/legacy-clear").has("level"))
        assertEquals("#2337", written.getJSONObject("w150/existing-scoped").optString("ink"))
        assertEquals("scoped", written.getJSONObject("w150/existing-scoped").optString("level"))
        assertEquals("scoped", written.getJSONObject("w150/existing-borderline").optString("level"))
        assertEquals("scoped", written.getJSONObject("w150/undrawn-scoped").optString("level"))
        assertEquals("scope", written.getJSONObject("w150/typo-level").optString("level"))
    }

    @Test
    fun theCommittedListIsWellFormed() {
        val corpus = File(RepoFiles.root, "engines/engine-vitro/src/test/parity")
        val cases = File(corpus, "corpus").listFiles().orEmpty().filter { it.name.endsWith(".json") }.map { it.name.removeSuffix(".json") }.toSet()
        val problems = DeviceKnown(File(corpus, "device-known.json")).problems(cases)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
