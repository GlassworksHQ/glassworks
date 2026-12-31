/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Four white stems with a known edge coverage. The interior panel leaves all crop edges clear. */
internal fun stemCrop(edge: Int, panel: Boolean = false) = IntArray(50 * 20) { i ->
    val x = i % 50
    val y = i / 50
    val shade = when {
        panel && x in 10..11 && y in 4..15 -> 96
        y !in 2..17 || x >= 40 -> 28
        x % 10 == 4 -> 255
        x % 10 == 3 || x % 10 == 5 -> (28 * (100 - edge) + 255 * edge + 50) / 100
        else -> 28
    }
    0xff000000.toInt() or (shade * 0x10101)
}

/**
 * Unscaled 20 × 18 crops of the faded ۱۱ in w672/rtl-fa-calendar-month, run 50637271204,
 * shard 7. Strip origins (378, 494) and (1422, 494). The last faint edge falls in a new column only on the web.
 */
class InkWeightTest {
    private fun profile(side: String): ParityGates.Profile {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("dim-$side.png")))
        val px = image.getRGB(0, 0, 20, 18, null, 0, 20)
        return requireNotNull(ParityGates.inkProfile(px, 20, 18, intArrayOf(0, 0, 20, 18), 0xffe1e1e1.toInt()))
    }

    @Test fun aFaintEdgeColumnDoesNotTurnTheSameTwoStrokesBold() {
        val web = profile("web")
        val vitro = profile("vitro")
        assertEquals(10, web.width)
        assertEquals(9, vitro.width)
        assertEquals(1.0, vitro.mass / web.mass, 0.01)
        assertEquals(1.0, vitro.weight / web.weight, DeviceParityReportTest.weightTolerance("۱۱"))
    }

    @Test fun partialEdgesPreserveStrokeWeightButExtraInkInsideStillFails() {
        fun bars(edge: Int, height: Int): ParityGates.Profile {
            val px = IntArray(20 * 18) { i ->
                val x = i % 20
                val coverage = when {
                    i / 20 !in 3 until 3 + height -> 0
                    x == 5 || x == 14 -> edge
                    x in 6..13 -> 255
                    else -> 0
                }
                0xff000000.toInt() or (coverage * 0x010101)
            }
            return requireNotNull(ParityGates.inkProfile(px, 20, 18, intArrayOf(0, 0, 20, 18)))
        }
        val plain = bars(255, 6)
        val faintEdges = bars(64, 6)
        assertEquals(plain.weight, faintEdges.weight, 1e-9)
        assertTrue(bars(64, 8).weight / plain.weight - 1 > DeviceParityReportTest.weightTolerance("۱۱"))
    }

    // Run 50760715270, b002, w150 paused media player. Both artist boxes start at (70, 6597).
    private fun artwork(name: String, color: Int, thicken: Boolean = false): Pair<ParityGates.Profile, ParityGates.Profile> {
        fun crop(side: String): Pair<ParityGates.Run, IntArray> {
            val image = ImageIO.read(requireNotNull(javaClass.getResource("$name-$side.png")))
            val w = image.width
            val h = image.height
            val px = image.getRGB(0, 0, w, h, null, 0, w)
            if (thicken && side == "vitro") {
                for (i in px.lastIndex downTo 1) if (i % w != 0 && px[i - 1] == color) px[i] = color
            }
            return ParityGates.Run(name, name, 1, intArrayOf(0, 0, w, h), 16.0, 400, color) to px
        }
        val (a, left) = crop("web")
        val (b, right) = crop("vitro")
        val (w, v) = requireNotNull(ParityGates.pairedProfiles(
            ParityGates.TextPair(a, b, emptyList()), left, requireNotNull(a.box)[2], requireNotNull(a.box)[3],
            right, requireNotNull(b.box)[2], requireNotNull(b.box)[3], 1f, listOf(a), listOf(b),
        ))
        return requireNotNull(w) to requireNotNull(v)
    }

    @Test fun artistOverTwoBackgroundShadesHasTheSameWeight() {
        val (web, vitro) = artwork("artist", gold)
        assertEquals(169, web.width)
        assertEquals(web.width, vitro.width)
        val tolerance = DeviceParityReportTest.weightTolerance("The Placeholder …")
        assertTrue(artwork("artist", gold, thicken = true).second.weight / web.weight - 1 > tolerance)
        assertEquals(1.0, vitro.weight / web.weight, tolerance)
    }

    // Run 50674935886, b670, slot 42. The artist starts at y=6835 on web and y=6837 in Vitro.
    @Test fun aSmallVerticalShiftOverTheGradientDoesNotChangeTheArtistWeight() {
        val (web, vitro) = artwork("artist-offset", gold)
        assertEquals(1.0, vitro.weight / web.weight, DeviceParityReportTest.weightTolerance("The Placeholder …"))
    }

    // Run 50674935886, b595 at (937, 6876), 17 × 127. The b595-3 retry puts it at (937, 1139).
    @Test fun wrappedTitleOnTheSunAndSkyKeepsItsWeight() {
        val (web, vitro) = artwork("title", 0xffffffff.toInt())
        assertEquals(1.0, vitro.weight / web.weight, DeviceParityReportTest.weightTolerance("E v e ni"))
    }

    // Same title in b595-2, retry slot 3, with the sun ahead of the second sky shade.
    @Test fun theSecondRetryOfTheWrappedTitleKeepsItsWeight() {
        val (web, vitro) = artwork("title-sun", 0xffffffff.toInt())
        assertEquals(1.0, vitro.weight / web.weight, DeviceParityReportTest.weightTolerance("E v e ni"))
    }

    // b617, slot 3. The 74% label crosses the blue gradient at (1409, 904) and (1410, 904).
    @Test fun gradientBehindThePercentSignDoesNotAddWeight() {
        val (web, vitro) = artwork("gradient", 0xffe1e1e1.toInt())
        assertTrue(web.local && vitro.local)
        assertEquals(1.0, vitro.weight / web.weight, 0.01)
    }

    private val purple = 0xff3a2766.toInt()
    private val violet = 0xff2d1e55.toInt()
    private val gold = 0xfff6ca75.toInt()

    @Test fun theSamePixelsOverAGradientWeighTheSame() {
        // Run 50898182920, b630b, w150 (#3458): "E v e ni" over artwork, the text boxes a row apart over the same pixels,
        // none more than two levels off. One paper sample sat at the reader's own cut and counted on one side only.
        val ink = 0xff9b9b9b.toInt()
        fun pixels(side: String) = ImageIO.read(requireNotNull(javaClass.getResource("dusk-$side.png"))).let { it.getRGB(0, 0, 17, it.height, null, 0, 17) }
        val web = pixels("web")
        val vitro = pixels("vitro")
        val rows = web.size / 17
        fun run(top: Int) = ParityGates.Run("E v e ni", "E v e ni", 1, intArrayOf(0, top, 17, rows - 1), 12.0, 400, ink)
        fun ratio(left: IntArray, leftTop: Int, right: IntArray, rightTop: Int): Double {
            val a = run(leftTop)
            val b = run(rightTop)
            val (w, v) = requireNotNull(ParityGates.pairedProfiles(ParityGates.TextPair(a, b, emptyList()), left, 17, rows, right, 17, rows, 1.5f, listOf(a), listOf(b)))
            return requireNotNull(v).weight / requireNotNull(w).weight
        }
        assertEquals(1.0, ratio(web, 0, vitro, 1), 0.0)
        assertEquals(1.0, ratio(vitro, 1, web, 0), 0.0)
        // A stroke a pixel wider on the same gradient is still heavier.
        fun away(p: Int) = listOf(16, 8, 0).sumOf { k -> ((p shr k and 255) - (ink shr k and 255)).let { it * it } }
        val heavier = IntArray(vitro.size) { i -> if (i % 17 == 0 || away(vitro[i]) <= away(vitro[i - 1])) vitro[i] else vitro[i - 1] }
        assertTrue(ratio(web, 0, heavier, 1) - 1 > DeviceParityReportTest.weightTolerance("E v e ni"))
        // Nor does one pixel a shade off let the rest pass as the same picture: both are read as they are.
        val off = vitro.copyOf().also { it[2 * 17 + 2] += 0x030303 }
        assertTrue(kotlin.math.abs(ratio(web, 0, off, 1) - 1) > DeviceParityReportTest.weightTolerance("E v e ni"))
    }

    /**
     * "Lamp" in white with a soft shadow, at w150 (#5554). The foot of the "L" ends in a soft row whose pixels are nearly one
     * color. GeckoView's three first passed for paper, Vitro's didn't, and the same letters read 111 % of the web's.
     */
    @Test fun theSoftFootOfALetterIsNoPaper() {
        val white = 0xffffffff.toInt()
        fun pixels(side: String) = ImageIO.read(requireNotNull(javaClass.getResource("lamp-$side.png"))).let { it.getRGB(0, 0, 53, 26, null, 0, 53) }
        val web = pixels("web")
        val vitro = pixels("vitro")
        val run = ParityGates.Run("Lamp", "Lamp", 1, intArrayOf(0, 0, 53, 26), 14.0, 400, white)
        fun off(left: IntArray, right: IntArray): Double {
            val (w, v) = requireNotNull(ParityGates.pairedProfiles(ParityGates.TextPair(run, run.copy(), emptyList()), left, 53, 26, right, 53, 26, 1.5f, listOf(run), listOf(run)))
            return requireNotNull(v).weight / requireNotNull(w).weight - 1
        }
        assertEquals(0.0, off(web, vitro), 0.01)
        assertEquals(0.0, off(vitro, web), 0.01)

        // One level in one pixel, whichever it is, is no other weight.
        fun weigh(px: IntArray) = requireNotNull(ParityGates.inkProfile(px, 53, 26, intArrayOf(0, 0, 53, 26), white, forceLocal = true)).weight
        for ((side, px) in listOf("web" to web, "vitro" to vitro)) {
            val plain = weigh(px)
            for (i in px.indices) {
                val moved = px.copyOf().also { it[i] += if (px[i] and 255 > 127) -0x010101 else 0x010101 }
                assertEquals("$side, (${i % 53}, ${i / 53})", 1.0, weigh(moved) / plain, 0.01)
            }
        }

        // Strokes a pixel wider are.
        val tolerance = DeviceParityReportTest.weightTolerance("Lamp")
        fun light(p: Int) = (p shr 16 and 255) + (p shr 8 and 255) + (p and 255)
        fun wider(px: IntArray) = IntArray(px.size) { i -> if (i % 53 == 0 || light(px[i]) >= light(px[i - 1])) px[i] else px[i - 1] }
        assertTrue("${off(web, wider(vitro))}", off(web, wider(vitro)) > tolerance)
        assertTrue("${off(wider(web), vitro)}", off(wider(web), vitro) < -tolerance)
    }

    /**
     * "74" of a mini-graph-card's right axis, its graph's blue line under the "4" (#3603, w150, `x-census-mini-graph-card-two-axes-labels`).
     * Two of the stem's pixels are one tint of blue in GeckoView and a little apart in Vitro, so each side took another
     * color for the text's own: 3.18 against 3.57, over digits whose ink is within 0.6 %.
     */
    @Test fun digitsOverALineAreWeighedAgainstTheSameColor() {
        val ink = 0xffe1e1e1.toInt()
        val tolerance = DeviceParityReportTest.weightTolerance("74")
        fun pixels(side: String) = ImageIO.read(requireNotNull(javaClass.getResource("line-behind-$side.png"))).let { it.getRGB(0, 0, 18, 19, null, 0, 18) }
        val web = pixels("web")
        val vitro = pixels("vitro")
        fun off(left: IntArray, right: IntArray): Double {
            val a = ParityGates.Run("74", "74", 1, intArrayOf(0, 0, 18, 19), 10.6, 400, ink)
            val b = a.copy()
            val (w, v) = requireNotNull(ParityGates.pairedProfiles(ParityGates.TextPair(a, b, emptyList()), left, 18, 19, right, 18, 19, 1.5f, listOf(a), listOf(b)))
            return requireNotNull(v).weight / requireNotNull(w).weight - 1
        }
        assertEquals("the same digits", 0.0, off(web, vitro), 0.01)
        assertEquals("whichever side is which", 0.0, off(vitro, web), 0.01)

        fun light(p: Int) = (p shr 16 and 255) + (p shr 8 and 255) + (p and 255)
        // Each stroke a pixel wider to the right.
        val wider = IntArray(vitro.size) { i -> if (i % 18 == 0 || light(vitro[i]) >= light(vitro[i - 1])) vitro[i] else vitro[i - 1] }
        assertTrue("a pixel wider: ${off(web, wider)}", off(web, wider) > tolerance)
        assertTrue("on the web's side: ${off(wider, vitro)}", off(wider, vitro) < -tolerance)

        // The digits in the line's blue but for one stem, which both sides then have in the text's own color too.
        val stem = 14..16
        fun blue(p: Int) = if (light(p) < 3 * 90) p else (0xff shl 24) or (light(p) / 3 * 40 / 184 shl 16) or (light(p) / 3 * 130 / 184 shl 8) or light(p) / 3
        val other = IntArray(vitro.size) { i -> if (i % 18 in stem) vitro[i] else blue(vitro[i]) }
        assertTrue("another color: ${off(web, other)}", kotlin.math.abs(off(web, other)) > tolerance)
        assertTrue("on the web's side: ${off(other, vitro)}", kotlin.math.abs(off(other, vitro)) > tolerance)
    }

    /**
     * The same digits with the stroke of a text under them reaching up into their box, a text only one dump names. Its stroke
     * is then left in on both sides ([ParityGates.pairedProfiles]), and it stays in when they're weighed against a shared color.
     */
    @Test fun aSharedColorKeepsTheInkTheFirstReadingKept() {
        val ink = 0xffe1e1e1.toInt()
        val stroke = 0xff7d7d7d.toInt()
        fun pixels(side: String): IntArray {
            val digits = ImageIO.read(requireNotNull(javaClass.getResource("line-behind-$side.png"))).let { it.getRGB(0, 0, 18, 19, null, 0, 18) }
            // More of the last row's paper under the digits, and the stroke from there up to their own last row.
            return IntArray(18 * 32) { i -> if (i % 18 == 11 && i / 18 in 14..30) stroke else digits[if (i < digits.size) i else 18 * 18 + i % 18] }
        }
        val digits = ParityGates.Run("74", "74", 1, intArrayOf(0, 0, 18, 19), 10.6, 400, ink)
        val under = ParityGates.Run("1", "1", 1, intArrayOf(8, 12, 8, 20), 10.6, 400, stroke)
        fun off(left: String, right: String, leftRuns: List<ParityGates.Run>, rightRuns: List<ParityGates.Run>): Double {
            val (a, b) = requireNotNull(ParityGates.pairedProfiles(
                ParityGates.TextPair(digits, digits.copy(), emptyList()), pixels(left), 18, 32, pixels(right), 18, 32, 1.5f, leftRuns, rightRuns,
            ))
            return requireNotNull(b).weight / requireNotNull(a).weight - 1
        }
        assertEquals("named in the web's dump", 0.0, off("web", "vitro", listOf(digits, under), listOf(digits)), 0.01)
        assertEquals("named in Vitro's", 0.0, off("web", "vitro", listOf(digits), listOf(digits, under)), 0.01)
        assertEquals("the other way round", 0.0, off("vitro", "web", listOf(digits, under), listOf(digits)), 0.01)
    }

    /** A color only one side has is never the one both are weighed against: each side keeps its own, and the color gate judges it. */
    @Test fun aColorOnlyOneSideHasIsNotShared() {
        val white = 0xffb8b8b6.toInt()
        val tint = 0xffb6cede.toInt()
        val red = 0xffd04030.toInt()
        val declared = 0xffe1e1e1.toInt()
        fun cores(chosen: Int, vararg all: Int) = ParityGates.Cores(chosen, all.toSet(), 0xff1c1c1c.toInt())
        assertEquals(white, LocalInk.sharedCore(cores(tint, tint, white), cores(white, white), declared))
        assertEquals("both have both: the nearer to the text's", tint, LocalInk.sharedCore(cores(tint, tint, white), cores(white, white, tint), declared))
        assertEquals(null, LocalInk.sharedCore(cores(white, white), cores(red, red), declared))
        assertEquals("the same already", null, LocalInk.sharedCore(cores(white, white, red), cores(0xffb8b8b7.toInt(), 0xffb8b8b7.toInt()), declared))
    }

    /** A stroke too thin to reach the text's color has the shade of a full stroke's soft edge: that shade is no color of both. */
    @Test fun aFullStrokesSoftEdgeIsNotSharedWithAThinStroke() {
        val white = 0xffe1e1e1.toInt()
        for (edge in listOf(0xff7f7f7f, 0xffa6a6a6)) {
            val full = ParityGates.Cores(white, setOf(white, edge.toInt()), 0xff1c1c1c.toInt())
            val thin = ParityGates.Cores(edge.toInt(), setOf(edge.toInt()), 0xff1c1c1c.toInt())
            assertEquals(null, LocalInk.sharedCore(full, thin, white))
            assertEquals(null, LocalInk.sharedCore(thin, full, white))
        }
    }

    @Test fun aThickerHorizontalStrokeShowsOnLightAndColoredFields() {
        fun checkStroke(a: Int, b: Int, ink: Int) {
            fun stroke(rows: Int) = IntArray(100) { if (it < 48) a else if (it < 100 - rows * 10) b else ink }
            fun weight(rows: Int) = requireNotNull(
                ParityGates.inkProfile(stroke(rows), 10, 10, intArrayOf(0, 0, 10, 10), ink)
            ).weight
            assertTrue(weight(2) / weight(1) - 1 > DeviceParityReportTest.weightTolerance("Artist"))
        }
        checkStroke(purple, violet, gold)
        checkStroke(0xfffafafa.toInt(), 0xffe8e8e8.toInt(), 0xff212121.toInt())
    }

    // Four 16-pixel stems with antialiased sides. Only the background areas swap.
    private fun checkShadeSwap(a: Int, b: Int, accent: Int, ink: Int, edge: Int) {
        fun weight(first: Int, second: Int, heavier: Boolean): Double {
            var backgroundPixel = 0
            val pixels = IntArray(60 * 20) { i ->
                val x = i % 60
                if (i / 60 in 2..17 && x in 13..45 && x % 10 in 3..5) {
                    if (x % 10 == 4 || (heavier && x % 10 == 5)) ink else edge
                } else when (backgroundPixel++) {
                    in 0..455 -> first
                    in 456..791 -> accent
                    else -> second
                }
            }
            return requireNotNull(ParityGates.inkProfile(pixels, 60, 20, intArrayOf(0, 0, 60, 20), ink)).weight
        }
        val original = weight(a, b, false)
        val same = weight(b, a, false) / original
        val thicker = weight(b, a, true) / original
        // A fixed RGB edge has different coverage against different paper.
        // The side-panel fields below reblend the edge and check the same alpha within 1%.
        assertEquals("same stems, thicker ratio $thicker", 1.0, same, 0.02)
        assertTrue("thicker ratio $thicker", thicker - 1 > DeviceParityReportTest.weightTolerance("Artist"))
    }

    // Vary the paper independently of the strokes. Use the same 32-bit generator in test_run_weight.py.
    @Test fun changingArtworkPreservesOnePixelStemsButExposesAnExtraColumn() {
        var seed = 3326
        fun pick(n: Int): Int {
            seed = 1664525 * seed + 1013904223
            return (seed ushr 8) % n
        }
        val palettes = listOf(
            intArrayOf(0xfafafa, 0x212121, 0x4a90d9, 0xffd9d4, 0xe8e0e0, 0xd4e8ff, 0xd0d0d0),
            intArrayOf(0x808080, 0x101010, 0x4a90d9, 0x707070, 0x909090, 0x929288, 0x696969),
            intArrayOf(0x3a2766, 0xf6ca75, 0x104d10, 0x32225a, 0x4c3a72, 0x483573, 0x574878),
            intArrayOf(0xfafafa, 0xc8c8c8, 0x4a90d9, 0xf0f0f0, 0xf5f5f5, 0xeeeeee, 0xfffaff),
            intArrayOf(0x3a2766, 0x6a5a90, 0x104d10, 0x32225a, 0x382964, 0x44306a, 0x432e67),
        )
        repeat(2048) { trial ->
            val colors = palettes[pick(palettes.size)]
            val ink = colors[1]
            val shades = List(1 + pick(4)) { colors[3 + pick(4)] }
            val band = 10 + pick(8)
            val rows = List(20) { y -> if (y >= band) colors[2] else shades[pick(shades.size)] }
            val stem = 1 + pick(2)
            val alpha = 25 + pick(39)
            fun field(change: Boolean, extra: Int) = IntArray(1000) { i ->
                val y = i / 50
                val x = i % 50
                val paper = if (change || y >= band) rows[y] else colors[0]
                val offset = x % 10 - 3
                val end = stem + extra
                when {
                    y !in 2..17 || x >= 40 || offset !in 0..end + 1 -> paper
                    offset in 1..end -> ink
                    else -> {
                        val a = if (offset == 0) alpha else 89 - alpha
                        fun blend(k: Int) = (((ink shr k and 255) * a + (paper shr k and 255) * (100 - a) + 50) / 100) shl k
                        blend(16) or blend(8) or blend(0)
                    }
                } or 0xff000000.toInt()
            }
            val run = ParityGates.Run("Test", "Test", 1, intArrayOf(0, 0, 50, 20), 16.0, 400, ink or 0xff000000.toInt())
            val original = field(false, 0)
            fun ratio(extra: Int): Double {
                val (a, b) = requireNotNull(ParityGates.pairedProfiles(
                    ParityGates.TextPair(run, run, emptyList()), original, 50, 20, field(true, extra), 50, 20,
                    1f, listOf(run), listOf(run),
                ))
                return requireNotNull(b).weight / requireNotNull(a).weight
            }
            // At low contrast the RGB rounding of two AA edges costs up to one level.
            val contrast = (0..2).maxOf { kotlin.math.abs((colors[0] shr (it * 8) and 255) - (ink shr (it * 8) and 255)) }
            assertEquals("field $trial", 1.0, ratio(0), maxOf(0.01, 1.0 / contrast))
            assertTrue("heavier field $trial", ratio(1) - 1 >= ParityGates.MAX_WEIGHT)
        }
    }

    @Test fun plainPaperAndMissingEvidenceAreSymmetricEvenForTranslucentHairlines() {
        var seed = 2203
        fun pick(n: Int): Int {
            seed = 1664525 * seed + 1013904223
            return (seed ushr 8) % n
        }
        fun grey(level: Int) = 0xff000000.toInt() or (level * 0x10101)
        val run = ParityGates.Run("Test", "Test", 1, intArrayOf(0, 0, 50, 20), 16.0, 400, grey(255))
        fun compare(a: IntArray, b: IntArray) = requireNotNull(ParityGates.pairedProfiles(
            ParityGates.TextPair(run, run, emptyList()), a, 50, 20, b, 50, 20, 1f, listOf(run), listOf(run),
        )).let { requireNotNull(it.first) to requireNotNull(it.second) }
        repeat(256) {
            val bg = 10 + pick(120)
            val core = bg + 40 + pick(70)
            fun field(extra: Int, band: Boolean = false) = IntArray(1000) {
                val paper = if (band && it / 50 >= 12) bg + 20 else bg
                grey(if (it / 50 in 2..17 && it % 10 in 4..4 + extra) core else paper)
            }
            val plain = field(0)
            val (thin, thick) = compare(plain, field(1))
            assertTrue(!thin.local && !thick.local)
            assertTrue(thick.weight / thin.weight - 1 >= ParityGates.MAX_WEIGHT)
            val art = field(0, true)
            val both = compare(plain, art)
            assertTrue(both.first.local && both.second.local)
            assertEquals(1.0, both.first.weight / both.second.weight, 0.01)
            assertEquals(both.second to both.first, compare(art, plain))
            val weak = IntArray(1000) { grey(bg + pick(4)) }
            val neither = compare(art, weak)
            assertTrue(neither.first.unjudged != null && neither.first == neither.second)
            assertEquals(neither, compare(weak, art))
        }
    }

    @Test fun oneExtraShadeOrFaintEdgeCannotHideAHeavierStroke() {
        val paper = 0xfafafa
        val ink = 0x212121
        fun weight(tints: List<Int>, edge: Int, thicker: Boolean): Double {
            var n = 0
            val px = IntArray(1000) { i ->
                val x = i % 50
                (if (i / 50 in 2..17 && x < 40 && x % 10 in 3..5) {
                    if (x % 10 == 4 || thicker && x % 10 == 5) ink else edge
                } else if (n++ >= 506) 0x4a90d9 else tints.getOrNull(n - 1) ?: paper) or 0xff000000.toInt()
            }
            return requireNotNull(ParityGates.inkProfile(px, 50, 20, intArrayOf(0, 0, 50, 20), ink or 0xff000000.toInt())).weight
        }
        for (edge in listOf(0x888888, 0xeeeeee, 0xe8e8e8, 0xe0e0e0)) {
            val base = weight(emptyList(), edge, false)
            for (tints in listOf(List(96) { 0xffd9d4 } + 0xe8e8e8, List(80) { 0xe8e0e0 } + List(40) { 0xffd9d4 },
                List(204) { 0xd0d0d0 }, List(156) { 0xd4e8ff })) {
                // A fixed #888 edge covers 41% over #d0d0d0 versus 53% over #fafafa.
                assertEquals(1.0, weight(tints, edge, false) / base, 0.025)
                assertTrue(weight(tints, edge, true) / base - 1 >= ParityGates.MAX_WEIGHT)
            }
        }
    }

    @Test fun sidePanelsDoNotTurnHairlinesBoldOrHideAnExtraColumn() {
        val ink = 0xff212121.toInt()
        val run = ParityGates.Run("Test", "Test", 1, intArrayOf(0, 0, 50, 20), 16.0, 400, ink)
        for (band in listOf(10, 15, 20, 26, 30, 35)) for (both in listOf(false, true)) {
            fun field(swap: Boolean, extra: Int, red: Boolean = false) = IntArray(1000) { i ->
                val x = i % 50
                val bg = if ((x >= 50 - band) xor swap) 210 else 250
                val n = if (i / 50 !in 2..17) bg else when {
                    red && x in 7..8 -> return@IntArray 0xffc81e1e.toInt()
                    !both && x >= 10 -> bg
                    x % 10 in 4..4 + extra -> 33
                    x % 10 == 3 || x % 10 == 5 + extra -> (bg + 33) / 2
                    else -> bg
                }
                0xff000000.toInt() or (n * 0x10101)
            }
            fun ratio(extra: Int, red: Boolean = false): Double {
                val (a, b) = requireNotNull(ParityGates.pairedProfiles(
                    ParityGates.TextPair(run, run, emptyList()), field(false, 0), 50, 20, field(true, extra, red), 50, 20,
                    1f, listOf(run), listOf(run),
                ))
                return requireNotNull(b).weight / requireNotNull(a).weight
            }
            assertEquals("band $band across $both", 1.0, ratio(0), 0.01)
            assertEquals("red neighbour, band $band", 1.0, ratio(0, true), 0.01)
            if (both) assertTrue("thicker, band $band", ratio(1) - 1 >= ParityGates.MAX_WEIGHT)
        }
    }

    private fun checkPanel(width: Int, slope: Int) {
        for (inset in 1..2) checkPanel(width, slope, inset)
    }

    private fun checkPanel(width: Int, slope: Int, inset: Int) {
        val run = ParityGates.Run("Test", "Test", 1, intArrayOf(0, 0, 50, 20), 16.0, 400, -1)
        fun field(left: Int, extra: Int) = IntArray(1000) { i ->
            val x = i % 50
            val y = i / 50
            val panel = x in left until left + width
            val shade = if (slope == 0) 96 else 20
            val paper = when {
                !panel -> 0x1c1c1c
                slope == 0 -> shade * 0x10101
                else -> (shade shl 16) or (80 shl 8) or (80 + slope * y)
            }
            val alpha = when {
                y !in inset until 20 - inset || x >= 40 -> 0
                x % 10 in 4..4 + extra -> 100
                x % 10 == 3 || x % 10 == 5 + extra -> 45
                else -> 0
            }
            fun blend(k: Int) = (((paper shr k and 255) * (100 - alpha) + 255 * alpha + 50) / 100) shl k
            0xff000000.toInt() or blend(16) or blend(8) or blend(0)
        }
        fun compare(left: Int, extra: Int): Double {
            val (a, b) = requireNotNull(ParityGates.pairedProfiles(
                ParityGates.TextPair(run, run, emptyList()), field(50 - width, 0), 50, 20, field(left, extra), 50, 20,
                1f, listOf(run), listOf(run),
            ))
            checkNotNull(a)
            checkNotNull(b)
            val ratio = b.weight / a.weight
            assertTrue("width $width, slope $slope, inset $inset, left $left, ratio $ratio", a.local && b.local)
            return ratio
        }
        for (left in 0..5) {
            assertEquals("width $width, slope $slope, inset $inset, left $left", 1.0, compare(left, 0), 0.01)
            assertTrue(compare(left, 1) - 1 > ParityGates.MAX_WEIGHT)
        }
    }

    @Test fun aVerticalGradientBehindStemsDoesNotLightenThem() = checkPanel(8, 4)
    @Test fun slowGradientBehindOneStroke() = checkPanel(3, 1)
    @Test fun narrowPanelsBehindOneStroke() {
        for (width in 1..2) for (slope in listOf(0, 1, 4)) checkPanel(width, slope)
    }

    @Test fun whiteStemsOnBlueHorizontalGradient() = checkHorizontalGradient(255)
    @Test fun darkStemsOnGreyHorizontalGradient() = checkHorizontalGradient(33)

    private fun checkHorizontalGradient(ink: Int) {
        val color = 0xff000000.toInt() or (ink * 0x10101)
        val run = ParityGates.Run("Test", "Test", 1, intArrayOf(0, 0, 50, 20), 16.0, 400, color)
        fun field(reverse: Boolean, extra: Int) = IntArray(1000) { i ->
            val x = i % 50
            val ramp = 2 * if (reverse) 49 - x else x
            val alpha = when {
                i / 50 !in 2..17 || x >= 40 -> 0
                x % 10 in 4..4 + extra -> 100
                x % 10 == 3 || x % 10 == 5 + extra -> 45
                else -> 0
            }
            fun blend(bg: Int) = (bg * (100 - alpha) + ink * alpha + 50) / 100
            val rgb = if (ink == 255) (blend(20) shl 16) or (blend(80) shl 8) or blend(40 + ramp)
                else blend(90 + ramp) * 0x10101
            0xff000000.toInt() or rgb
        }
        fun ratio(extra: Int): Double {
            val (left, right) = requireNotNull(ParityGates.pairedProfiles(
                ParityGates.TextPair(run, run, emptyList()), field(false, 0), 50, 20, field(true, extra), 50, 20,
                1f, listOf(run), listOf(run),
            ))
            assertEquals(33, requireNotNull(left).width)
            assertEquals(33 + extra, requireNotNull(right).width)
            assertTrue(left.localWeight != null && right.localWeight != null)
            return right.weight / left.weight
        }
        assertEquals(1.0, ratio(0), 0.01)
        assertTrue(ratio(1) - 1 > ParityGates.MAX_WEIGHT)
    }

    private fun stems(web: IntArray, vitro: IntArray, rows: Boolean = false): Pair<ParityGates.Profile, ParityGates.Profile> {
        val run = ParityGates.Run("Test", "Test", 1, intArrayOf(0, 0, 50, 20), 16.0, 400, -1)
        val (a, b) = requireNotNull(ParityGates.pairedProfiles(
            ParityGates.TextPair(run, run, emptyList()), web, 50, 20, vitro, 50, 20,
            1f, listOf(run), listOf(run), withColumns = rows,
        ))
        return requireNotNull(a) to requireNotNull(b)
    }

    private fun patch(x: IntRange, y: IntRange, shade: Int = 96) = stemCrop(45).apply {
        for (row in y) fill(0xff000000.toInt() or (shade * 0x10101), row * 50 + x.first, row * 50 + x.last + 1)
    }

    private fun checkPaper(panel: IntArray) {
        val plain = stemCrop(45)
        val heavier = stemCrop(51)
        val (a, b) = stems(plain, heavier)
        assertTrue(b.weight / a.weight - 1 > ParityGates.MAX_WEIGHT)
        val (web, native) = stems(panel, heavier)
        assertEquals(null, web.unjudged)
        assertEquals(a.weight, web.weight, 1e-9)
        assertEquals(b.weight, native.weight, 1e-9)
        assertEquals(native to web, stems(heavier, panel))
        val (w, v) = stems(panel, heavier, rows = true)
        assertEquals(33, w.width)
        assertEquals(33, v.width)
    }

    @Test fun aTwoPixelInteriorPanelCannotHideHeavierStems() = checkPaper(stemCrop(45, panel = true))
    @Test fun aSingleColumnCannotHideHeavierStems() = checkPaper(patch(10..10, 4..15))
    @Test fun aPanelAtTheCropEdgeCannotHideHeavierStems() {
        checkPaper(patch(10..11, 0..11))
        checkPaper(patch(10..11, 8..19))
        for (x in listOf(0, 47, 48, 49)) {
            val (a, b) = stems(patch(x..x, 4..15), stemCrop(45))
            assertEquals(a, b)
        }
    }

    @Test fun aClippedStrokeCanHaveItsCoreJustOutsideTheBox() {
        // b027: a 1 x 3 fringe in the corner of the H crop, attached to the next label.
        val pixels = patch(48..48, 0..2, 72)
        val box = intArrayOf(0, 0, 49, 20)
        fun width() = requireNotNull(ParityGates.inkProfile(pixels, 50, 20, box, -1)).width
        assertEquals(33, width())
        for (y in 0..2) pixels[y * 50 + 49] = -1
        assertEquals(46, width())
    }

    @Test fun clippedFringeContinuesToACoreBeyondTheFirstOutsidePixel() {
        val pixels = patch(47..48, 0..2, 72)
        for (y in 0..2) pixels[y * 50 + 49] = -1
        val box = intArrayOf(0, 0, 48, 20)
        assertEquals(45, requireNotNull(ParityGates.inkProfile(pixels, 50, 20, box, -1)).width)
    }

    @Test fun verticalFringeCanReachACoreOutsideTheCropWithoutCountingIt() {
        for (top in listOf(true, false)) for (extra in listOf(0, 2)) for (width in 1..2) {
            val height = 21 + extra
            val pixels = IntArray(50 * height) { 0xff1c1c1c.toInt() }
            fun row(y: Int) = (if (top) y else height - 1 - y) * 50
            for (y in 3 + extra..18 + extra) for (x in listOf(4, 14)) pixels[row(y) + x] = -1
            for (y in 1..3 + extra) pixels.fill(0xff606060.toInt(), row(y) + 30, row(y) + 30 + width)
            val box = intArrayOf(0, if (top) 1 + extra else 0, 50, 20)
            fun profile() = requireNotNull(ParityGates.inkProfile(pixels, 50, height, box, -1))
            assertEquals(11, profile().width)
            pixels[row(0) + 30 + width - 1] = -1
            val attached = profile()
            assertEquals(26 + width, attached.width)
            assertEquals(32 + 3 * width * (96 - 28) / 227.0, attached.mass, 1e-9)
        }
    }

    @Test fun aMissingDotAboveOneOfFourStemsStillFailsWeight() {
        fun letters(missing: Boolean) = IntArray(1000) { i ->
            val x = i % 50
            val y = i / 50
            when {
                x < 40 && x % 10 == 4 && y in 8..11 -> -1
                x < 40 && x % 10 in 4..5 && y in 4..5 && !(missing && x in 14..15) -> 0xff6e6e6e.toInt()
                else -> 0xff1c1c1c.toInt()
            }
        }
        val (full, missing) = stems(letters(false), letters(true))
        assertTrue(1 - missing.weight / full.weight > ParityGates.MAX_WEIGHT)
        assertEquals(4 * (110 - 28) / 227.0, full.mass - missing.mass, 1e-9)
    }

    @Test fun wideAndSingleRowChipsCannotHideHeavierStems() {
        checkPaper(patch(10..12, 4..5))
        checkPaper(patch(9..12, 4..5))
        checkPaper(patch(10..11, 10..10))
        // The last column lands on the fringe itself.
        val (a, b) = stems(patch(10..13, 4..5), stemCrop(51))
        assertTrue(b.weight / a.weight - 1 > ParityGates.MAX_WEIGHT)
    }

    @Test fun anIsolatedHairlineStillContributesItsMass() {
        for (level in listOf(96, 130, 141)) {
            val (plain, extra) = stems(stemCrop(45), patch(10..10, 4..15, level))
            assertEquals(plain.mass + 12 * (level - 28) / 227.0, extra.mass, 1e-9)
            assertTrue(extra.weight > plain.weight)
        }
        // With only two stems the same lost hairline exceeds the weight limit.
        fun twoStems(crop: IntArray) = crop.apply {
            for (row in 0..19) fill(0xff1c1c1c.toInt(), row * 50 + 20, row * 50 + 50)
        }
        val (full, missing) = stems(twoStems(patch(10..10, 4..15, 130)), twoStems(stemCrop(45)))
        assertTrue(1 - missing.weight / full.weight > ParityGates.MAX_WEIGHT)
    }

    @Test fun aMissingHorizontalHairlineBetweenStemsStillFails() {
        val plain = IntArray(1000) { i ->
            if (i / 50 in 6..13 && (i % 50 == 4 || i % 50 == 14)) -1 else 0xff1c1c1c.toInt()
        }
        val marked = plain.clone().apply { fill(0xff828282.toInt(), 507, 512) }
        val (full, missing) = stems(marked, plain)
        assertEquals(5 * 102 / 227.0, full.mass - missing.mass, 1e-9)
        assertTrue(1 - missing.weight / full.weight > ParityGates.MAX_WEIGHT)
        assertEquals(missing to full, stems(plain, marked))
    }

    @Test fun swappingCropsPreservesTheReadingAndReversesTheWeightChange() {
        val thin = stemCrop(36)
        val web = stemCrop(42)
        val marked = thin.clone().apply {
            for (y in 2..17) for (x in 10..30 step 10) this[y * 50 + x] = 0xff5e5e5e.toInt()
        }
        fun change(a: IntArray, b: IntArray): Double {
            val (left, right) = stems(a, b)
            return right.weight / left.weight - 1
        }
        assertEquals(-0.058965, change(web, thin), 1e-6)
        val forward = change(web, marked)
        val reverse = change(marked, web)
        assertEquals(0.060169, forward, 1e-6)
        assertTrue(forward > 0 && reverse < 0)
        assertEquals(1.0, (1 + forward) * (1 + reverse), 1e-9)
    }

    @Test fun threeHorizontalBarsBetweenFourStemsStillCount() {
        val bars = stemCrop(45).apply {
            for (x in 6..26 step 10) fill(0xff828282.toInt(), 500 + x, 507 + x)
        }
        val (plain, marked) = stems(stemCrop(45), bars)
        assertEquals(21 * 102 / 227.0, marked.mass - plain.mass, 1e-9)
        assertTrue(marked.weight / plain.weight - 1 > ParityGates.MAX_WEIGHT)
        assertEquals(marked to plain, stems(bars, stemCrop(45)))
    }

    private fun bar(shade: Int, height: Int = 2, x: IntRange = 6..12) = patch(x, 9 until 9 + height, shade).apply {
        for (row in 0..19) fill(0xff1c1c1c.toInt(), row * 50 + 20, row * 50 + 50)
    }

    @Test fun aMissingTwoRowBarStillFailsWeight() {
        val plain = bar(28)
        val marked = bar(130)
        val (a, b) = stems(plain, marked)
        assertEquals(14 * 102 / 227.0, b.mass - a.mass, 1e-9)
        assertTrue(1 - a.weight / b.weight > ParityGates.MAX_WEIGHT)
        assertEquals(b to a, stems(marked, plain))
    }

    @Test fun aCrossbarThickEnoughToLookLikePaperAddsWeightBetweenTheStems() {
        val plain = bar(28)
        for (height in 3..4) for (shade in listOf(130, 135, 142)) {
            val marked = bar(shade, height)
            val (a, b) = stems(plain, marked)
            assertEquals(13, a.width)
            assertEquals(a.width, b.width)
            assertEquals(7 * height * (shade - 28) / 227.0, b.mass - a.mass, 1e-9)
            assertEquals(b.mass / a.mass, b.weight / a.weight, 1e-9)
            assertTrue(1 - a.weight / b.weight > ParityGates.MAX_WEIGHT)
            assertEquals(b to a, stems(marked, plain))
        }
    }

    @Test fun aDetachedOrDimmerPatchBetweenTheStemsIsStillPaper() {
        val plain = bar(28)
        for (patch in listOf(bar(130, 3, 7..11), bar(130, 3, 6..11), bar(130, 3, 7..12), bar(96, 3))) {
            val (a, b) = stems(plain, patch)
            assertEquals(a.weight, b.weight, 1e-9)
            assertEquals(b to a, stems(patch, plain))
        }
    }

    @Test fun aTwoRowBarCanBeBrighterThanTheAdjacentFringe() {
        val faint = bar(130)
        val bright = bar(131)
        val (a, b) = stems(faint, bright)
        assertEquals(14 / 227.0, b.mass - a.mass, 1e-9)
        assertTrue(b.weight / a.weight - 1 in 0.0..0.001)
        assertEquals(b to a, stems(bright, faint))
    }

    @Test fun aLongerBarCannotLoseTheInkItSharesWithAShorterOne() {
        for (shade in listOf(130, 135)) {
            // At 135, leave a column of paper beside the darker fringe.
            val bar = if (shade == 130) 6..12 else 7..11
            fun crop(x: IntRange, dy: Int) = patch(x, (9 + dy)..(10 + dy), shade).apply {
                for (y in 0..19) fill(0xff1c1c1c.toInt(), y * 50 + 20, y * 50 + 50)
            }
            val long = crop(bar, 0)
            for (cut in 1..2) for (dy in -2..2) {
                for (x in listOf(bar.first + cut..bar.last, bar.first..bar.last - cut)) {
                    val short = crop(x, dy)
                    val (a, b) = stems(short, long)
                    assertEquals(2 * cut * (shade - 28) / 227.0, b.mass - a.mass, 1e-9)
                    assertTrue(b.weight / a.weight - 1 in 0.0..ParityGates.MAX_WEIGHT)
                    assertEquals(b to a, stems(long, short))
                }
            }
        }
    }

    @Test fun aHairlineClippedByTheStemBandLosesOnlyTheClippedRows() {
        fun crop(count: Int, top: Int, shade: Int) = patch(10..10, maxOf(2, top)..minOf(17, top + 11), shade).apply {
            for (row in 0..19) fill(0xff1c1c1c.toInt(), row * 50 + count * 10, row * 50 + 50)
        }
        for (count in 2..4) for (top in 2..6) {
            val original = crop(count, top, 141)
            for (dy in -3..3) for (shade in 141..142) {
                val shifted = crop(count, top + dy, shade)
                val visible = (top + dy..top + dy + 11).count { it in 2..17 }
                val (a, b) = stems(original, shifted)
                assertEquals((visible * (shade - 28) - 12 * (141 - 28)) / 227.0, b.mass - a.mass, 1e-9)
                assertTrue(kotlin.math.abs(b.weight / a.weight - 1) < ParityGates.MAX_WEIGHT)
                assertEquals(b to a, stems(shifted, original))
            }
        }
    }

    @Test fun matchingHairlinesCanStraddleHalfContrast() {
        fun crop(count: Int, shade: Int, bars: Int, dx: Int = 0, dy: Int = 0) = stemCrop(45).apply {
            for (row in 0..19) {
                val start = row * 50
                fill(0xff1c1c1c.toInt(), start + count * 10, start + 50)
                if (row - dy in 4..15) for (n in 1..bars) {
                    this[start + n * 10 + dx] = 0xff000000.toInt() or (shade * 0x10101)
                }
            }
        }
        for (count in 2..4) {
            val bars = if (count == 4) 2 else 1
            val faint = crop(count, 141, bars)
            for (dx in -2..2) for (dy in -2..2) for (shade in 141..142) {
                val bright = crop(count, shade, bars, dx, dy)
                val (a, b) = stems(faint, bright)
                assertEquals(12 * bars * (shade - 141) / 227.0, b.mass - a.mass, 1e-9)
                if (shade == 141) assertEquals(a.weight, b.weight, 1e-9)
                else assertTrue(b.weight / a.weight - 1 in 0.0..0.001)
                assertEquals(b to a, stems(bright, faint))
            }
        }
        val (light, heavy) = stems(crop(4, 130, 1), crop(4, 180, 1))
        assertEquals(0.0208, heavy.weight / light.weight - 1, 0.0001)
    }

    @Test fun aStemHeightPanelCannotHideHeavierStems() {
        checkPaper(patch(6..7, 2..17))
        checkPaper(patch(11..12, 2..17))
    }

    @Test fun aUniformGrayFringeAtTheCropBoundaryStillCounts() {
        val pixels = IntArray(51 * 20) { i ->
            when {
                i / 51 !in 2..17 -> 0xff1c1c1c.toInt()
                i % 51 in listOf(2, 34, 50) -> -1
                i % 51 in 48..49 -> 0xff828282.toInt()
                else -> 0xff1c1c1c.toInt()
            }
        }
        val result = requireNotNull(ParityGates.inkProfile(pixels, 51, 20, intArrayOf(0, 0, 49, 20), -1))
        assertEquals(47, result.width)
        assertEquals(32 + 16 * 102 / 227.0, result.mass, 1e-9)
    }

    @Test fun aSquareAtTheFringeShadeCannotHideHeavierStems() = checkPaper(patch(10..11, 4..5, 130))

    @Test fun aChipBrighterThanTheFringeCannotHideHeavierStems() {
        checkPaper(patch(10..12, 4..5, 135))
        checkPaper(patch(6..8, 4..5, 135))
    }

    @Test fun aShortBrightStrokeStillCountsWhenItIsTheOnlyDifference() {
        for ((x, shade) in listOf(10..11 to 130, 10..12 to 135, 6..8 to 135, 0..1 to 130, 36..38 to 135)) {
            val marked = patch(x, 4..5, shade)
            val plain = stemCrop(45)
            val (a, b) = stems(plain, marked)
            assertEquals(2 * x.count() * (shade - 28) / 227.0, b.mass - a.mass, 1e-9)
            assertEquals(b to a, stems(marked, plain))
        }
    }

    @Test fun aChipOnlyTwoRowsHighCannotHideHeavierStems() = checkPaper(patch(10..11, 4..5))
    @Test fun aPanelBesideAnAntialiasedEdgeLeavesTheEdgeInPlace() {
        // A one-column fill cannot borrow the stem's adjacent fringe as its counterpart.
        checkPaper(patch(6..6, 4..15))
        checkPaper(patch(12..12, 4..15))
        checkPaper(patch(6..7, 4..15))
        checkPaper(patch(6..7, 0..1))
        checkPaper(patch(11..12, 18..19))
        checkPaper(patch(11..12, 4..15))
    }

    @Test fun aStemSplitEvenlyBetweenTwoColumnsStillCounts() {
        val plain = stemCrop(45)
        for (shade in 130..141) {
            val (a, b) = stems(plain, patch(10..11, 4..15, shade))
            assertEquals(null, b.unjudged)
            assertEquals(a.mass + 24 * (shade - 28) / 227.0, b.mass, 1e-9)
            assertTrue(b.weight / a.weight - 1 > ParityGates.MAX_WEIGHT)
        }
    }

    @Test fun extraInkRunningTheLengthOfTheStemStillCounts() {
        for (x in listOf(6..7, 11..12)) {
            val (a, b) = stems(stemCrop(45), patch(x, 2..17))
            assertTrue(b.weight / a.weight - 1 > ParityGates.MAX_WEIGHT)
        }
    }

    @Test fun aDiagonalJoinToAStrokeKeepsTheInk() {
        val joined = patch(7..8, 4..15)
        joined[3 * 50 + 6] = -1
        val (a, b) = stems(stemCrop(45), joined)
        assertTrue(b.weight / a.weight - 1 > ParityGates.MAX_WEIGHT)
    }

    @Test fun lighterInkAndAMissingStemStillFail() {
        val panel = patch(10..10, 4..15)
        val missing = stemCrop(45).apply { for (row in 2..17) fill(this[0], row * 50 + 13, row * 50 + 16) }
        for (lighter in listOf(stemCrop(38), missing)) {
            val (a, b) = stems(panel, lighter)
            assertTrue(1 - b.weight / a.weight > ParityGates.MAX_WEIGHT)
        }
    }

    @Test fun flatPaperWithoutInkRetainsItsZeroWidth() {
        val empty = requireNotNull(ParityGates.inkProfile(IntArray(1000) { purple }, 50, 20, intArrayOf(0, 0, 50, 20), gold))
        assertEquals(0, empty.width)
        assertEquals(null, empty.unjudged)
    }

    @Test fun unrelatedCrossbarsDoNotMakeAFlatCropArtwork() {
        val paper = 0xff1c1c1c.toInt()
        val ink = 0xffe1e1e1.toInt()
        val pixels = IntArray(50 * 20) { paper }
        for (y in listOf(3, 5, 7, 9, 12)) for (x in 5..10) pixels[y * 50 + x] = 0xff7e7e7e.toInt()
        assertTrue(!LocalInk.textured(pixels, 50, ink, paper))
        for (y in 0..19) for (x in 20..22) pixels[y * 50 + x] = 0xff303030.toInt()
        assertTrue(LocalInk.textured(pixels, 50, ink, paper))
    }

    @Test fun tightGoldCropCannotSilentlyDisappear() {
        val pixels = IntArray(1000) { if (it % 50 < 38) gold else purple }
        val run = ParityGates.Run("Test", "Test", 1, intArrayOf(0, 0, 50, 20), 16.0, 400, gold)
        val (a, b) = requireNotNull(ParityGates.pairedProfiles(
            ParityGates.TextPair(run, run, emptyList()), pixels, 50, 20, pixels, 50, 20, 1f, listOf(run), listOf(run),
        ))
        assertEquals(a, b)
        assertEquals(38, requireNotNull(a).width)
        assertEquals(20.0, requireNotNull(a.localWeight), 1e-9)
    }

    @Test fun skyShadesCanTradePlacesAroundASecondRankedSun() =
        checkShadeSwap(0xff563446.toInt(), 0xff624056.toInt(), 0xffae9152.toInt(), 0xffffffff.toInt(), 0xffb0a0a8.toInt())

    @Test fun lightShadesCanTradePlacesAroundABlueBand() =
        checkShadeSwap(0xfffafafa.toInt(), 0xffe8e8e8.toInt(), 0xff4a90d9.toInt(), 0xff222222.toInt(), 0xff888888.toInt())

    @Test fun threeShadesUnderTheArtistStillExposeOnePixelOfExtraInk() =
        checkShadeSwap(purple, violet, 0xff332259.toInt(), gold, 0xff977669.toInt())

    @Test fun greenShadesUnderWhiteStemsStillExposeOnePixelOfExtraInk() =
        checkShadeSwap(0xff154824.toInt(), 0xff1b5030.toInt(), 0xff823941.toInt(), 0xffffffff.toInt(), 0xff91aa95.toInt())

    @Test fun crossbarRestorationNeverLowersValidLocalCoverage() {
        // #3466 review: local paper 28 beside stems (core 39, fringe 33) under a crop whose modal background is 31.
        // Restoring the crossbar with the crop-wide paper must never lower the local-paper-28 coverage already measured.
        fun gray(v: Int) = (0xff shl 24) or (v shl 16) or (v shl 8) or v
        val pixels = IntArray(50 * 20) { gray(31) }
        for (y in 2..6) {
            for (x in 0..19) pixels[y * 50 + x] = gray(28)
            for (x in listOf(4, 14)) pixels[y * 50 + x] = gray(39)
            for (x in listOf(3, 5, 13, 15)) pixels[y * 50 + x] = gray(33)
        }
        for (y in 3..5) for (x in 6..12) pixels[y * 50 + x] = gray(if (x % 2 == 0) 34 else 37)
        for (y in 15..19) for (x in 40..49) pixels[y * 50 + x] = gray(90)
        val p = requireNotNull(ParityGates.inkProfile(pixels, 50, 20, intArrayOf(0, 0, 50, 20), gray(39)))
        assertEquals(13, p.width)
        // Local paper 28 gives mass 33.0 over effective width 11 + 2 * (5 / 11) = 131 / 11 -> weight 2.770992 (not 2.577608 from paper 30).
        assertEquals(33.0 / (13 - 2 + 2.0 * (5.0 / 11.0)), requireNotNull(p.localWeight), 1e-6)
    }
}
