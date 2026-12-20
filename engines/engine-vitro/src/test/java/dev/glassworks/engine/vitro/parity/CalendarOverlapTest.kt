/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.parity.ParityGates.Run
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Test

/** Device run 50594485692, b004 w150 locale-de-calendar-month. Crops at x=959, y=978 (13) and 1141 (4). */
class CalendarOverlapTest {
    private fun grey(v: Int) = 0xff000000.toInt() or (v * 0x010101)

    private fun measured(day: String, shade: Int, webBox: IntArray, vitroBox: IntArray): List<ParityGates.Profile> {
        fun read(side: String): IntArray {
            val image = ImageIO.read(requireNotNull(javaClass.getResource("calendar-$day-$side.png")))
            return image.getRGB(0, 0, 19, 30, null, 0, 19)
        }
        val link = Run("+1", "+1", 1, intArrayOf(0, 0, 19, 21), 11.0, 400, grey(225))
        fun runs(box: IntArray) = listOf(link, Run(day, day, 1, box, 12.0, 400, grey(shade)))
        val (web, vitro) = ParityGates.pairedProfiles(
            ParityGates.TextPair(link, link, emptyList()), read("web"), 19, 30, read("vitro"), 19, 30,
            1.5f, runs(webBox), runs(vitroBox), withColumns = true,
        )!!
        return listOf(web!!, vitro!!)
    }

    @Test fun theBrightThirteenTouchingBothFadedGlyphsDoesNotSetTheLinksHeight() {
        // Actual dump coordinates relative to the crop, then the same widths shifted so
        // both readers miss one antialiased column of the day on the same side.
        for (right in listOf(20, 18, 22)) {
            val profiles = measured("13", 225, intArrayOf(right - 20, 8, 20, 22), intArrayOf(right - 21, 8, 21, 22))
            for ((i, p) in profiles.withIndex()) {
                assertEquals(4, p.top)
                assertEquals("right=$right side=$i", 12, p.height)
                assertEquals(15, p.width)
                assertEquals(if (i == 0) 36.938776 else 36.234694, p.mass, 1e-6)
            }
        }
    }

    @Test fun bothReadersDropTheDimFourWhenTheLinkBoxesMatch() {
        val (web, vitro) = measured("4", 111, intArrayOf(5, 8, 10, 22), intArrayOf(4, 8, 11, 22))
        assertEquals(47.873096, web.mass, 1e-6)
        assertEquals(47.868020, vitro.mass, 1e-6)
        // On the device the entire line is one row lower in Vitro.
        assertEquals(15, web.top + web.height)
        assertEquals(16, vitro.top + vitro.height)
    }

    @Test fun theDayCanCrossBothLinkBoxesDespiteDifferentLineMetrics() {
        val w = 25
        val image = IntArray(w * 34) { grey(28) }
        for (y in 5..14) for (x in listOf(1, 2, 22, 23)) image[y * w + x] = grey(225)
        fun link(h: Int) = Run("+1 נוספים", "+1 נוספים", 1, intArrayOf(0, 0, w, h), 11.0, 400, grey(225))
        fun day(y: Int) = Run("4", "4", 1, intArrayOf(5, y, 14, 32 - y), 12.0, 400, grey(111))
        val web = link(26)
        val vitro = link(22)
        val clean = ParityGates.inkProfile(image, w, 34, web.box!!, web.color, withColumns = true)
        for (y in 14..30) image[y * w + 12] = grey(111)
        fun pair(neighbour: Run) = ParityGates.pairedProfiles(
            ParityGates.TextPair(web, vitro, emptyList()), image, w, 34, image, w, 34, 1.5f,
            listOf(web, day(10)), listOf(vitro, neighbour), withColumns = true,
        )!!
        assertEquals(clean to clean, pair(day(11)))
        // A different owner still forces both sides to keep the ambiguous stroke.
        val mismatch = pair(day(11).copy(text = "7", visible = "7"))
        assertEquals(26, mismatch.first!!.let { it.top + it.height })
        assertEquals(22, mismatch.second!!.let { it.top + it.height })
    }

    @Test fun keepTheLinksFaintEdgeJustOutsideTheDayBox() = touchingDay(48)

    @Test fun aBrightDayTouchingTheLinkFromAboveOrBelowLeavesItsMassIntact() = touchingDay(112)

    private fun touchingDay(lastPixel: Int) {
        val w = 19
        val h = 30
        for (above in listOf(false, true)) {
            fun row(y: Int) = if (above) h - 1 - y else y
            val link = intArrayOf(0, row(if (above) 20 else 0), w, 21)
            val day = intArrayOf(5, row(if (above) 29 else 12), 10, 18)
            val image = IntArray(w * h) { grey(28) }
            fun profile() = ParityGates.inkProfile(
                image, w, h, link, grey(225), withColumns = true,
                otherBoxes = listOf(ParityGates.Neighbour(day, grey(225))), minGapPx = 3.0,
            )!!
            for (y in 5..10) for (x in listOf(2, 11)) image[row(y) * w + x] = grey(126)
            // At 48 the last pixel clears only the link's own cut. At 112 both masks touch.
            image[row(11) * w + 11] = grey(lastPixel)
            val clean = profile()
            for (y in 12..25) image[row(y) * w + 11] = grey(225)
            assertEquals("day above=$above", clean, profile())
        }
    }
}
