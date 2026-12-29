/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The strict gates on made-up pixels and runs: no Android, no device. */
class ParityGatesTest {
    private val black = 0xff000000.toInt()
    private val white = 0xffffffff.toInt()

    /** [w] x [h] black, with white columns [x0, x1) on rows [y0, y1). */
    private fun bars(w: Int, h: Int, x0: Int, x1: Int, y0: Int = 2, y1: Int = h - 2) =
        IntArray(w * h) { i -> if (i % w in x0 until x1 && i / w in y0 until y1) white else black }

    @Test
    fun inkShareCountsOnlyTheInk() {
        val a = bars(100, 10, 10, 20)
        val b = bars(100, 10, 10, 20)
        val differs = BooleanArray(1000)
        // Two of the 60 ink samples differ: 1/30 of the ink, 0.2% of the crop.
        differs[2 * 100 + 10] = true; differs[3 * 100 + 10] = true
        val ink = ParityGates.inkShare(a, b, differs, 100)
        assertEquals(60, ink.ink)
        assertEquals(2.0 / 60, ink.share, 1e-9)
        // The union: ink on either side counts.
        assertEquals(120, ParityGates.inkShare(a, bars(100, 10, 30, 40), BooleanArray(1000), 100).ink)
    }

    @Test
    fun weightIsInkPerColumnAndWidthIsItsExtent() {
        val thin = ParityGates.inkProfile(bars(40, 10, 5, 15), 40, 10, intArrayOf(0, 0, 40, 10))!!
        val wide = ParityGates.inkProfile(bars(40, 10, 5, 20), 40, 10, intArrayOf(0, 0, 40, 10))!!
        assertEquals(10, thin.width)
        assertEquals(15, wide.width)
        // Solid bars: the same ink per column, whatever the width.
        assertEquals(thin.weight, wide.weight, 1e-9)
        val heavier = ParityGates.inkProfile(bars(40, 10, 5, 15, y0 = 1, y1 = 9), 40, 10, intArrayOf(0, 0, 40, 10))!!
        assertTrue(heavier.weight > thin.weight)
        assertNull(ParityGates.inkProfile(bars(40, 10, 5, 15), 40, 10, intArrayOf(50, 0, 10, 10)))
    }

