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
    private fun gates(ink: Double = 0.0, weight: Double? = null, text: String? = null, problems: List<String> = emptyList()) = Gates(
        0.0, ink, 0.0, 0.95, weight, text, null, null, problems, 0.0,
        text?.let { DeviceParityReportTest.weightTolerance(it) } ?: ParityGates.MAX_WEIGHT,
    )

    private fun card(case: String, width: Int?, g: Gates?, finding: String? = null, error: String? = null) =
        Card(case, width, "b000", g, null, emptyList(), error, finding)

    private fun file(vararg entries: Pair<String, Map<String, String>>) = File.createTempFile("device-known", ".json").apply {
        writeText(JSONObject().put("_comment", "x").apply { entries.forEach { (k, v) -> put(k, JSONObject(v as Map<*, *>)) } }.toString())
    }

    @Test
    fun aCardTheListHoldsIsOpenAndANewOneFailsOnlyClearlyPastAGate() {
        val known = DeviceKnown(file("w150/tile-a" to mapOf("ink" to "#1071")))
        // Listed: open whatever it fails today (its card type's issue covers every check).
        assertEquals("open", known.judge(card("tile-a", 150, gates(ink = 0.2))).status)
        val both = known.judge(card("tile-a", 150, gates(ink = 0.2, problems = listOf("not in Vitro: “On”"))))
        assertEquals("open", both.status)
        assertEquals("#1071", both.issues["text-missing"])
        // Not listed: past a gate by the clear margin fails the run; nearer it is borderline, never a failure.
        assertEquals("regression", known.judge(card("tile-a", 324, gates(ink = 0.25))).status)
        assertEquals("borderline", known.judge(card("tile-a", 324, gates(ink = 0.17))).status)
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
    fun theListNamesAnIssueForEveryCheckAndOnlyRealWidthsAndCases() {
        val known = DeviceKnown(file(
            "w150/tile-a" to mapOf("ink" to "#1071"), "w150/tile-b" to mapOf("ink" to ""), "w999/tile-a" to mapOf("ink" to "#1"),
            "view/gone" to mapOf("ink" to "#1"), "w324/tile-a" to mapOf("pixels" to "#1"),
        ))
        val problems = known.problems(setOf("tile-a", "tile-b"))
        assertEquals(problems.toString(), 4, problems.size)
        // "pending": known until CI files the card type's issue.
        val pending = DeviceKnown(file("w150/tile-a" to mapOf("ink" to "pending")))
        assertTrue(pending.problems(setOf("tile-a")).isEmpty())
        assertEquals(1, pending.pending)
        assertEquals("open", pending.judge(card("tile-a", 150, gates(ink = 0.2))).status)
        assertTrue(problems.any { "w150/tile-b" in it && "issue" in it })
        assertTrue(problems.any { "w999" in it })
        assertTrue(problems.any { "gone" in it })
        assertTrue(problems.any { "`pixels` isn't a check" in it })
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
    fun theCommittedListIsWellFormed() {
        val corpus = File(RepoFiles.root, "engines/engine-vitro/src/test/parity")
        val cases = File(corpus, "corpus").listFiles().orEmpty().filter { it.name.endsWith(".json") }.map { it.name.removeSuffix(".json") }.toSet()
        val problems = DeviceKnown(File(corpus, "device-known.json")).problems(cases)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
