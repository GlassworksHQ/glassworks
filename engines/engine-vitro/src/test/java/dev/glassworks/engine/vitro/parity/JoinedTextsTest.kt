/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The lines HA draws in several texts and Vitro in one, as the device report measures them (#4409). */
class JoinedTextsTest {
    private fun run(text: String, x: Int, w: Int, y: Int = 100, size: Double = 14.0, weight: Int = 400, color: Int = WHITE, lines: Int = 1, h: Int = 26) =
        ParityGates.Run(text, text, lines, intArrayOf(x, y, w, h), size, weight, color)

    private fun lines(vitro: ParityGates.Run, vararg web: ParityGates.Run) = JoinedTexts.of(ParityGates.matchTexts(web.toList(), listOf(vitro)), web.toList())

    @Test
    fun piecesOfALineBecomeTheLine() {
        val vitro = run("Open · 75%", 40, 104)
        val got = lines(vitro, run("Open", 40, 50), run("·", 95, 6), run("75%", 106, 38))
        val pair = got.pairs.single()
        assertSame(vitro, pair.vitro)
        assertEquals("Open · 75%", pair.web.visible)
        assertEquals(listOf(40, 100, 104, 26), pair.web.box!!.toList())
        assertEquals(true, ParityGates.samePairedText(pair))
        assertEquals("the pieces aren't neighbours of their own line", listOf(pair.web), got.runs)
    }

    /** A right-to-left line's pieces stand from the right, and an arrow's box is taller than its line's. */
    @Test
    fun aRightToLeftLineAndATallerPieceJoin() {
        val got = lines(run("Front Door→Closed", 40, 190), run("Front Door", 40, 99), run("→", 142, 21, y = 97, h = 30), run("Closed", 166, 64))
        assertEquals(listOf(40, 97, 190, 30), got.pairs.single().web.box!!.toList())
        // As the page has them, the first at the right.
        assertEquals("מופעל · 42%", lines(run("מופעל · 42%", 40, 100), run("מופעל", 94, 46), run("·", 84, 6), run("42%", 40, 40)).pairs.single().web.visible)
    }

    /** The same words in another order aren't the same line. */
    @Test
    fun aLineInAnotherOrderStays() {
        assertEquals(3, lines(run("75% · Open", 40, 104), run("Open", 40, 50), run("·", 95, 6), run("75%", 106, 38)).runs.size)
        assertEquals(3, lines(run("42% · מופעל", 40, 100), run("מופעל", 94, 46), run("·", 84, 6), run("42%", 40, 40)).runs.size)
    }

    /** A line in another color is measured and its color told; one a few levels off isn't worth a word. */
    @Test
    fun aLineInAnotherColorIsTold() {
        fun colors(color: Int) = lines(run("Open 75%", 40, 104, color = color), run("Open", 40, 50), run("75%", 106, 38)).also { assertEquals(1, it.runs.size) }.colors
        assertEquals(listOf("color reported otherwise: “Open 75%” web #ffffff, Vitro #ff0000"), colors(-0x10000))
        assertEquals(emptyList<String>(), colors(-0x0a0a0b))
    }

    /** Another text of the card stays as it is, and so does every line that isn't made up of its pieces. */
    @Test
    fun whatIsntOneLineStays() {
        val name = run("Garage", 40, 80, y = 60)
        val web = listOf(name, run("Open", 40, 50), run("75%", 106, 38))
        val kept = JoinedTexts.of(ParityGates.matchTexts(web, listOf(run("Garage", 40, 80, y = 60), run("Open · 75%", 40, 104))), web)
        assertEquals("the dot is missing", web, kept.runs)
        fun stays(second: ParityGates.Run, vitro: ParityGates.Run = run("Open 75%", 40, 104)) = assertEquals(2, lines(vitro, run("Open", 40, 50), second).runs.size)
        stays(run("75%", 106, 38, y = 126))
        stays(run("75%", 106, 38, size = 12.0))
        stays(run("75%", 106, 38, color = GREY))
        stays(run("75%", 106, 38, lines = 2))
        stays(run("75%", 106, 38), run("Open 75%", 40, 104, lines = 2))
        assertEquals("a bold piece is the ink's to judge", 1, lines(run("Open 75%", 40, 104), run("Open", 40, 50), run("75%", 106, 38, weight = 700)).runs.size)
    }

    private companion object {
        const val WHITE = -0x1
        const val GREY = -0x7f7f80
    }
}