    /** [bars] with [ink] for the bars and [ground] around them, and one column of [fringe] on each side of them. */
    private fun greyBars(ink: Int, ground: Int, fringe: Int, w: Int = 40, h: Int = 10, x0: Int = 5, x1: Int = 15) =
        IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                y !in 2 until h - 2 -> ground
                x in x0 until x1 -> ink
                x == x0 - 1 || x == x1 -> fringe
                else -> ground
            }
        }

    private fun grey(v: Int) = (0xff shl 24) or (v shl 16) or (v shl 8) or v

    @Test
    fun faintTextIsWeighedAsPlainTextIs() {
        val box = intArrayOf(0, 0, 40, 10)
        // HA's dark card (#1c1c1c) under white text and under a disabled label (#5e5e5e), each with a fringe column at
        // 35% of the way to its ink: ink for both, so the two weigh the same and are as wide. (A fixed 12% cut kept the
        // white text's fringe, at 31% contrast, and dropped the label's, at 9%.)
        val plain = ParityGates.inkProfile(greyBars(grey(0xff), grey(0x1c), grey(0x1c + (0xff - 0x1c) * 35 / 100)), 40, 10, box)!!
        val faint = ParityGates.inkProfile(greyBars(grey(0x5e), grey(0x1c), grey(0x1c + (0x5e - 0x1c) * 35 / 100)), 40, 10, box)!!
        assertEquals(plain.width, faint.width)
        assertEquals(plain.weight, faint.weight, 0.01)
        // A fringe at 10% of the way to its ink is fringe for both.
        val plainSoft = ParityGates.inkProfile(greyBars(grey(0xff), grey(0x1c), grey(0x1c + (0xff - 0x1c) / 10)), 40, 10, box)!!
        val faintSoft = ParityGates.inkProfile(greyBars(grey(0x5e), grey(0x1c), grey(0x1c + (0x5e - 0x1c) / 10)), 40, 10, box)!!
        assertEquals(10, plainSoft.width)
        assertEquals(10, faintSoft.width)
        // A box over the bare card holds no ink.
        assertEquals(0, ParityGates.inkProfile(IntArray(400) { grey(0x1c) }, 40, 10, box)!!.width)
        // The same with each run's text color, as the device dumps give it.
        val plainC = ParityGates.inkProfile(greyBars(grey(0xff), grey(0x1c), grey(0x1c + (0xff - 0x1c) * 35 / 100)), 40, 10, box, grey(0xff))!!
        val faintC = ParityGates.inkProfile(greyBars(grey(0x5e), grey(0x1c), grey(0x1c + (0x5e - 0x1c) * 35 / 100)), 40, 10, box, grey(0x5e))!!
        assertEquals(plainC.width, faintC.width)
        assertEquals(plainC.weight, faintC.weight, 0.01)
        assertEquals(plain.weight, plainC.weight, 0.01)
        assertEquals(10, ParityGates.inkProfile(greyBars(grey(0x5e), grey(0x1c), grey(0x1c + (0x5e - 0x1c) / 10)), 40, 10, box, grey(0x5e))!!.width)
        assertEquals(0, ParityGates.inkProfile(IntArray(400) { grey(0x1c) }, 40, 10, box, grey(0x5e))!!.width)
    }

    private fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b

    /**
     * A light grey label (#e1e1e1) over a picture: the picture's white (#f1f3f8) around and under the glyphs (bars on
     * columns 10 until 20, a fringe column at 35% on each side) and [image] on the box's first [imageCols] columns, with
     * a column blended half into the white after it.
     */
    private fun labelOverImage(image: Int, imageCols: Int, w: Int = 40, h: Int = 12): IntArray {
        val ground = rgb(0xf1, 0xf3, 0xf8); val ink = grey(0xe1)
        fun mix(a: Int, b: Int, t: Double) = rgb(
            ((a shr 16 and 0xff) + ((b shr 16 and 0xff) - (a shr 16 and 0xff)) * t).toInt(),
            ((a shr 8 and 0xff) + ((b shr 8 and 0xff) - (a shr 8 and 0xff)) * t).toInt(),
            ((a and 0xff) + ((b and 0xff) - (a and 0xff)) * t).toInt(),
        )
        return IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            when {
                x < imageCols -> image
                x == imageCols -> mix(ground, image, 0.5)
                y !in 2 until h - 2 -> ground
                x in 10 until 20 -> ink
                x == 9 || x == 20 -> mix(ground, ink, 0.35)
                else -> ground
            }
        }
    }

    @Test
    fun textOverAnImageIsWeighedByItsOwnStrokes() {
        // A picture-elements card's "74%" over its picture: the two engines' boxes sit a pixel or two apart, so one
        // holds more of the picture's blue than the other. The blue is no blend of the label into its background (it
        // points another way from the white than the label's grey does), so with the label's color both sides weigh
        // the label alone: the same weight, and the width of its strokes.
        val box = intArrayOf(0, 0, 40, 12)
        val label = grey(0xe1)
        val blue = rgb(0x1d, 0xbc, 0xf0)
        val a = ParityGates.inkProfile(labelOverImage(blue, 6), 40, 12, box, label)!!
        val b = ParityGates.inkProfile(labelOverImage(blue, 4), 40, 12, box, label)!!
        assertEquals(12, a.width)
        assertEquals(12, b.width)
        assertEquals(a.weight, b.weight, 1e-9)
        // It weighs what the label over the bare white does.
        val bare = ParityGates.inkProfile(labelOverImage(blue, -1), 40, 12, box, label)!!
        assertEquals(bare.weight, a.weight, 1e-9)
        // Without the color the blue sets the peak and is weighed as ink: the two sides differ past the weight gate,
        // which is what a picture-elements label at 324 px did on the device.
        val na = ParityGates.inkProfile(labelOverImage(blue, 6), 40, 12, box)!!
        val nb = ParityGates.inkProfile(labelOverImage(blue, 4), 40, 12, box)!!
        assertTrue(abs(nb.weight / na.weight - 1) > ParityGates.MAX_WEIGHT)
        // A grey picture points the label's way, but far past the label's own contrast: not the label's ink either.
        val darkGrey = grey(0x80)
        val ga = ParityGates.inkProfile(labelOverImage(darkGrey, 6), 40, 12, box, label)!!
        val gb = ParityGates.inkProfile(labelOverImage(darkGrey, 4), 40, 12, box, label)!!
        assertEquals(12, ga.width)
        assertEquals(ga.weight, gb.weight, 1e-9)
    }

    @Test
    fun aDayNumberContinuingBelowAnOverflowLinkDoesNotWeighDownTheLink() {
        // b004 w150/locale-de-calendar-month (#3236): a 19 x 21 "+1" over a dim 4.
        // The 4 sits between the two glyphs. Its crossbar lands inside the box on one side only.
        val w = 19
        val h = 30
        val link = intArrayOf(0, 0, w, 21)
        val day = intArrayOf(5, 8, 10, 22)
        val clean = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if ((x in 4..5 && y in 5..13) || (x in 1..8 && y in 8..9) || (x in 14..15 && y in 3..14)) grey(225) else grey(28)
        }
        fun profile(image: IntArray, box: IntArray = day) = ParityGates.inkProfile(
            image, w, h, link, grey(225), withColumns = true, otherBoxes = listOf(ParityGates.Neighbour(box, grey(111))),
            minGapPx = 11 * 1.5 * ParityGates.NEIGHBOUR_GAP_EM,
        )!!
        // The same overlap can enter from above, as on the Hebrew grid's 17.
        fun fromAbove(image: IntArray, box: IntArray = day) = ParityGates.inkProfile(
            IntArray(image.size) { image[(h - 1 - it / w) * w + it % w] }, w, h,
            intArrayOf(0, h - link[3], w, link[3]), grey(225), withColumns = true,
            otherBoxes = listOf(ParityGates.Neighbour(intArrayOf(box[0], h - box[1] - box[3], box[2], box[3]), grey(111))),
            minGapPx = 11 * 1.5 * ParityGates.NEIGHBOUR_GAP_EM,
        )!!
        val expected = profile(clean)
        for (bar in 20..21) {
            val image = clean.clone()
            for (y in bar - 9..bar + 3) image[y * w + 11] = grey(111)
            for (x in 5..13) image[bar * w + x] = grey(111)
            assertEquals("crossbar at row $bar", expected, profile(image))
            assertEquals(fromAbove(clean), fromAbove(image))
            val strong = IntArray(image.size) { if (image[it] == grey(111)) grey(225) else image[it] }
            assertTrue("keep a full-strength descender", profile(strong).mass > expected.mass)
            assertTrue(fromAbove(strong).mass > expected.mass)
            // A second box alone proves nothing. The stroke must cross the edge inside that same box.
            assertTrue(profile(image, intArrayOf(5, 8, 10, 13)).mass > expected.mass)
            assertTrue(fromAbove(image, intArrayOf(5, 8, 10, 13)).mass > expected.mass)
            image[21 * w + 11] = grey(28)
            if (bar == 21) {
                // The crossbar still joins the stem diagonally on both sides of the missing pixel.
                assertEquals(expected, profile(image))
                for (x in listOf(10, 12)) image[21 * w + x] = grey(28)
            }
            assertTrue("keep a detached mark that stops at the edge", profile(image).mass > expected.mass)
            assertTrue(fromAbove(image).mass > expected.mass)
        }
    }

    @Test
    fun aFadedLinkOverTheDayNumberStillHasTheFullTextColourInTheDump() {
        // b005 w672 day 17. The link is drawn at half opacity, but both runs report #e1e1e1.
        val w = 25
        val day = ParityGates.Run("17", "17", 1, intArrayOf(0, 10, w, 22), 12.0, 400, grey(225))
        fun link(height: Int) = ParityGates.Run("+1", "+1", 1, intArrayOf(5, 0, 14, height), 11.0, 400, grey(225))
        val image = IntArray(w * 32) { grey(28) }
        for (y in 14..26) for (x in listOf(1, 2, 22, 23)) image[y * w + x] = grey(225)
        for (y in 6..17) image[y * w + 11] = grey(126)
        fun weighDay(runs: List<ParityGates.Run>) = ParityGates.inkProfile(
            image, w, 32, day.box!!, day.color, withColumns = true,
            otherBoxes = ParityGates.neighbourBoxes(day, runs), minGapPx = 3.0,
        )
        val original = weighDay(emptyList())
        assertEquals(original, weighDay(listOf(link(22))))
        assertEquals(original, weighDay(listOf(link(26))))
        val paired = ParityGates.pairedProfiles(
            ParityGates.TextPair(day, day, emptyList()), image, w, 32, image, w, 32, 1.5f,
            listOf(day, link(26)), listOf(day, link(22)), withColumns = true,
        )
        assertEquals(original to original, paired)
    }

    @Test
    fun aTallerLinkBoxOnOneSideAloneCannotRemoveTheDayStroke() {
        val w = 25
        val image = IntArray(w * 32) { grey(28) }
        for (y in 5..14) for (x in listOf(1, 2, 22, 23)) image[y * w + x] = grey(225)
        for (y in 13..27) image[y * w + 12] = grey(111)
        val day = ParityGates.Run("4", "4", 1, intArrayOf(5, 10, 14, 22), 12.0, 400, grey(111))
        fun link(height: Int) = ParityGates.Run("+1", "+1", 1, intArrayOf(0, 0, w, height), 11.0, 400, grey(225))
        // The visible pixels agree. A box ending one row before the required depth on just one
        // side must not turn identical screenshots into a row change.
        val web = link(25)
        val vitro = link(26)
        val pair = ParityGates.TextPair(web, vitro, emptyList())
        assertTrue(ParityGates.rowProblems(
            listOf(pair), image, w, 32, 0, image, w, 32, 0, 1.5f,
            webRuns = listOf(web, day), vitroRuns = listOf(vitro, day),
        ).isEmpty())
    }

    @Test
    fun aBrightDigitBetweenFadedLinkStrokesBelongsToTheNeighbour() {
        val w = 25
        val link = ParityGates.Run("+1", "+1", 1, intArrayOf(0, 0, w, 21), 11.0, 400, grey(225))
        val day = ParityGates.Run("4", "4", 1, intArrayOf(5, 8, 14, 22), 12.0, 400, grey(225))
        val image = IntArray(w * 30) { grey(28) }
        for (y in 4..14) for (x in listOf(1, 2, 22, 23)) image[y * w + x] = grey(126)
        fun measure() = ParityGates.inkProfile(
            image, w, 30, link.box!!, link.color, withColumns = true,
            otherBoxes = ParityGates.neighbourBoxes(link, listOf(link, day)), minGapPx = 3.0,
        )
        // The edge of the faded stroke is above the link's cut but below the digit's cut.
        image[5 * w + 3] = grey(48)
        val original = measure()
        for (y in 12..24) image[y * w + 12] = grey(225)
        for (y in 12..24) image[y * w + 13] = grey(48)
        assertEquals(original, measure())
        // w498 rtl-he-calendar-month: the taller link box admits a faint grid line.
        for (x in 0 until w) image[x] = grey(48)
        assertEquals(original, measure())
    }

    private fun crossingInk(start: Int, column: (Int) -> Int, mask: Boolean = true, gap: Int = -1): ParityGates.Profile {
        val w = 25
        val image = IntArray(w * 30) { grey(28) }
        for (y in 4..14) for (x in listOf(1, 2, 22, 23)) image[y * w + x] = grey(225)
        for (y in start..23) if (y != gap) image[y * w + column(y)] = grey(111)
        val neighbour = intArrayOf(4, 6, 17, 24)
        return ParityGates.inkProfile(
            image, w, 30, intArrayOf(0, 0, w, 21), grey(225), withColumns = true,
            otherBoxes = if (mask) listOf(ParityGates.Neighbour(neighbour, grey(111))) else emptyList(), minGapPx = 3.0,
        )!!
    }

    @Test
    fun aDiagonalStrokeContinuesAcrossTheEdgeInEightConnectedSteps() {
        val clean = crossingInk(24, { 0 })
        val diagonal = { y: Int -> y - 6 }
        assertEquals(clean, crossingInk(11, diagonal))
        assertEquals(clean, crossingInk(11, { y -> 24 - diagonal(y) }))
        assertTrue(crossingInk(11, diagonal, gap = 22).mass > clean.mass)
        // A diagonal that exits the neighbouring box cannot establish ownership.
        assertTrue(crossingInk(11, { y -> y - 2 }).mass > clean.mass)
    }

    @Test
    fun aThinTargetGlyphKeepsItsFaintDescenderInsideTheNeighbourBox() {
        // A partially covered stem spans the target's middle. Its lower end crosses the line
        // exactly like a neighbouring digit. Contrast alone cannot tell them apart.
        val stem = { _: Int -> 12 }
        val original = crossingInk(7, stem, mask = false)
        assertEquals(original, crossingInk(7, stem))
        assertEquals(crossingInk(10, stem, mask = false), crossingInk(10, stem))
        assertEquals(crossingInk(11, stem, mask = false), crossingInk(11, stem))
    }

    @Test
    fun neighbourInkInsideAnotherRunsBoxIsMaskedWithoutDroppingOwnInk() {
        val density = 1.5f
        val bg = grey(0x1c)
        val ink = grey(0xe1)
        fun minGap(run: ParityGates.Run) = run.size * density * ParityGates.NEIGHBOUR_GAP_EM

        // Exact b556 w324/rtl-he-clock-weather "10:08" geometry (#3226): a 210x100 glyph box where "מעונן חלקית"
        // (rows -23..7) leaves 'ת' at rows 0..0 (x=1..4, gap=16 px >= 12.6 px), 12+ blank rows sit above "10:08"
        // (rows 17..78 at x=8..205, 198 px wide), and "12 בנובמבר 2026" (rows 90..120) touches rows 97..99 (gap=18 px).
        val w = 210
        val h = 100
        val px = IntArray(w * h) { bg }
        for (x in 1..4) px[x] = ink
        // Unowned icon corner at the far right edge (same y=0..3 as 'ת', as on device b556 w324) must not mask the gap check.
        for (y in 0..3) for (x in 195..200) px[y * w + x] = ink
        fun isDigit(y: Int, x: Int) = y in 17..78 && (x in 8..16 || x in 95..103 || x in 197..205)
        for (y in 17..78) for (x in 8..205) if (isDigit(y, x)) px[y * w + x] = ink
        for (y in 97..99) for (x in 20..30) px[y * w + x] = ink
        val clockBox = intArrayOf(0, 0, w, h)
        val condBox = intArrayOf(0, -23, 108, 30)
        val dateBox = intArrayOf(12, 90, 158, 30)
        val clockRun = ParityGates.Run("10:08", "10:08", 1, clockBox, 56.0, 400, ink)
        val condRun = ParityGates.Run("מעונן חלקית", "מעונן חלקית", 1, condBox, 14.0, 400, ink)
        val dateRun = ParityGates.Run("12 בנובמבר 2026", "12 בנובמבר 2026", 1, dateBox, 14.0, 400, ink)
        val clean = IntArray(w * h) { i ->
            val y = i / w; val x = i % w
            if (isDigit(y, x) || (y in 0..3 && x in 195..200) || (y in 97..99 && x in 20..30)) ink else bg
        }

        val web = ParityGates.inkProfile(
            px, w, h, clockBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(clockRun, listOf(clockRun, condRun, dateRun)),
            minGapPx = minGap(clockRun),
        )!!
        val vitro = ParityGates.inkProfile(clean, w, h, clockBox, ink)!!
        assertEquals(198, web.width)
        assertEquals(198, vitro.width)
        // Owned 'ת' at y=0, x=1..4 (left of x=8..205) is dropped; unowned icon corner (x=195..200) and
        // bottom pixels overlapping the anchor columns (x=20..30) are kept by (a) and (d).
        assertEquals(0, web.top)
        assertEquals(100, web.height)
        assertEquals(vitro.weight, web.weight, 1e-9)

        // When no neighbour box covers the stray ink, it stays in the profile.
        val uncovered = ParityGates.inkProfile(
            px, w, h, clockBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(clockRun, listOf(clockRun)),
            minGapPx = minGap(clockRun),
        )!!
        assertEquals(205, uncovered.width)
        assertEquals(0, uncovered.top)

        // "Partly cloudy" (14 px) over "10:08 AM" (56 px): "AM" tops entering Partly cloudy's box stay connected to AM outside it.
        val cwW = 360; val cwH = 100
        val cwPx = IntArray(cwW * cwH) { bg }
        for (y in 0..78) for (x in 280..290) cwPx[y * cwW + x] = ink // stroke spanning into header box
        val cwClockBox = intArrayOf(0, 0, cwW, cwH)
        val cwHeaderBox = intArrayOf(240, -16, 120, 24)
        val cwClockRun = ParityGates.Run("10:08 AM", "10:08 AM", 1, cwClockBox, 56.0, 400, ink)
        val cwHeaderRun = ParityGates.Run("Partly cloudy", "Partly cloudy", 1, cwHeaderBox, 14.0, 400, ink)
        val cwProfile = ParityGates.inkProfile(
            cwPx, cwW, cwH, cwClockBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(cwClockRun, listOf(cwClockRun, cwHeaderRun)),
            minGapPx = minGap(cwClockRun),
        )!!
        assertEquals(0, cwProfile.top)
        assertEquals(79, cwProfile.height)

        // "Off" (12 px) over Pacifico name (14 px): name's lower strokes connect outside "Off"'s box and survive,
        // while "Off"'s own detached ink inside "Off"'s box far below is dropped.
        val fmW = 120; val fmH = 40
        val fmPx = IntArray(fmW * fmH) { bg }
        for (y in 4..26) for (x in 4..10) fmPx[y * fmW + x] = ink // Pacifico stroke entering Off's box (y=20..39)
        for (y in 34..38) for (x in 20..28) fmPx[y * fmW + x] = ink // detached "Off" stroke (gap=7 >= 3.15)
        val fmNameBox = intArrayOf(0, 0, fmW, fmH)
        val fmOffBox = intArrayOf(0, 20, 40, 20)
        val fmNameRun = ParityGates.Run("Hallway", "Hallway", 1, fmNameBox, 14.0, 500, ink)
        val fmOffRun = ParityGates.Run("Off", "Off", 1, fmOffBox, 12.0, 400, ink)
        val fmProfile = ParityGates.inkProfile(
            fmPx, fmW, fmH, fmNameBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(fmNameRun, listOf(fmNameRun, fmOffRun)),
            minGapPx = minGap(fmNameRun),
        )!!
        assertEquals(4, fmProfile.top)
        assertEquals(23, fmProfile.height)
        assertEquals(7, fmProfile.width)

        // "00" and "AM" (10 px, line-height 0.9) overlapping at their edges both keep their own strokes.
        val scW = 24; val scH = 30
        val scPx = IntArray(scW * scH) { bg }
        for (y in 2..14) for (x in 4..10) scPx[y * scW + x] = ink // "00"
        for (y in 16..28) for (x in 4..12) scPx[y * scW + x] = ink // "AM"
        val secBox = intArrayOf(0, 0, scW, 17)
        val amBox = intArrayOf(0, 14, scW, 16)
        val secRun = ParityGates.Run("00", "00", 1, secBox, 10.0, 500, ink)
        val amRun = ParityGates.Run("AM", "AM", 1, amBox, 10.0, 500, ink)
        val secProfile = ParityGates.inkProfile(
            scPx, scW, scH, secBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(secRun, listOf(secRun, amRun)),
            minGapPx = minGap(secRun),
        )!!
        assertEquals(2, secProfile.top)
        assertEquals(15, secProfile.height) // row 16 is only 1 px below 14 (< 0.15 * 15 = 2.25)

        // Grok #1 WITH a real neighbour box covering the j-dot: Pacifico 21 px "jump", gap=3 < 4.725 -> full 46 px survives.
        val jumpW = 50; val jumpH = 44
        val jumpPx = IntArray(jumpW * jumpH) { bg }
        for (y in 14..16) for (x in 2..6) jumpPx[y * jumpW + x] = ink
        for (y in 20 until jumpH) for (x in 2..47) {
            if (x in 2..6 || x in 20..24 || x in 43..47) jumpPx[y * jumpW + x] = ink
        }
        val jumpBox = intArrayOf(0, 0, jumpW, jumpH)
        val jumpNeighbour = ParityGates.Run("Above", "Above", 1, intArrayOf(0, 0, 12, 18), 14.0, 400, ink)
        val jumpRun = ParityGates.Run("jump", "jump", 1, jumpBox, 21.0, 400, ink)
        val jumpProfile = ParityGates.inkProfile(
            jumpPx, jumpW, jumpH, jumpBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(jumpRun, listOf(jumpRun, jumpNeighbour)),
            minGapPx = minGap(jumpRun),
        )!!
        assertEquals(46, jumpProfile.width)
        assertEquals(14, jumpProfile.top)
        assertEquals(30, jumpProfile.height)

        // Grok #2 WITH a real neighbour box covering the acute: Comic Neue 21 px "É", gap=1 < 4.725 -> acute survives.
        val eW = 20; val eH = 21
        val eAcutePx = IntArray(eW * eH) { bg }
        val ePlainPx = IntArray(eW * eH) { bg }
        for (y in 0..3) for (x in 8..12) eAcutePx[y * eW + x] = ink
        for (y in 5..20) for (x in 4..14) {
            if (x in 4..6 || y in 5..7 || y in 11..13 || y in 18..20) {
                eAcutePx[y * eW + x] = ink
                ePlainPx[y * eW + x] = ink
            }
        }
        val eBox = intArrayOf(0, 0, eW, eH)
        val eNeighbour = ParityGates.Run("Above", "Above", 1, intArrayOf(0, 0, eW, 4), 14.0, 400, ink)
        val eAcuteRun = ParityGates.Run("É", "É", 1, eBox, 21.0, 400, ink)
        val ePlainRun = ParityGates.Run("É", "É", 1, eBox, 21.0, 400, ink)
        val eAcuteProfile = ParityGates.inkProfile(
            eAcutePx, eW, eH, eBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(eAcuteRun, listOf(eAcuteRun, eNeighbour)),
            minGapPx = minGap(eAcuteRun),
        )!!
        assertEquals(0, eAcuteProfile.top)
        assertEquals(21, eAcuteProfile.height)
        val eProblems = ParityGates.rowProblems(
            listOf(ParityGates.TextPair(eAcuteRun, ePlainRun, emptyList())),
            eAcutePx, eW, eH, 0, ePlainPx, eW, eH, 0, density,
            webRuns = listOf(eAcuteRun, eNeighbour), vitroRuns = listOf(ePlainRun, eNeighbour),
        )
        assertTrue("missing acute on E must fail row check (+5 px top): $eProblems", eProblems.any { it.contains("ink top +5") })

        // Grok #3 WITH a real neighbour box covering the i-dot: Roboto 15 px "min" at line-height 0.9, gap=1 < 3.375.
        val minW = 30; val minH = 14
        val minPx = IntArray(minW * minH) { bg }
        val minDotlessPx = IntArray(minW * minH) { bg }
        for (y in 0..1) for (x in 14..15) minPx[y * minW + x] = ink
        for (y in 3..13) for (x in 3..26) {
            if (x in 3..5 || x in 14..15 || x in 24..26) {
                minPx[y * minW + x] = ink
                minDotlessPx[y * minW + x] = ink
            }
        }
        val minBox = intArrayOf(0, 0, minW, minH)
        val minNeighbour = ParityGates.Run("Above", "Above", 1, intArrayOf(10, 0, 10, 2), 14.0, 400, ink)
        val minRun = ParityGates.Run("min", "min", 1, minBox, 15.0, 400, ink)
        val minProfile = ParityGates.inkProfile(
            minPx, minW, minH, minBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(minRun, listOf(minRun, minNeighbour)),
            minGapPx = minGap(minRun),
        )!!
        val dotlessProfile = ParityGates.inkProfile(
            minDotlessPx, minW, minH, minBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(minRun, listOf(minRun, minNeighbour)),
            minGapPx = minGap(minRun),
        )!!
        assertEquals(0, minProfile.top)
        assertEquals(14, minProfile.height)
        assertEquals(3, dotlessProfile.top)
        assertTrue("i-dot must contribute to ink mass", minProfile.weight > dotlessProfile.weight)

        // Condition (d) keeps standalone ":" dots (gap 7 > 3.15) even when a neighbour box covers the upper dot.
        val colonW = 12; val colonH = 22
        val colonPx = IntArray(colonW * colonH) { bg }
        for (y in 2..4) for (x in 4..6) colonPx[y * colonW + x] = ink
        for (y in 12..14) for (x in 4..6) colonPx[y * colonW + x] = ink
        val colonBox = intArrayOf(0, 0, colonW, colonH)
        val colonNeighbour = ParityGates.Run("Above", "Above", 1, intArrayOf(0, 0, colonW, 6), 14.0, 400, ink)
        val colonRun = ParityGates.Run(":", ":", 1, colonBox, 14.0, 400, ink)
        val colonProfile = ParityGates.inkProfile(
            colonPx, colonW, colonH, colonBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(colonRun, listOf(colonRun, colonNeighbour)),
            minGapPx = minGap(colonRun),
        )!!
        assertEquals(2, colonProfile.top)
        assertEquals(13, colonProfile.height)

        // Condition (d) keeps a 14 px "j" dot (gap 5 > 3.15) covered by a neighbour box.
        val jW = 14; val jH = 24
        val jPx = IntArray(jW * jH) { bg }
        for (y in 1..2) for (x in 6..7) jPx[y * jW + x] = ink
        for (y in 8..21) for (x in 6..7) jPx[y * jW + x] = ink
        val jBox = intArrayOf(0, 0, jW, jH)
        val jNeighbour = ParityGates.Run("Above", "Above", 1, intArrayOf(0, 0, jW, 4), 14.0, 400, ink)
        val jRun = ParityGates.Run("j", "j", 1, jBox, 14.0, 400, ink)
        val jProfile = ParityGates.inkProfile(
            jPx, jW, jH, jBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(jRun, listOf(jRun, jNeighbour)),
            minGapPx = minGap(jRun),
        )!!
        assertEquals(1, jProfile.top)
        assertEquals(21, jProfile.height)

        // Condition (d) keeps Light 56 px "21.4°" split top fragments (gap 24 > 12.6) over its own digit columns.
        val degW = 120; val degH = 90
        val degPx = IntArray(degW * degH) { bg }
        for (y in 2..4) for (x in 15..25) degPx[y * degW + x] = ink // split top fragment
        for (y in 29..78) for (x in 12..108) {
            if (x in 12..24 || x in 96..108) degPx[y * degW + x] = ink
        }
        val degBox = intArrayOf(0, 0, degW, degH)
        val degNeighbour = ParityGates.Run("Header", "Header", 1, intArrayOf(0, 0, 60, 8), 14.0, 400, ink)
        val degRun = ParityGates.Run("21.4°", "21.4°", 1, degBox, 56.0, 300, ink)
        val degProfile = ParityGates.inkProfile(
            degPx, degW, degH, degBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(degRun, listOf(degRun, degNeighbour)),
            minGapPx = minGap(degRun),
        )!!
        assertEquals(2, degProfile.top)
        assertEquals(77, degProfile.height)

        // Condition (d) keeps "÷" dots (gap 3 > 2.7 at 12 px) and a 12 px underline (gap 3 > 2.7).
        val divW = 16; val divH = 18
        val divPx = IntArray(divW * divH) { bg }
        for (y in 1..2) for (x in 7..8) divPx[y * divW + x] = ink
        for (y in 6..7) for (x in 3..12) divPx[y * divW + x] = ink
        for (y in 11..12) for (x in 7..8) divPx[y * divW + x] = ink
        val divBox = intArrayOf(0, 0, divW, divH)
        val divNeighbourTop = ParityGates.Run("Top", "Top", 1, intArrayOf(0, 0, divW, 4), 12.0, 400, ink)
        val divNeighbourBot = ParityGates.Run("Bot", "Bot", 1, intArrayOf(0, 10, divW, 8), 12.0, 400, ink)
        val divRun = ParityGates.Run("÷", "÷", 1, divBox, 12.0, 300, ink)
        val divProfile = ParityGates.inkProfile(
            divPx, divW, divH, divBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(divRun, listOf(divRun, divNeighbourTop, divNeighbourBot)),
            minGapPx = minGap(divRun),
        )!!
        assertEquals(1, divProfile.top)
        assertEquals(12, divProfile.height)

        val ulW = 24; val ulH = 18
        val ulPx = IntArray(ulW * ulH) { bg }
        for (y in 2..10) for (x in 4..19) {
            if (x in 4..6 || x in 17..19) ulPx[y * ulW + x] = ink
        }
        for (y in 14..15) for (x in 4..19) ulPx[y * ulW + x] = ink // underline, gap=3 > 2.7
        val ulBox = intArrayOf(0, 0, ulW, ulH)
        val ulNeighbour = ParityGates.Run("Below", "Below", 1, intArrayOf(0, 13, ulW, 5), 12.0, 400, ink)
        val ulRun = ParityGates.Run("ab", "ab", 1, ulBox, 12.0, 400, ink)
        val ulProfile = ParityGates.inkProfile(
            ulPx, ulW, ulH, ulBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(ulRun, listOf(ulRun, ulNeighbour)),
            minGapPx = minGap(ulRun),
        )!!
        assertEquals(2, ulProfile.top)
        assertEquals(14, ulProfile.height)

        // Empty-outside keep path: when every component lies inside a neighbour box, nothing is dropped.
        val allInside = ParityGates.inkProfile(
            colonPx, colonW, colonH, colonBox, ink,
            otherBoxes = listOf(ParityGates.Neighbour(intArrayOf(0, 0, colonW, colonH), null)),
            minGapPx = minGap(colonRun),
        )!!
        assertEquals(2, allInside.top)
        assertEquals(13, allInside.height)

        // One-sided weighBox difference: a neighbour box covers the upper dot on only one side, yet (d) keeps both equal.
        val coveredSide = ParityGates.inkProfile(
            colonPx, colonW, colonH, colonBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(colonRun, listOf(colonRun, colonNeighbour)),
            minGapPx = minGap(colonRun),
        )!!
        val uncoveredSide = ParityGates.inkProfile(
            colonPx, colonW, colonH, colonBox, ink,
            otherBoxes = ParityGates.neighbourBoxes(colonRun, listOf(colonRun)),
            minGapPx = minGap(colonRun),
        )!!
        assertEquals(uncoveredSide.top, coveredSide.top)
        assertEquals(uncoveredSide.height, coveredSide.height)
        assertEquals(uncoveredSide.weight, coveredSide.weight, 1e-9)
    }

    @Test fun aMissingTotalOnTheLowerHalfOfATallPanelStillFails() {
        val web = org.json.JSONObject("""{"texts":[{"slot":0,"text":"Totals","visible":"Totals","box":{"y":1717}}]}""")
        val rows = DeviceTextRuns.read(web, 0, emptyList()) { intArrayOf(48, it.getInt("y"), 84, 28) }
        val missing = ParityGates.matchTexts(rows, emptyList()).single()
        assertTrue(missing.problems.single().startsWith("not in Vitro"))
        assertTrue(ParityGates.matchTexts(rows, rows).single().problems.isEmpty())
    }

    private fun run(visible: String, text: String = visible.removeSuffix("…"), lines: Int = 1) =
        ParityGates.Run(visible, text, lines, null, 14.0, 400)

    /**
     * A bidi control in one engine's text isn't drawn: HA's Hebrew number format puts an LRM before a negative number
     * ("\u200e-19.4 °C" in GeckoView's legend), and a page-direction mark can lead Vitro's. The device report pairs the
     * runs without them, as the host's does (#3220), and an extra Vitro run's character offsets stay its shown text's.
     */
    @Test
    fun aDirectionMarkIsntPartOfWhatsPaired() {
        val pair = ParityGates.matchTexts(listOf(run("\u200e-19.4 °C")), listOf(run("-19.4 °C"))).single()
        assertTrue(pair.problems.toString(), pair.vitro != null && pair.problems.isEmpty())
        val marked = ParityGates.matchTexts(listOf(run("Freezer")), listOf(run("\u200fFreezer"))).single()
        assertTrue(marked.problems.toString(), marked.vitro != null && marked.problems.isEmpty())
        // An Arabic letter mark, an embedding and an isolate too; a Hebrew name's letters are kept, and still compared.
        for (web in listOf("\u061CFreezer", "\u202BFreezer\u202C", "\u2067Freezer\u2069")) {
            val p = ParityGates.matchTexts(listOf(run(web)), listOf(run("Freezer"))).single()
            assertTrue("$web: ${p.problems}", p.vitro != null && p.problems.isEmpty())
        }
        val hebrew = ParityGates.matchTexts(listOf(run("\u2067מקרר\u2069")), listOf(run("מקרר"))).single()
        assertTrue(hebrew.problems.toString(), hebrew.vitro != null && hebrew.problems.isEmpty())
        val other = ParityGates.matchTexts(listOf(run("מקרר")), listOf(run("מקר")))
        assertTrue("a missing Hebrew letter is a difference: $other", other.any { it.problems.isNotEmpty() })
        // A zero-width space only marks where a line may end (Vitro's after a hyphen, #4091): it isn't drawn either.
        val hyphen = ParityGates.matchTexts(listOf(run("Semi-automatic")), listOf(run("Semi-\u200Bautomatic"))).single()
        assertTrue(hyphen.problems.isEmpty() && ParityGates.samePairedText(hyphen))
        // Only that character is left out: a letter missing beside it or one too many is found, and so is another invisible one.
        for (vitro in listOf("Semi-\u200Butomatic", "Semi-\u200Baautomatic", "Semi\u200Bautomatic", "Semi-\u2060automatic")) {
            val pairs = ParityGates.matchTexts(listOf(run("Semi-automatic")), listOf(run(vitro)))
            assertTrue("$vitro: $pairs", pairs.any { it.problems.isNotEmpty() })
        }
    }

    @Test
    fun aPairThatDiffersOnlyByADirectionMarkIsJudgedForWeightAndWidth() {
        // The device report weighs and measures only pairs with the same text: one with a direction mark on one side is
        // one, so a too-wide Hebrew legend value can still fail the width gate (#3222 review).
        val marked = ParityGates.matchTexts(listOf(run("\u200e-19.4 °C")), listOf(run("-19.4 °C"))).single()
        assertTrue(ParityGates.samePairedText(marked))
        val cut = ParityGates.matchTexts(listOf(run("10:20 AM…", "10:20 AM UTC")), listOf(run("10:20 A…", "10:20 AM UTC"))).single()
        assertTrue("a cut isn't the same text", !ParityGates.samePairedText(cut))
    }

    /**
     * The device run's `statistics-graph-bars-tapped-light` at 324 px: the page's value box and its legend both say "Living
     * room (mean)", and Vitro's box is drawn on its canvas, so its first text is the legend. Placed from the card's corner,
     * the legend is the legend's.
     */
    @Test
    fun aTextShownTwiceIsPairedFromTheCardsCorner() {
        fun at(text: String, y: Int) = ParityGates.Run(text, text, 1, intArrayOf(650, y, 156, 22), 12.0, 400)
        val box = at("Living room (mean)", 121); val legend = at("Living room (mean)", 386)
        val pairs = ParityGates.matchTexts(listOf(at("November 12, 2026", 94), box, legend), listOf(at("Living room (mean)", 386)),
            listOf("November 12, 2026 Living room (mean): 20.3 °C"), intArrayOf(600, 24, 486, 400), intArrayOf(600, 24, 486, 400))
        assertEquals(emptyList<String>(), pairs.flatMap { it.problems })
        assertEquals("the legend's", 386, pairs.single { it.web === legend }.vitro?.box?.get(1))
        assertEquals("the box's is only described", null, pairs.single { it.web === box }.vitro?.box)
    }

    /** A description stands for a web text as a whole word only, and each copy in it for one (#4409). */
    @Test
    fun aDescriptionStandsForWholeWordsOnce() {
        fun problems(said: String, vararg web: String) = ParityGates.matchTexts(web.map { run(it) }, emptyList(), listOf(said)).flatMap { it.problems }
        assertEquals(emptyList<String>(), problems("Heating, 21 °C", "Heating", "21", "°C"))
        assertTrue(problems("Heating, 21 °C", "1").single().startsWith("not in Vitro"))
        assertTrue(problems("Heating, 21 °C", "Heat").single().startsWith("not in Vitro"))
        assertTrue(problems("Heating, 21 °C", "21", "21").single().startsWith("not in Vitro"))
    }

    /** A number doesn't end at its separator, and a letter of any script is part of a word (#4409). */
    @Test
    fun aPartOfANumberOrAWordIsntAWord() {
        fun missing(longer: String, web: String) = listOf(ParityGates.matchTexts(listOf(run(web)), listOf(run(longer))), ParityGates.matchTexts(listOf(run(web)), emptyList(), listOf(longer)))
            .map { pairs -> pairs.first().problems.isNotEmpty() }.distinct().single()
        for ((longer, web) in listOf("21.5 °C" to "21", "21,5 °C" to "5", "1,016 hPa" to "016", "客厅灯" to "灯", "Türöffner" to "ffner", "מקררים" to "מקרר", "light.desk_lamp" to "lamp"))
            assertTrue("$web in $longer", missing(longer, web))
        for ((longer, web) in listOf("21.5 °C" to "21.5", "Heating, 21" to "21", "It's 21." to "21", "客厅 灯" to "灯", "פתוח · 75%" to "פתוח", "Tür: offen" to "Tür", "21°C" to "21", "21°C" to "°"))
            assertTrue("$web in $longer", !missing(longer, web))
    }

    @Test
    fun visibleTextMustMatchExactly() {
        val same = ParityGates.matchTexts(listOf(run("Desk Lamp")), listOf(run("Desk Lamp")))
        assertTrue(same.single().problems.isEmpty())
        // HA's node inside one Vitro view: found, and what's left of the view ("On") is text the web doesn't show.
        val merged = ParityGates.matchTexts(listOf(run("35 minutes ago")), listOf(run("On · 35 minutes ago")))
        assertTrue(merged.first().problems.isEmpty())
        assertTrue(merged.last().problems.single().startsWith(ParityGates.EXTRA))
        // The ellipsis elsewhere, past the slack ([cutsWithinTwoCharactersPass] has the edges).
        val cut = ParityGates.matchTexts(listOf(run("10:20 AM…", "10:20 AM UTC")), listOf(run("10:20 …", "10:20 AM UTC"))).single()
        assertTrue(cut.problems.single(), cut.problems.single().startsWith("cut differently"))
        // Two short cuts of one text pair on their start (Vitro's run holds only what it shows): "In…" and "I…" of
        // "Inside", a 150 px glance card. A short start against a whole text isn't enough to call it the same text.
        val short = ParityGates.matchTexts(listOf(run("In…", "Inside")), listOf(run("I…", "I…"))).single()
        assertTrue(short.problems.toString(), short.vitro != null && short.problems.isEmpty())
        assertTrue(ParityGates.matchTexts(listOf(run("In…", "Inside")), listOf(run("Ink"))).first().problems.single().startsWith("not in Vitro"))
        // Nor a cut whose start the web's full text rules out, and the closest of two cuts is the pair.
        assertTrue(ParityGates.matchTexts(listOf(run("In…", "Inside")), listOf(run("Ink…", "Ink…"))).first().problems.single().startsWith("not in Vitro"))
        val closest = ParityGates.matchTexts(listOf(run("Kitch…", "Kitchen")), listOf(run("K…", "K…"), run("Kitc…", "Kitc…"))).first()
        assertTrue(closest.problems.toString(), closest.problems.isEmpty() && closest.vitro?.visible == "Kitc…")
        // Another line count.
        val lines = ParityGates.matchTexts(listOf(run("Living room", lines = 1)), listOf(run("Living room", lines = 2))).single()
        assertTrue(lines.problems.single().contains("line"))
        assertTrue(ParityGates.matchTexts(listOf(run("Kitchen")), listOf(run("Hall"))).first().problems.single().startsWith("not in Vitro"))
        // HA's "21" and "°" as two nodes, Vitro's "21°C" as one run; a dial's value only in its description.
        assertTrue(ParityGates.matchTexts(listOf(run("21"), run("°")), listOf(run("21°C"))).all { it.problems.isEmpty() })
        assertTrue(ParityGates.matchTexts(listOf(run("Heating")), emptyList(), listOf("Thermostat, Heating, 21 °C")).single().problems.isEmpty())
        // One Vitro run never stands for two identical web runs, and what no web run claims is extra.
        val twice = ParityGates.matchTexts(listOf(run("Desk Lamp"), run("Desk Lamp")), listOf(run("Desk Lamp")))
        assertTrue(twice[0].problems.isEmpty())
        assertTrue(twice[1].problems.single().startsWith("not in Vitro"))
        val extra = ParityGates.matchTexts(listOf(run("Kitchen")), listOf(run("Kitchen"), run("On · 35 minutes ago")))
        assertTrue(extra.any { it.problems.singleOrNull()?.startsWith(ParityGates.EXTRA) == true })
        // Split nodes still match one merged run, each in its own place.
        assertTrue(ParityGates.matchTexts(listOf(run("On"), run("35 minutes ago")), listOf(run("On · 35 minutes ago"))).all { it.problems.isEmpty() })
    }

    @Test
    fun exactMatchPrefersMatchingPositionAndSizeWhenSameWordAppearsTwice() {
        // HA renders a climate tile's secondary "Heat · 20.5 °C" as separate text nodes (12px "Heat" at y=61),
        // while a climate-hvac-modes dropdown also renders standalone 14px "Heat" at y=103. Vitro draws the
        // secondary line in one view ("Heat · 20.5 °C") and the dropdown as standalone 14px "Heat".
        val webSecondary = ParityGates.Run("Heat", "Heat", 1, intArrayOf(86, 61, 27, 15), 12.0, 400)
        val webDropdown = ParityGates.Run("Heat", "Heat", 1, intArrayOf(82, 103, 31, 17), 14.0, 400)
        val vitroSecondary = ParityGates.Run("Heat · 20.5 °C", "Heat · 20.5 °C", 1, intArrayOf(86, 61, 80, 15), 12.0, 400)
        val vitroDropdown = ParityGates.Run("Heat", "Heat", 1, intArrayOf(82, 103, 31, 17), 14.0, 400)
        val pairs = ParityGates.matchTexts(listOf(webSecondary, webDropdown), listOf(vitroSecondary, vitroDropdown))
        assertEquals(vitroSecondary, pairs[0].vitro)
        assertEquals(vitroDropdown, pairs[1].vitro)

        // Position stays primary even if Vitro's dropdown had the wrong font size, so a real size bug is caught.
        val wrongSizeDropdown = vitroDropdown.copy(size = 12.0)
        val wrongSizePairs = ParityGates.matchTexts(listOf(webSecondary, webDropdown), listOf(vitroSecondary, wrongSizeDropdown))
        assertEquals(vitroSecondary, wrongSizePairs[0].vitro)
        assertEquals(wrongSizeDropdown, wrongSizePairs[1].vitro)

        // Different full-page y offsets between web and Vitro (e.g. an earlier card differed in height) still pair accurately.
        val shiftedVitro = listOf(
            vitroSecondary.copy(box = intArrayOf(86, 561, 80, 15)),
            vitroDropdown.copy(box = intArrayOf(82, 603, 31, 17)),
        )
        val shiftedPairs = ParityGates.matchTexts(listOf(webSecondary, webDropdown), shiftedVitro)
        assertEquals(shiftedVitro[0], shiftedPairs[0].vitro)
        assertEquals(shiftedVitro[1], shiftedPairs[1].vitro)
    }

    @Test
    fun cutsWithinTwoCharactersPass() {
        fun problems(web: ParityGates.Run, vitro: ParityGates.Run) = ParityGates.matchTexts(listOf(web), listOf(vitro)).flatMap { it.problems }
        val name = "Living Room Lamp"
        // Both cut, one text: the kept stems may be CUT_SLACK_CHARS apart, either way round.
        assertTrue(problems(run("Living…", name), run("Living…", name)).isEmpty())
        assertTrue(problems(run("Living…", name), run("Livin…", name)).isEmpty())
        assertTrue(problems(run("Living…", name), run("Livi…", name)).isEmpty())
        assertTrue(problems(run("Livi…", name), run("Living…", name)).isEmpty())
        // Three apart is a different cut.
        val three = problems(run("Living…", name), run("Liv…", name))
        assertTrue(three.toString(), three.single().startsWith("cut differently"))
        assertTrue(problems(run("Liv…", name), run("Living…", name)).single().startsWith("cut differently"))
        // A blank counts as a character: "Living R…" keeps two more than "Living…".
        assertTrue(problems(run("Living R…", name), run("Living…", name)).isEmpty())
        // Two lines each: a wrapped text's last line is still cut at Gecko's own point (GeckoWrap), so no slack.
        assertTrue(problems(run("Living…", name, lines = 2), run("Livin…", name, lines = 2)).single().startsWith("cut differently"))
        // Two characters apart, but on another line count: a problem.
        assertTrue(problems(run("Living…", name, lines = 1), run("Livin…", name, lines = 2)).single().startsWith("cut differently"))
        // Two characters apart, but not the same characters: another text.
        assertTrue(problems(run("Living…", name), run("Lovin…", name)).isNotEmpty())
    }

    @Test
    fun oneSideCutPassesOnlyWhenTheOtherBarelyFits() {
        fun problems(web: ParityGates.Run, vitro: ParityGates.Run) = ParityGates.matchTexts(listOf(web), listOf(vitro)).flatMap { it.problems }
        // The web cuts "Router" to "Route…" in its 75.5 px; Vitro shows it whole: one character more than the stem.
        assertTrue(problems(at("Route…", 0, 72, text = "Router"), at("Router", 0, 74)).isEmpty())
        // Either way round.
        assertTrue(problems(at("Router", 0, 74), at("Route…", 0, 72)).isEmpty())
        // Two characters past the stem but no wider than the cut box and a glyph: "Wifi" against "Wi…" (narrow "i"s).
        assertTrue(problems(at("Wi…", 0, 30, text = "Wifi"), at("Wifi", 0, 34)).isEmpty())
        // Two characters past the stem and wider by more than a glyph: the whole text clearly fits one box and not the
        // other, or runs out of its box instead of being cut.
        val clear = problems(at("Route…", 0, 72), at("Router 2", 0, 100))
        assertTrue(clear.toString(), clear.single().startsWith("cut differently"))
        assertTrue(problems(at("Living…", 0, 60), at("Living Room Lamp", 0, 150)).single().startsWith("cut differently"))
        // Without boxes only the character rule applies.
        assertTrue(problems(run("Wi…", "Wifi"), run("Wifi")).single().startsWith("cut differently"))
        // Another line count still differs.
        assertTrue(problems(at("Route…", 0, 72), at("Router", 0, 74, lines = 2)).single().startsWith("cut differently"))
        // The whole side must start with what the cut side keeps.
        assertTrue(problems(at("Route…", 0, 72), at("Rooter", 0, 74)).isNotEmpty())
        // Whole means all of its text. Vitro lost its ellipsis and is clipped bare, in a box no wider than the web's:
        // not a cut within the slack (review of #1462).
        val bare = problems(at("Living…", 0, 60, text = "Living Room Lamp"), at("Living Room L", 0, 60, text = "Living Room Lamp"))
        assertTrue(bare.toString(), bare.isNotEmpty())
        // A one-line view without its ellipsis shows only its first wrapped line: not whole either.
        assertTrue(problems(at("Living…", 0, 60, text = "Living Room Lamp"), at("Living Room", 0, 60, text = "Living Room Lamp")).isNotEmpty())
        // Vitro whole, but the web cut a longer text than Vitro shows: Vitro left something out.
        assertTrue(problems(at("Route…", 0, 72, text = "Router 2"), at("Router", 0, 74)).isNotEmpty())
    }

    @Test
    fun exactTextsAndOtherCharactersStayExact() {
        fun problems(web: ParityGates.Run, vitro: ParityGates.Run) = ParityGates.matchTexts(listOf(web), listOf(vitro)).flatMap { it.problems }
        // Neither side cut: the same text exactly, or another one.
        assertTrue(problems(run("Kitchen"), run("Kitchen")).isEmpty())
        assertTrue(problems(run("On", "On"), run("Off", "On")).single().startsWith("shows other characters"))
        // Neither side cut, another line count: still the line problem.
        assertTrue(problems(run("Kitchen", lines = 1), run("Kitchen", lines = 2)).single().contains("line"))
    }

    /** A web run on one line, in screen px (the device run's: run 46671479930, `w150/s-alert-base`, at 1.5x). */
    private fun at(visible: String, x: Int, w: Int, y: Int = 803, h: Int = 22, lines: Int = 1, text: String = visible.removeSuffix("…")) =
        ParityGates.Run(visible, text, lines, intArrayOf(x, y, w, h), 12.0, 400)

    @Test
    fun aLineOneEllipsisCutsAcrossHasNodesMatchesVitrosOneRun() {
        // HA's alert card at 150 px: "Open ·", ha-relative-time and its area in one nowrap span, cut once at its end.
        val web = listOf(at("Back Door", 1434, 98, y = 774, h = 26), at("Open", 1434, 44), at("·", 1483, 5), at("5 min.…", 1493, 65))
        val vitro = listOf(at("Back Door", 1434, 99, y = 775, h = 24), at("Open · 5 min.…", 1434, 126, y = 804, h = 21))
        val pairs = ParityGates.matchTexts(web, vitro)
        assertTrue(pairs.toString(), pairs.all { it.problems.isEmpty() })
        assertEquals(4, pairs.size)
        assertEquals(listOf("Open · 5 min.…"), pairs.drop(1).map { it.vitro?.visible }.distinct())
        // The cut elsewhere still differs, and so does a part the web shows on another line.
        val elsewhere = ParityGates.matchTexts(web, listOf(vitro[0], at("Open · 5 mi…", 1434, 120, y = 804, h = 21)))
        assertTrue(elsewhere.toString(), elsewhere.any { p -> p.problems.any { it.startsWith("cut differently") || it.startsWith("not in Vitro") } })
        val twoLines = listOf(web[0], at("Open", 1434, 44), at("·", 1483, 5), at("5 min.…", 1434, 65, y = 840))
        assertTrue(ParityGates.matchTexts(twoLines, vitro).any { it.problems.isNotEmpty() })
        // No gap between two nodes is no space: "21" and "°…" are "21°…", not "21 °…".
        val glued = listOf(at("21", 0, 20), at("°…", 20, 14))
        assertTrue(ParityGates.matchTexts(glued, listOf(at("21°…", 0, 34))).all { it.problems.isEmpty() })
        assertTrue(ParityGates.matchTexts(glued, listOf(at("21 °…", 0, 38))).any { it.problems.isNotEmpty() })
        // A Vitro run on more lines, or one without an ellipsis, isn't this: the other checks judge it as before.
        assertTrue(ParityGates.matchTexts(web, listOf(vitro[0], vitro[1].copy(lines = 2))).any { it.problems.isNotEmpty() })
    }

    @Test
    fun aLineWhoseLastNodeShowsOnlyTheEllipsisMatchesVitrosOneRun() {
        // HA's alert card at 150 px, unavailable: "Unavailable", " · " and ha-relative-time's "1 min. ago" in one cut
        // span, where not one character of the time fits before the "…": GeckoView draws "Unavailable · …", and the
        // probe reads the time's node as the "…" alone, after the kept space (run 46832386994,
        // `w150/t-alert-available-to-unavailable`'s web dump: 781.67, 850.93 and 857.85 CSS px at 1.5x).
        val web = listOf(at("Unavailable", 1172, 99), at("·", 1276, 5), at("…", 1287, 12))
        assertTrue(ParityGates.matchTexts(web, listOf(at("Unavailable · …", 1173, 126))).all { it.problems.isEmpty() })
        // Vitro without the space Gecko keeps is still a different cut.
        assertTrue(ParityGates.matchTexts(web, listOf(at("Unavailable ·…", 1173, 122))).any { it.problems.isNotEmpty() })
    }

    @Test
    fun linesOneViewCutsOnTheirOwnPairLineByLine() {
        // `markdown-cardmod-ellipsis` (nowrap + text-overflow: ellipsis, "Now playing: Short<br>Up next: …"), device run
        // 47568096095: GeckoView's probe reads the two text nodes as two runs on two lines, Vitro's dump the one view
        // as one run of two lines. At 150 px both cut the second line at "long", at 324 px a character apart.
        val short = "Now playing: Short"
        val song = "Up next: A very long song title from an even longer album name, live"
        val w150 = listOf(at(short, 208, 117, y = 4467, h = 17, text = short), at("Up next: A very long …", 208, 135, y = 4490, h = 17, text = song))
        val v150 = listOf(at("$short Up next: A very long…", 312, 198, y = 6702, h = 60, lines = 2))
        val pairs = ParityGates.matchTexts(w150, v150)
        assertTrue(pairs.toString(), pairs.all { it.problems.isEmpty() })
        assertEquals(2, pairs.size)
        assertTrue(pairs.all { it.vitro === v150[0] })
        val w324 = listOf(at(short, 730, 117, y = 1191, h = 17, text = short), at("Up next: A very long song title from an even longe…", 730, 315, y = 1214, h = 17, text = song))
        val v324 = listOf(at("$short Up next: A very long song title from an even long…", 1095, 463, y = 1786, h = 60, lines = 2))
        assertTrue(ParityGates.matchTexts(w324, v324).all { it.problems.isEmpty() })

        // A real cut difference still fails: Vitro keeps four characters fewer than the web on the second line.
        val fewer = ParityGates.matchTexts(w324, listOf(at("$short Up next: A very long song title from an even…", 1095, 430, y = 1786, h = 60, lines = 2)))
        assertTrue(fewer.toString(), fewer.flatMap { it.problems }.single().startsWith("cut differently"))
        // So does a whole first line that Vitro cuts, and a line Vitro leaves out (one line fewer).
        val firstCut = ParityGates.matchTexts(w150, listOf(at("Now playing: Sh… Up next: A very long…", 312, 198, y = 6702, h = 60, lines = 2)))
        assertTrue(firstCut.toString(), firstCut.any { p -> p.problems.any { it.startsWith("cut differently") } })
        val oneLine = ParityGates.matchTexts(w150, listOf(at("$short Up next: A very long…", 312, 198, y = 6702, h = 30, lines = 1)))
        assertTrue(oneLine.toString(), oneLine.any { it.problems.isNotEmpty() })
        // Lines side by side on one line aren't lines of a block: left to the other checks.
        val sideBySide = listOf(at(short, 208, 117, y = 4467, h = 17, text = short), at("Up next: A very long …", 330, 135, y = 4467, h = 17, text = song))
        assertTrue(ParityGates.matchTexts(sideBySide, v150).any { it.problems.isNotEmpty() })
    }

    @Test
    fun exactMatchesAreReservedBeforePartialOnes() {
        // "Light" comes first and sits inside "Hall Light": the exact pair is "Hall Light"'s, and "Light" has no run left.
        val pairs = ParityGates.matchTexts(listOf(run("Light"), run("Hall Light")), listOf(run("Hall Light")))
        assertEquals(2, pairs.size)
        assertEquals("not in Vitro: “Light”", pairs[0].problems.single())
        assertTrue(pairs[1].problems.toString(), pairs[1].problems.isEmpty())
        assertEquals("Hall Light", pairs[1].vitro?.visible)
        // In the other order nothing changes, and a partial match still takes what no exact match wants.
        val other = ParityGates.matchTexts(listOf(run("Hall Light"), run("Light")), listOf(run("Hall Light"), run("Light · On")))
        assertTrue(other.toString(), other.all { it.problems.isEmpty() || it.problems.single().startsWith(ParityGates.EXTRA) })
        assertEquals("Light · On", other[1].vitro?.visible)
        assertEquals(ParityGates.EXTRA + "“· On”", other.last().problems.single())
    }

    @Test
    fun anExtraRunKeepsItsMatchedPartMasked() {
        // Web "35 minutes ago" inside Vitro's "On · 35 minutes ago" (19 characters, 190 px: 10 px each).
        val v = ParityGates.Run("On · 35 minutes ago", "On · 35 minutes ago", 1, intArrayOf(100, 40, 190, 20), 14.0, 400)
        val extra = ParityGates.matchTexts(listOf(run("35 minutes ago")), listOf(v)).single { it.problems.singleOrNull()?.startsWith(ParityGates.EXTRA) == true }
        assertEquals(listOf(0..1, 3..3), extra.extra)
        val boxes = ParityGates.matchedBoxes(v, extra.extra)
        // The matched characters 5..18, half a character wider on the left (the box's right edge stops it there).
        assertEquals(1, boxes.size)
        assertEquals(listOf(145, 40, 145, 20), boxes.single().toList())
        // A run with nothing extra keeps its whole box; one with nothing matched has none.
        assertEquals(listOf(100, 40, 190, 20), ParityGates.matchedBoxes(v, emptyList()).single().toList())
        val none = ParityGates.matchTexts(listOf(run("Kitchen")), listOf(v)).single { it.problems.singleOrNull()?.startsWith(ParityGates.EXTRA) == true }
        assertEquals(emptyList<IntArray>(), ParityGates.matchedBoxes(v, none.extra))
        // Extra text between two matched parts: two parts. On more lines the whole box stays masked.
        val mid = ParityGates.Run("Desk Lamp on Kitchen", "Desk Lamp on Kitchen", 1, intArrayOf(0, 0, 200, 20), 14.0, 400)
        val midExtra = ParityGates.matchTexts(listOf(run("Desk Lamp"), run("Kitchen")), listOf(mid)).last().extra
        assertEquals(listOf(10..11), midExtra)
        assertEquals(listOf(listOf(0, 0, 95, 20), listOf(125, 0, 75, 20)), ParityGates.matchedBoxes(mid, midExtra).map { it.toList() })
        assertEquals(listOf(listOf(0, 0, 200, 20)), ParityGates.matchedBoxes(mid.copy(lines = 2), midExtra).map { it.toList() })
    }

    @Test
    fun shapeSeesAMovedStroke() {
        val a = bars(64, 64, 20, 24, 8, 56)
        assertEquals(1.0, ParityGates.worstSsim(a, a.copyOf(), 64, 64, 2f).ssim, 1e-6)
        // A bar 12 px (6 CSS px) away: beyond the 2 CSS px shift.
        assertTrue(ParityGates.worstSsim(a, bars(64, 64, 32, 36, 8, 56), 64, 64, 2f).ssim < ParityGates.MIN_SSIM)
        // 1 CSS px away: within it.
        assertTrue(ParityGates.worstSsim(a, bars(64, 64, 22, 26, 8, 56), 64, 64, 2f).ssim > 0.95)
    }

    /** Paints a solid [color] rectangle [x, y, w, h] onto [px] ([imgW] x [imgH]). */
    private fun paintRect(px: IntArray, imgW: Int, imgH: Int, x: Int, y: Int, w: Int, h: Int, color: Int) {
        for (yy in y.coerceAtLeast(0) until (y + h).coerceAtMost(imgH)) {
            for (xx in x.coerceAtLeast(0) until (x + w).coerceAtMost(imgW)) px[yy * imgW + xx] = color
        }
    }

    @Test
    fun chromeRegionsCatchThreePixelSheetShiftAndWrongHandleColor() {
        // 360 x 240 device px canvas at density 1.5: distinct slot origins on web vs Vitro exercise slot subtraction.
        val w = 360; val h = 240; val d = 1.5f
        val sheet = rgb(0x1c, 0x1c, 0x1c)
        val haHandle = rgb(0x3a, 0x3a, 0x3a)
        val wrongHandle = rgb(0x6e, 0x6e, 0x6e)
        val webPx = IntArray(w * h) { sheet }
        val vitroOk = IntArray(w * h) { sheet }
        val vitroWrongColor = IntArray(w * h) { sheet }
        val webSlot = intArrayOf(12, 24, 300, 150)
        val vitroSlot = intArrayOf(36, 54, 300, 150)
        val dxSlot = vitroSlot[0] - webSlot[0]
        val dySlot = vitroSlot[1] - webSlot[1]
        fun shift(r: ParityGates.ChromeRegion, dx: Int, dy: Int) =
            ParityGates.ChromeRegion(r.name, intArrayOf(r.box[0] + dx, r.box[1] + dy, r.box[2], r.box[3]), r.checkColor)

        paintRect(webPx, w, h, webSlot[0] + 120, webSlot[1] + 9, 60, 6, haHandle)
        paintRect(vitroOk, w, h, vitroSlot[0] + 120, vitroSlot[1] + 9, 60, 6, haHandle)
        paintRect(vitroWrongColor, w, h, vitroSlot[0] + 120, vitroSlot[1] + 9, 60, 6, wrongHandle)

        val webRegs = listOf(
            ParityGates.ChromeRegion("handle", intArrayOf(webSlot[0] + 120, webSlot[1] + 9, 60, 6), checkColor = true),
            ParityGates.ChromeRegion("search", intArrayOf(webSlot[0] + 24, webSlot[1] + 24, 252, 60), checkColor = false),
            ParityGates.ChromeRegion("area-row-icon", intArrayOf(webSlot[0] + 24, webSlot[1] + 100, 36, 36), checkColor = false),
        )
        val vitroRegsOk = webRegs.map { shift(it, dxSlot, dySlot) }
        // Identical slot-relative regions pass both position and colour gates despite distinct slot origins.
        val ok = ParityGates.compareChromeRegions(webRegs, vitroRegsOk, webSlot, vitroSlot, webPx, w, h, vitroOk, w, h, d)
        assertEquals(0.0, ok.maxPos, 1e-6)
        assertEquals(0.0, ok.maxColor, 1e-6)
        assertTrue(ok.missing.isEmpty())

        // Seeded regression 1: picker sheet shifted down by +5 device px (+3.33 CSS px) relative to slot.
        val shiftedRegs = vitroRegsOk.map { shift(it, 0, 5) }
        val shifted = ParityGates.compareChromeRegions(webRegs, shiftedRegs, webSlot, vitroSlot, webPx, w, h, vitroOk, w, h, d)
        assertTrue("3 px shift caught: ${shifted.maxPos}", shifted.maxPos > ParityGates.MAX_CHROME_POS * 1.3)

        // Seeded regression 2: #2118 handle colour (#3a3a3a vs #6e6e6e), measured directly on the 4 px handle interior.
        val recolored = ParityGates.compareChromeRegions(webRegs, vitroRegsOk, webSlot, vitroSlot, webPx, w, h, vitroWrongColor, w, h, d)
        assertEquals("handle", recolored.colorName)
        assertTrue("handle colour Δ=${recolored.maxColor} caught past 1.3x clear margin", recolored.maxColor > ParityGates.MAX_CHROME_COLOR * 1.3)

        // #2118 narrower handle (32 vs 40 CSS px -> 48 vs 60 device px) and indented area row (+28 CSS px).
        val indented = listOf(
            ParityGates.ChromeRegion("handle", intArrayOf(vitroSlot[0] + 126, vitroSlot[1] + 9, 48, 6), checkColor = true),
            ParityGates.ChromeRegion("search", intArrayOf(vitroSlot[0] + 24, vitroSlot[1] + 24, 252, 60), checkColor = false),
            ParityGates.ChromeRegion("area-row-icon", intArrayOf(vitroSlot[0] + 66, vitroSlot[1] + 100, 36, 36), checkColor = false),
        )
        val indentRes = ParityGates.compareChromeRegions(webRegs, indented, webSlot, vitroSlot, webPx, w, h, vitroOk, w, h, d)
        assertEquals("area-row-icon", indentRes.posName)
        assertEquals(28.0, indentRes.maxPos, 0.1)

        // Missing region on one side is reported explicitly.
        val missing = ParityGates.compareChromeRegions(webRegs, vitroRegsOk.drop(1), webSlot, vitroSlot, webPx, w, h, vitroOk, w, h, d)
        assertEquals(listOf("handle missing in Vitro"), missing.missing)
    }

    @Test
    fun moreInfoSheetDisplacedOnScreenIsCaughtEvenWhenSlotMovesWithIt() {
        val w = 300; val h = 400; val d = 1.5f
        val px = IntArray(w * h) { 0xff1c1c1c.toInt() }
        val webSlot = intArrayOf(0, 60, 300, 340)
        // Displace the entire More Info sheet + its slot down by 6 device px (4.0 CSS px): every slot-relative offset is 0.
        val vitroSlot = intArrayOf(0, 66, 300, 340)
        // Real More Info dumps only emit child regions (handle, header); the slot itself is the sheet surface.
        val webRegs = listOf(
            ParityGates.ChromeRegion("handle", intArrayOf(120, 69, 60, 6), checkColor = false),
            ParityGates.ChromeRegion("header", intArrayOf(0, 60, 300, 102), checkColor = false),
        )
        val vitroRegs = listOf(
            ParityGates.ChromeRegion("handle", intArrayOf(120, 75, 60, 6), checkColor = false),
            ParityGates.ChromeRegion("header", intArrayOf(0, 66, 300, 102), checkColor = false),
        )
        val res = ParityGates.compareChromeRegions(webRegs, vitroRegs, webSlot, vitroSlot, px, w, h, px, w, h, d, checkSlotOrigin = true)
        assertEquals("sheet", res.posName)
        assertEquals(4.0, res.maxPos, 0.01)
        assertTrue("4 CSS px whole-sheet displacement caught past 1.3x clear margin", res.maxPos > ParityGates.MAX_CHROME_POS * 1.3)
    }

    @Test
    fun viewportSizeUsesGeckosAppUnitsAtTheRequestedZoom() {
        // The same wide screen at different zooms. 420 dpi gives 23 app units per device px (#5035).
        fun check(zoom: Double, dpr: Double, width: Int, height: Int) {
            val batch = org.json.JSONObject().put("viewport", "wide").put("zoom", zoom)
                .put("canvas", org.json.JSONObject().put("width", 1620 / zoom).put("height", 1080 / zoom).put("density", zoom))
            val web = org.json.JSONObject().put("dump", org.json.JSONObject()
                .put("dpr", dpr).put("innerWidth", width).put("innerHeight", height))
            assertNull("zoom $zoom", DeviceParityReportTest.viewportSizeError(batch, web, org.json.JSONObject(), 1620, 1080, 1620, 1080))
        }
        check(1.0, 1.0, 1620, 1080)
        check(1.318, 60.0 / 45, 1215, 810) // 211 dpi before Gecko rounds to app units
        check(1.33, 60.0 / 45, 1215, 810)
        check(1.5, 1.5, 1080, 720)
        check(2.0, 2.0, 810, 540)
        check(2.625, 60.0 / 23, 621, 414)
    }

    @Test
    fun aSnappedViewportStillChecksTheZoomBothAxesAndBothPictures() {
        val batch = org.json.JSONObject().put("viewport", "wide").put("zoom", 2.625)
            .put("canvas", org.json.JSONObject().put("width", 1620 / 2.625).put("height", 1080 / 2.625).put("density", 2.625))
        fun error(w: Int = 621, h: Int = 414, dpr: Double = 60.0 / 23, webW: Int = 1620, vitH: Int = 1080): String {
            val web = org.json.JSONObject().put("dump", org.json.JSONObject()
                .put("dpr", dpr).put("innerWidth", w).put("innerHeight", h))
            return DeviceParityReportTest.viewportSizeError(batch, web, org.json.JSONObject(), webW, 1080, 1620, vitH).orEmpty()
        }
        assertTrue("the unsnapped size is wrong", "617x411" in error(w = 617, h = 411))
        assertTrue("width alone", "618x414" in error(w = 618))
        assertTrue("height alone", "621x417" in error(h = 417))
        assertTrue("wrong zoom even at the right size", "dpr" in error(dpr = 2.5))
        assertTrue("a self-consistent wrong zoom", "dpr" in error(w = 648, h = 432, dpr = 2.5))
        assertTrue("web PNG", "web capture" in error(webW = 1617))
        assertTrue("Vitro PNG", "Vitro capture" in error(vitH = 1083))
    }

    @Test
    fun viewportSizeErrorCatchesDroppedWmSize() {
        val batch = org.json.JSONObject()
            .put("viewport", "narrow")
            .put("canvas", org.json.JSONObject().put("width", 720).put("height", 1280).put("density", 1.5))
        // Matching narrow capture (720x1280 CSS -> 1080x1920 device px) passes.
        val webOk = org.json.JSONObject()
            .put("screen", org.json.JSONObject().put("w", 1080).put("h", 1920))
            .put("dump", org.json.JSONObject().put("innerWidth", 720).put("innerHeight", 1280))
        val vitOk = org.json.JSONObject()
            .put("screen", org.json.JSONObject().put("w", 1080).put("h", 1920))
        assertEquals(null, DeviceParityReportTest.viewportSizeError(batch, webOk, vitOk, 1080, 1920, 1080, 1920))

        // Dropped wm size: narrow More Info drawn at default 1080x5400 (1620x8100 px) must fail, never pass silently.
        val webWrong = org.json.JSONObject()
            .put("screen", org.json.JSONObject().put("w", 1620).put("h", 8100))
            .put("dump", org.json.JSONObject().put("innerWidth", 1080).put("innerHeight", 5400))
        val vitWrong = org.json.JSONObject()
            .put("screen", org.json.JSONObject().put("w", 1620).put("h", 8100))
        val err = DeviceParityReportTest.viewportSizeError(batch, webWrong, vitWrong, 1620, 8100, 1620, 8100)
        assertTrue("dropped wm size must produce an error: $err", err != null && err.contains("1080x5400") && err.contains("720x1280"))

        // Explicit viewportError from DeviceParityRun timeout is also surfaced directly.
        val vitTimeout = org.json.JSONObject().put("viewportError", "viewport stayed 1620x8100 instead of 1080x1920 after 5 s")
        val errTimeout = DeviceParityReportTest.viewportSizeError(batch, webOk, vitTimeout, 1080, 1920, 1620, 8100)
        assertTrue("timeout error surfaced: $errTimeout", errTimeout != null && errTimeout.contains("viewport stayed 1620x8100"))
    }

    @Test
    fun worseCombinesChromeMetricsAcrossMultipleSlots() {
        val slot0 = DeviceParityReportTest.Gates(
            pixel = 0.01, ink = 0.02, region = 0.01, ssim = 0.90,
            weight = 0.01, weightText = "A", width = 0.0, widthText = "A",
            textProblems = emptyList(), size = 0.5,
            chromePos = 1.0, chromePosName = "handle",
            chromeColor = 0.09, chromeColorName = "handle",
            chromeMissing = listOf("header missing in Vitro"),
        )
        val slot1 = DeviceParityReportTest.Gates(
            pixel = 0.02, ink = 0.05, region = 0.02, ssim = 0.75,
            weight = -0.04, weightText = "B", width = 0.01, widthText = "B",
            textProblems = emptyList(), size = 1.0,
            chromePos = 3.5, chromePosName = "sheet",
            chromeColor = 0.02, chromeColorName = "handle",
            chromeMissing = listOf("footer missing on web"),
        )
        val merged = DeviceParityReportTest.worse(slot0, slot1)
        assertEquals(3.5, merged.chromePos!!, 1e-6)
        assertEquals("sheet", merged.chromePosName)
        assertEquals(0.09, merged.chromeColor!!, 1e-6)
        assertEquals("handle", merged.chromeColorName)
        assertEquals(listOf("header missing in Vitro", "footer missing on web"), merged.chromeMissing)
        assertEquals(0.75, merged.ssim, 1e-6)
        assertEquals(0.05, merged.ink, 1e-6)
    }

    @Test
    fun viewHeaderRegionCatchesShiftRecolorAndMissing() {
        // #2259: view-header is emitted both as slot 0 and as a named ChromeRegion(color = true). Even when slot 0
        // shifts together with the view-header region (so slot-relative dx/dy cancel to 0), screenPos must catch the
        // shift, color check must catch a recolored header card, and missing must fail when one side omits it.
        val w = 360; val h = 240; val d = 1.5f
        val bg = rgb(0x11, 0x11, 0x11)
        val headerBg = rgb(0x1c, 0x1c, 0x1c)
        val wrongBg = rgb(0x3a, 0x20, 0x55)
        val webPx = IntArray(w * h) { bg }
        val vitroOk = IntArray(w * h) { bg }
        val vitroShifted = IntArray(w * h) { bg }
        val vitroRecolored = IntArray(w * h) { bg }
        val box = intArrayOf(24, 18, 240, 48)
        val shiftedBox = intArrayOf(30, 24, 240, 48) // +4 CSS px on x and y at density 1.5
        paintRect(webPx, w, h, box[0], box[1], box[2], box[3], headerBg)
        paintRect(vitroOk, w, h, box[0], box[1], box[2], box[3], headerBg)
        paintRect(vitroShifted, w, h, shiftedBox[0], shiftedBox[1], shiftedBox[2], shiftedBox[3], headerBg)
        paintRect(vitroRecolored, w, h, box[0], box[1], box[2], box[3], wrongBg)

        val webReg = listOf(ParityGates.ChromeRegion("view-header", box, checkColor = true))
        val ok = ParityGates.compareChromeRegions(webReg, webReg, box, box, webPx, w, h, vitroOk, w, h, d)
        assertEquals(0.0, ok.maxPos, 1e-6)
        assertEquals(0.0, ok.maxColor, 1e-6)
        assertTrue(ok.missing.isEmpty())

        // Shifted header card (both slot 0 and view-header shifted together by 4 CSS px): must fail chrome-pos!
        val shiftedReg = listOf(ParityGates.ChromeRegion("view-header", shiftedBox, checkColor = true))
        val shifted = ParityGates.compareChromeRegions(webReg, shiftedReg, box, shiftedBox, webPx, w, h, vitroShifted, w, h, d)
        assertEquals("view-header", shifted.posName)
        assertEquals(4.0, shifted.maxPos, 1e-6)
        assertTrue("4 CSS px shift must exceed MAX_CHROME_POS", shifted.maxPos > ParityGates.MAX_CHROME_POS)

        // Recolored header card: must fail chrome-color!
        val recolored = ParityGates.compareChromeRegions(webReg, webReg, box, box, webPx, w, h, vitroRecolored, w, h, d)
        assertEquals("view-header", recolored.colorName)
        assertTrue("recolored header must exceed MAX_CHROME_COLOR (${recolored.maxColor})", recolored.maxColor > ParityGates.MAX_CHROME_COLOR)

        // Missing header card in Vitro: must report missing!
        val missing = ParityGates.compareChromeRegions(webReg, emptyList(), box, box, webPx, w, h, vitroOk, w, h, d)
        assertEquals(listOf("view-header missing in Vitro"), missing.missing)
    }

    @Test
    fun aRunDrawnOnOtherRowsIsATextProblemWhereTheCaseGatesRows() {
        // One run, the same box on both sides (x 0..40, y 0..30), its ink rows 10..19 on the web.
        val box = intArrayOf(0, 0, 40, 30)
        val run = ParityGates.Run("מזגן", "מזגן", 1, box, 20.0, 500, white)
        val pair = ParityGates.TextPair(run, run, emptyList())
        val web = bars(40, 30, 5, 15, y0 = 10, y1 = 20)
        fun problems(vitro: IntArray, vitroTop: Int = 0) = ParityGates.rowProblems(listOf(pair), web, 40, 30, 0, vitro, 40, 30, vitroTop, 1.5f)
        // The same rows, or one px off (under a CSS px at 1.5x): no problem.
        assertEquals(emptyList<String>(), problems(web))
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 11, y1 = 21)))
        // 4 px lower and 2 px shorter, as More Info's Hebrew title was (#3072): a text problem, the "text" check.
        val low = problems(bars(40, 30, 5, 15, y0 = 14, y1 = 22))
        assertEquals(listOf("drawn on other rows: “מזגן” ink top +4, bottom +2 device px against the web's"), low)
        assertEquals("text", DeviceParityReportTest.textCheck(low.single()))
        // Measured from each slot's top: a slot 4 px lower in Vitro's image draws the same rows.
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 14, y1 = 24), vitroTop = 4))
        // A pair the text gates already fail isn't measured again.
        assertEquals(emptyList<String>(), ParityGates.rowProblems(listOf(pair.copy(problems = listOf("not in Vitro"))), web, 40, 30, 0, bars(40, 30, 5, 15, y0 = 14, y1 = 22), 40, 30, 0, 1.5f))
    }

    @Test
    fun theLastRowCanStraddleTheInkCutoff() {
        // Overview at 75% zoom (#4759). The strongest stroke is 197 above the background,
        // so the cutoff is 29.55. The two images have different slot origins.
        fun gray(level: Int) = black or (level * 0x010101)
        fun run(y: Int) = ParityGates.Run("Overview", "Overview", 1, intArrayOf(0, y, 40, 20), 14.0, 500, gray(225))
        val pair = ParityGates.TextPair(run(1), run(5), emptyList())
        fun image(top: Int, last: Int, xLast: Int = 12, peak: Int = 197) = IntArray(40 * 30) { i ->
            val x = i % 40
            val y = i / 40 - top
            gray(28 + when {
                x in 4..19 && y in 3..11 -> peak
                x == xLast && y == 12 -> last
                else -> 0
            })
        }
        fun problems(web: Int, vitro: Int, x: Int = 12, peak: Int = 197) = ParityGates.placeProblems(
            listOf(pair), image(1, web), 40, 30, 1, image(5, vitro, x, peak), 40, 30, 5, 0.75f,
        )
        // Last-row contrast in four captures of the same sidebar. Only GeckoView varied.
        assertEquals("CI heading", emptyList<String>(), problems(34, 29))
        assertEquals("Emulator heading", emptyList<String>(), problems(29, 29))
        assertEquals("Emulator picture", emptyList<String>(), problems(34, 29))
        assertEquals("CI tiles", emptyList<String>(), problems(29, 29))
        val cut = listOf("cut off at the bottom: “Overview” ends 1 device px above the web's")
        assertEquals(cut, problems(34, 0))
        assertEquals(cut, problems(34, 6))
        assertEquals(cut, problems(34, 17))
        assertEquals(emptyList<String>(), problems(34, 18))
        assertEquals(emptyList<String>(), problems(34, 29, x = 13))
        assertEquals(cut, problems(34, 29, x = 14))
        assertEquals(cut, problems(50, 18, peak = 130))
    }

    @Test
    fun aFaintLastRowSplitOverTwoSubpixelsIsNotCutOff() {
        // #4883 (wide/zoom-small-chrome-sidebar-dark, "Notifications", run 52179000780):
        // background 28, peak 197 (225); web draws 34/60/34 (6+32+6 = 44) at x 87..89,
        // Vitro draws 44/44/28 (16+16+0 = 32) at a shifted subpixel place so the best single pixel is exactly half.
        fun gray(level: Int) = black or (level * 0x010101)
        fun run(y: Int) = ParityGates.Run("Notifications", "Notifications", 1, intArrayOf(70, y, 40, 20), 14.0, 500, gray(225))
        val pair = ParityGates.TextPair(run(1), run(5), emptyList())
        fun image(top: Int, row12: Map<Int, Int>) = IntArray(120 * 30) { i ->
            val x = i % 120
            val y = i / 120 - top
            gray(when {
                y == 12 && x in row12 -> row12.getValue(x)
                x in 74..105 && y in 3..11 -> 225
                else -> 28
            })
        }
        val web = image(1, mapOf(87 to 34, 88 to 60, 89 to 34))
        fun problems(vitroRow: Map<Int, Int>) = ParityGates.placeProblems(
            listOf(pair), web, 120, 30, 1, image(5, vitroRow), 120, 30, 5, 0.75f,
        )
        val cut = listOf("cut off at the bottom: “Notifications” ends 1 device px above the web's")
        // Issue #4883 exact pixels: 16+16 against 6+32+6 (2*32 = 64 > 44) passes.
        assertEquals(emptyList<String>(), problems(mapOf(87 to 44, 88 to 44, 89 to 28)))
        assertEquals(emptyList<String>(), problems(mapOf(87 to 44, 88 to 44, 89 to 30)))
        // Exactly half summed (11+11 = 22 vs 44) and truly cut (0) still fail.
        assertEquals(cut, problems(mapOf(87 to 39, 88 to 39, 89 to 28)))
        assertEquals(cut, problems(emptyMap()))
        // Shifted 2 px outside the stroke's ±1 window still fails.
        assertEquals(cut, problems(mapOf(90 to 44, 91 to 44)))
    }

    @Test
    fun aLineOnTheLastRowCannotReplaceTheStroke() {
        val run = ParityGates.Run("Playing", "Playing", 1, intArrayOf(0, 0, 40, 20), 14.0, 500, white)
        val pair = ParityGates.TextPair(run, run, emptyList())
        val web = bars(40, 20, 4, 20, y0 = 3, y1 = 12)
        val vitro = web.copyOf()
        web[12 * 40 + 12] = 0xff282828.toInt()
        fun problems() = ParityGates.placeProblems(listOf(pair), web, 40, 20, 0, vitro, 40, 20, 0, 0.75f)
        val cut = listOf("cut off at the bottom: “Playing” ends 1 device px above the web's")
        for (x in 18..28) vitro[12 * 40 + x] = 0xff242424.toInt()
        assertEquals(cut, problems())
        for (x in 0..17) vitro[12 * 40 + x] = 0xff242424.toInt()
        assertEquals(cut, problems())
    }

    @Test
    fun theSameStrokeCanStartOneRowLowerWithinADifferentSlot() {
        fun run(x: Int, y: Int) = ParityGates.Run("Playing", "Playing", 1, intArrayOf(x, y, 30, 20), 14.0, 500, white)
        val pair = ParityGates.TextPair(run(0, 1), run(5, 5), emptyList())
        val web = bars(40, 30, 4, 20, y0 = 4, y1 = 13)
        val vitro = bars(40, 30, 9, 25, y0 = 9, y1 = 17)
        web[14 * 40 + 12] = 0xff282828.toInt()
        vitro[18 * 40 + 17] = 0xff242424.toInt()
        fun problems() = ParityGates.placeProblems(listOf(pair), web, 40, 30, 1, vitro, 40, 30, 5, 1.5f, lefts = 0 to 5)
        assertEquals(emptyList<String>(), problems())
        vitro[18 * 40 + 17] = black
        vitro[19 * 40 + 17] = 0xff242424.toInt()
        assertEquals(listOf("cut off at the bottom: “Playing” ends 2 device px above the web's"), problems())
    }

    @Test
    fun aSecondBackgroundToneCannotReplaceAClippedDescender() {
        fun gray(level: Int) = black or (level * 0x010101)
        val run = ParityGates.Run("Playing", "Playing", 1, intArrayOf(0, 0, 40, 20), 14.0, 500, gray(225))
        val pair = ParityGates.TextPair(run, run, emptyList())
        val vitro = IntArray(40 * 20) { i ->
            gray(when {
                i / 40 >= 12 -> 56
                i / 40 >= 3 && i % 40 in 4..19 -> 225
                else -> 28
            })
        }
        val web = vitro.copyOf()
        for (y in 12..13) web[y * 40 + 12] = gray(80)
        val problems = ParityGates.placeProblems(listOf(pair), web, 40, 20, 0, vitro, 40, 20, 0, 1.5f)
        assertEquals(listOf("cut off at the bottom: “Playing” ends 2 device px above the web's"), problems)
    }

    @Test
    fun aFaintTipDoesNotHideTheMissingStemOfADescender() {
        val run = ParityGates.Run("Playing", "Playing", 1, intArrayOf(0, 0, 40, 30), 14.0, 500, white)
        val pair = ParityGates.TextPair(run, run, emptyList())
        val web = bars(40, 30, 5, 15, y0 = 8, y1 = 18)
        val vitro = web.copyOf()
        for (y in 18..20) web[y * 40 + 12] = white
        web[21 * 40 + 12] = 0xff292929.toInt()
        vitro[21 * 40 + 12] = 0xff242424.toInt()
        val problems = ParityGates.placeProblems(listOf(pair), web, 40, 30, 0, vitro, 40, 30, 0, 1.5f)
        assertEquals(listOf("cut off at the bottom: “Playing” ends 4 device px above the web's"), problems)
        // Where neither side has a stroke, a trace of background noise is no missing stem.
        for (y in 18..20) web[y * 40 + 12] = 0xff010101.toInt()
        assertEquals(emptyList<String>(), ParityGates.placeProblems(listOf(pair), web, 40, 30, 0, vitro, 40, 30, 0, 1.5f))
    }

    /** Words 3 px or more to a side, whole and as wide (#3003); 2 px is how far a few texts still are. */
    @Test
    fun aRunOffItsPlaceSidewaysIsATextProblem() {
        val run = ParityGates.Run("Today", "Today", 1, intArrayOf(0, 0, 60, 30), 14.0, 500, white)
        val web = bars(60, 30, 20, 30, y0 = 10, y1 = 20)
        fun problems(vitro: IntArray, lefts: Pair<Int, Int>? = 0 to 0, r: ParityGates.Run = run) =
            ParityGates.placeProblems(listOf(ParityGates.TextPair(r, r, emptyList())), web, 60, 30, 0, vitro, 60, 30, 0, 1.5f, null, listOf(r), listOf(r), lefts)
        for (x in listOf(18, 19, 20, 21, 22)) assertEquals("$x", emptyList<String>(), problems(bars(60, 30, x, x + 10, y0 = 10, y1 = 20)))
        val right = problems(bars(60, 30, 23, 33, y0 = 10, y1 = 20))
        assertEquals(listOf("drawn off its place: “Today” ink left +3, right +3 device px against the web's"), right)
        assertEquals("text", DeviceParityReportTest.textCheck(right.single()))
        assertEquals(listOf("drawn off its place: “Today” ink left -4, right -4 device px against the web's"), problems(bars(60, 30, 16, 26, y0 = 10, y1 = 20)))
        // From each slot's left edge, and only where that's known.
        assertEquals(emptyList<String>(), problems(bars(60, 30, 23, 33, y0 = 10, y1 = 20), lefts = 0 to 3))
        assertEquals(emptyList<String>(), problems(bars(60, 30, 23, 33, y0 = 10, y1 = 20), lefts = null))
        // Wider on both sides: the width gate's, not another place.
        assertEquals(emptyList<String>(), problems(bars(60, 30, 16, 34, y0 = 10, y1 = 20)))
    }

    /** Over a gradient [LocalInk] reads a text from its own crop: its rows count from the screen's top as any other's. */
    @Test
    fun aRunOverAGradientIsPlacedFromItsSlotToo() {
        fun run(y: Int) = ParityGates.Run("Today", "Today", 1, intArrayOf(0, y, 50, 26), 14.0, 500, white)
        val pair = ParityGates.TextPair(run(100), run(200), emptyList())
        // Four stems of 16 px with antialiased sides, over a blue that changes with every column.
        fun screen(top: Int) = IntArray(50 * 300) { i ->
            val x = i % 50
            val alpha = if (i / 50 !in top until top + 16 || x >= 40) 0 else when (x % 10) { 4 -> 100; 3, 5 -> 45; else -> 0 }
            fun blend(bg: Int) = (bg * (100 - alpha) + 255 * alpha + 50) / 100
            (0xFF shl 24) or (blend(20) shl 16) or (blend(80) shl 8) or blend(40 + 2 * x)
        }
        val web = screen(104)
        assertTrue("read from its own crop", ParityGates.inkProfile(web, 50, 300, run(100).box!!, white, withColumns = true)!!.local)
        fun problems(low: Int) = ParityGates.placeProblems(listOf(pair), web, 50, 300, 90, screen(204 + low), 50, 300, 190, 1.5f)
        // The card starts 100 px lower on Vitro's screen, and the text sits in the same place in it.
        assertEquals(emptyList<String>(), problems(0))
        assertEquals(listOf("drawn off its place: “Today” ink top +3, bottom +3 device px against the web's"), problems(3))
    }

    @Test
    fun aRunOffItsPlaceOrCutAtTheBottomIsATextProblemInEveryCase() {
        val box = intArrayOf(0, 0, 40, 30)
        val run = ParityGates.Run("Today", "Today", 1, box, 14.0, 500, white)
        val pair = ParityGates.TextPair(run, run, emptyList())
        val web = bars(40, 30, 5, 15, y0 = 10, y1 = 20)
        val notes = ArrayList<String>()
        fun problems(vitro: IntArray, vitroTop: Int = 0, p: ParityGates.TextPair = pair, webPx: IntArray = web, others: List<ParityGates.Run> = emptyList()) =
            ParityGates.placeProblems(listOf(p), webPx, 40, 30, 0, vitro, 40, 30, vitroTop, 1.5f, notes.also { it.clear() }, listOf(p.web) + others, listOf(p.web) + others)
        // In its place, or a px off either way: under a CSS px at 1.5x.
        assertEquals(emptyList<String>(), problems(web))
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 11, y1 = 21)))
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 9, y1 = 19)))
        // Both edges 2 px off the same way: Mushroom's second line (#4001), and the weather card's (#4004).
        val low = problems(bars(40, 30, 5, 15, y0 = 12, y1 = 22))
        assertEquals(listOf("drawn off its place: “Today” ink top +2, bottom +2 device px against the web's"), low)
        assertEquals("text", DeviceParityReportTest.textCheck(low.single()))
        assertEquals(listOf("drawn off its place: “Today” ink top -2, bottom -3 device px against the web's"), problems(bars(40, 30, 5, 15, y0 = 8, y1 = 17)))
        // From each slot's top.
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 12, y1 = 22), vitroTop = 2))
        // The top in place and the bottom 2 px short: the tail of a "y" cut off (#4002, #4003).
        val cut = problems(bars(40, 30, 5, 15, y0 = 10, y1 = 18))
        assertEquals(listOf("cut off at the bottom: “Today” ends 2 device px above the web's"), cut)
        assertEquals("text", DeviceParityReportTest.textCheck(cut.single()))
        // A px up with its bottom 2 px up, its letters a px shorter: a rounding each way, and nothing cut off.
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 9, y1 = 18)))
        // Cut at its side, through a letter whose stem shows in the web's only.
        val sliced = pair.copy(web = run.copy(visible = "Tod"), vitro = run.copy(visible = "Tod"))
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 10, y1 = 17), p = sliced))
        assertEquals(listOf("cut not judged: “Tod” is cut at its side"), notes)
        // One edge off any other way is most often something else's ink.
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 10, y1 = 25)))
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 13, y1 = 20)))
        // Another text over it (a calendar's "+1" on the next day's number): its own bottom can't be read.
        val over = ParityGates.Run("13", "13", 1, intArrayOf(5, 14, 20, 14), 12.0, 400, white)
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 10, y1 = 18), others = listOf(over)))
        assertEquals(listOf("cut not judged: another text lies over “Today”"), notes)
        // A text nearly the color of what's behind it can't be read, wherever its ink seems to be.
        val pale = 0xFFE0E0E0.toInt()
        fun paleBars(y0: Int, y1: Int) = IntArray(40 * 30) { i -> if (i % 40 in 5 until 15 && i / 40 in y0 until y1) pale else 0xFFF0F0F0.toInt() }
        val paleRun = run.copy(color = pale)
        val palePair = ParityGates.TextPair(paleRun, paleRun, emptyList())
        assertEquals(emptyList<String>(), problems(paleBars(14, 24), p = palePair, webPx = paleBars(10, 20)))
        assertEquals(listOf("place not judged: “Today” is too close in color to what's behind it"), notes)
        // A pair the text gates already fail isn't measured again.
        assertEquals(emptyList<String>(), problems(bars(40, 30, 5, 15, y0 = 14, y1 = 24), p = pair.copy(problems = listOf("not in Vitro"))))
    }

    /** A pair whose Vitro box has no ink isn't measured, and the card says so (#3102), where it once dropped it silently. */
    @Test
    fun aRunWithNoInkIsNotedNotDropped() {
        val box = intArrayOf(0, 0, 40, 30)
        val run = ParityGates.Run("מזגן", "מזגן", 1, box, 20.0, 500, white)
        val pair = ParityGates.TextPair(run, run, emptyList())
        val web = bars(40, 30, 5, 15, y0 = 10, y1 = 20)
        val blank = IntArray(40 * 30) { web[0] }
        val notes = ArrayList<String>()
        assertEquals(emptyList<String>(), ParityGates.rowProblems(listOf(pair), web, 40, 30, 0, blank, 40, 30, 0, 1.5f, notes))
        assertEquals(listOf("rows not measured: “מזגן” has no ink in Vitro's box"), notes)
        notes.clear()
        ParityGates.rowProblems(listOf(pair), web, 40, 30, 0, web, 40, 30, 0, 1.5f, notes)
        assertEquals("a measured pair adds no note", emptyList<String>(), notes)
    }
}
