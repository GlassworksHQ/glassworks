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
}
