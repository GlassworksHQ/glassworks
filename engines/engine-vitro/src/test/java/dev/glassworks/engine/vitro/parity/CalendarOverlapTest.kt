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

    @Test fun crossingOwnershipDoesNotDependOnTheOrderOfTheTwoDays() {
        val w = 25
        val link = Run("+1", "+1", 1, intArrayOf(0, 0, w, 21), 11.0, 400, grey(225))
        val clean = IntArray(w * 30) { grey(28) }
        for (y in 4..14) for (x in listOf(1, 2, 22, 23)) clean[y * w + x] = grey(105)
        val expected = ParityGates.inkProfile(clean, w, 30, link.box!!, link.color, withColumns = true)
        fun day(name: String, x: Int, shade: Int) =
            Run(name, name, 1, intArrayOf(x - 1, 8, 3, 22), 12.0, 400, grey(shade))
        // The higher-contrast day separates first. It is on the other side in the second dump.
        fun pair(first: String, second: String, omitSecond: Boolean = false): Pair<ParityGates.Profile?, ParityGates.Profile?> {
            val web = clean.copyOf()
            val vitro = clean.copyOf()
            for (y in 12..25) {
                web[y * w + 7] = grey(225)
                web[y * w + 17] = grey(152)
                vitro[y * w + 17] = grey(225)
                if (!omitSecond) vitro[y * w + 7] = grey(152)
            }
            return ParityGates.pairedProfiles(
                ParityGates.TextPair(link, link, emptyList()), web, w, 30, vitro, w, 30, 1.5f,
                listOf(link, day(first, 7, 225), day(second, 17, 152)),
                listOf(link, day(second, 17, 225), day(first, 7, 152)), withColumns = true,
            )!!
        }
        assertEquals(expected to expected, pair("4", "5"))
        // Equal sets but different counts must keep the ambiguous ink on both sides.
        val mismatch = pair("4", "4", omitSecond = true)
        assertEquals(17, mismatch.first!!.height)
        assertEquals(17, mismatch.second!!.height)
    }

    @Test fun directDayHaloOutsideItsBoxIsNotALinkEdgeJustBecauseItTouchesTheLinkDiagonally() {
        val w = 19
        val image = IntArray(w * 30) { grey(28) }
        val day = ParityGates.Neighbour(intArrayOf(5, 12, 10, 18), grey(225))
        fun profile() = ParityGates.inkProfile(
            image, w, 30, intArrayOf(0, 0, w, 21), grey(225), withColumns = true,
            otherBoxes = listOf(day), minGapPx = 3.0,
        )
        for (y in 5..10) for (x in listOf(2, 10)) image[y * w + x] = grey(126)
        val clean = profile()
        for (y in 12..25) image[y * w + 11] = grey(225)
        // At 20/197 this pixel misses the old cut. At 20/98 it adds a spurious seventh row.
        image[11 * w + 11] = grey(48)
        assertEquals(clean, profile())
        // If both strokes have direct contact, the day has no stronger claim outside its box.
        image[10 * w + 11] = grey(126)
        val tied = profile()
        for (y in 12..25) image[y * w + 11] = grey(28)
        assertEquals(profile(), tied)
    }

    @Test fun keepTheLinksBrightStrokeAndFaintEdgeWhenTheDayTouchesFromEitherSide() {
        val w = 19
        val h = 30
        for (above in listOf(true, false)) {
            fun row(y: Int) = if (above) h - 1 - y else y
            val link = intArrayOf(0, row(if (above) 20 else 0), w, 21)
            val day = intArrayOf(5, row(if (above) 29 else 12), 10, 18)
            val image = IntArray(w * h) { grey(28) }
            fun profile() = ParityGates.inkProfile(
                image, w, h, link, grey(225), withColumns = true,
                otherBoxes = listOf(ParityGates.Neighbour(day, grey(225))), minGapPx = 3.0,
            )!!
            for (y in 5..10) for (x in listOf(2, 11)) image[row(y) * w + x] = grey(126)
            // The bright stroke touches the day in both masks. Its faint edge clears only
            // the link's own cut and must survive even though it touches the day diagonally.
            image[row(11) * w + 11] = grey(112)
            image[row(11) * w + 10] = grey(48)
            val clean = profile()
            for (y in 12..25) image[row(y) * w + 11] = grey(225)
            assertEquals("day above=$above", clean, profile())
        }
    }
}
