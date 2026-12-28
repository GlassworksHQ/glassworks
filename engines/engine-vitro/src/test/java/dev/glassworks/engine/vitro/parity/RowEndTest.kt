/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.parity.ParityGates.Run
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A text the end of its row cuts or fades isn't weighed: of its last character only a few faint or cut pixels show.
 * On w324/heading-badges-options (run 51139200899, shard 23) the ":" of "12:34 (Paused)" under the heading's fade read
 * weight -12.4% and width +18.2%, over pictures with no differing pixel.
 */
class RowEndTest {
    private fun run(visible: String, text: String, lines: Int = 1, faded: Boolean = false) =
        Run(visible, text, lines, intArrayOf(0, 0, 30, 26), 14.0, 400, faded = faded)

    @Test fun aTextItsScrollerCutsIsNotWeighed() {
        assertEquals("cut at its row's end", ParityGates.rowEnd(run("12:", "12:34 (Paused)")))
        assertEquals("cut at its start, scrolled or right to left", "cut at its row's end", ParityGates.rowEnd(run("Lamp", "Reading Lamp")))
        assertEquals("cut on both sides of mixed Hebrew and English", "cut at its row's end", ParityGates.rowEnd(run("Lamp סלון", "Lamp 2 מנורת סלון")))
        assertEquals("a bidi control isn't drawn", null, ParityGates.rowEnd(run("21 °C", "\u200E21 °C")))
    }

    @Test fun aWholeTextUnderTheFadeIsNotWeighed() {
        assertEquals("faded at its row's end", ParityGates.rowEnd(run("On", "On", faded = true)))
        val dump = JSONObject("""{"texts": [{"slot": 0, "text": "On", "visible": "On", "faded": true}, {"slot": 0, "text": "On", "visible": "On"}]}""")
        assertEquals(listOf(true, false), DeviceTextRuns.read(dump, 0, emptyList()) { null }.map { it.faded })
    }

    @Test fun aLineScrolledBehindAHeaderIsNotWeighed() {
        val dump = JSONObject("""{"texts": [{"slot": 0, "text": "7", "visible": "7", "cut": true}, {"slot": 0, "text": "7", "visible": "7"}]}""")
        val runs = DeviceTextRuns.read(dump, 0, emptyList()) { null }
        assertEquals(listOf("cut at its top or bottom", null), runs.map(ParityGates::rowEnd))
    }

    @Test fun aWholeAnEllipsizedOrAWrappedTextIsWeighed() {
        assertNull(ParityGates.rowEnd(run("Utilities", "Utilities")))
        assertNull("spaces a page collapses", ParityGates.rowEnd(run("On  now", "On now")))
        assertNull("the \"…\" is drawn whole", ParityGates.rowEnd(run("Reading L…", "Reading Lamp")))
        assertNull(ParityGates.rowEnd(run("Three lights are", "Three lights are on", lines = 2)))
        assertNull("other words are the text gate's", ParityGates.rowEnd(run("Off", "On")))
    }

    @Test fun aCardWithNothingElseToWeighIsUnmeasured() {
        assertEquals(true, DeviceParityReportTest.weightUnmeasured(leftOut = 0, measured = 0, unjudged = 1))
    }

    @Test fun cutAmountsDifferingByTwoPxOrShowingWholeFailTheCard() {
        // #4675: Vitro shows a cut line whole, or cuts it 2 px higher/lower than Home Assistant.
        fun cutRun(cut: Boolean, top: Double = 0.0, bottom: Double = 0.0) =
            Run("7", "7", 1, intArrayOf(0, 0, 20, 26), 14.0, 400, cut = cut, cutTop = top, cutBottom = bottom)
        val haCut = cutRun(cut = true, top = 6.0)
        // Vitro shows the line whole (0 px cut): fails.
        val whole = ParityGates.cutProblems(listOf(ParityGates.TextPair(haCut, cutRun(cut = false), emptyList())))
        assertEquals(1, whole.size)
        assertEquals("cut differently: “7” is cut at its top by 6.0 px on the web, 0.0 px in Vitro", whole.single())
        // Vitro cuts it 2 px elsewhere (8.0 vs 6.0): fails.
        val off2 = ParityGates.cutProblems(listOf(ParityGates.TextPair(haCut, cutRun(cut = true, top = 8.0), emptyList())))
        assertEquals(1, off2.size)
        assertEquals("cut differently: “7” is cut at its top by 6.0 px on the web, 8.0 px in Vitro", off2.single())
        // Vitro cuts it within < 2 px (7.5 vs 6.0): passes.
        assertEquals(emptyList<String>(), ParityGates.cutProblems(listOf(ParityGates.TextPair(haCut, cutRun(cut = true, top = 7.5), emptyList()))))
        // Vitro cuts a line HA shows whole: fails.
        val vitroOnly = ParityGates.cutProblems(listOf(ParityGates.TextPair(cutRun(cut = false), cutRun(cut = true, bottom = 5.0), emptyList())))
        assertEquals(1, vitroOnly.size)
        assertEquals("cut differently: “7” is cut at its bottom by 0.0 px on the web, 5.0 px in Vitro", vitroOnly.single())
    }

    @Test fun deviceTextRunsScalesWebCutAmountsDropsOffScreenTextsAndCoversViewFooter() {
        // #4675 + #4767: web cut amounts scale by dpr, Vitro's stay in device px; off-screen texts drop; view-footer trims straddling runs.
        val webDump = JSONObject("""{"dpr": 1.5, "texts": [
            {"slot": 0, "text": "7", "visible": "7", "box": {"x": 10, "y": 10, "w": 20, "h": 20}, "cut": true, "cutTop": 4.0},
            {"slot": 0, "text": "Off", "visible": "Off", "box": {"x": 10, "y": 2500, "w": 40, "h": 20}},
            {"slot": 0, "text": "Grid export", "visible": "Grid export", "box": {"x": 100, "y": 2270, "w": 150, "h": 20}}
        ]}""")
        val footer = listOf(ParityGates.ChromeRegion("view-footer", intArrayOf(210, 2260, 1200, 120)))
        val toPx: (JSONObject) -> IntArray = { b -> intArrayOf(b.getInt("x"), b.getInt("y"), b.getInt("w"), b.getInt("h")) }
        val runs = DeviceTextRuns.read(webDump, 0, footer, screenHeight = 2400, toPx = toPx)
        assertEquals(listOf("7", "Grid export"), runs.map { it.visible })
        assertEquals(6.0, runs[0].cutTop, 1e-6)
        assertEquals(listOf(100, 2270, 110, 20), runs[1].weighBox!!.toList())
        val vitroDump = JSONObject("""{"px": true, "texts": [{"slot": 0, "text": "7", "visible": "7", "cut": true, "cutTop": 6}]}""")
        assertEquals(6.0, DeviceTextRuns.read(vitroDump, 0, emptyList()) { null }.single().cutTop, 1e-6)
    }
}
