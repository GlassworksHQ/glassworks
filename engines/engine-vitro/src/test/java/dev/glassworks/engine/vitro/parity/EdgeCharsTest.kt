/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.device.ShownChars
import dev.glassworks.engine.vitro.device.VitroDump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3079: a character whose middle is within half a device px of the clip's edge, inside or out, on both engines, reads
 * either way ([ParityGates.sameButEdge]). Each run is read from its characters' middles as the dumps read them
 * ([ShownChars], [VitroDump.edgeChars]; lib/devicepage.mjs on the web), against the edge at 111.0 device px of Bubble's
 * name marquee at w150 (m-bubble-state-light-off).
 */
class EdgeCharsTest {
    private val name = "Kitchen Pendant"

    /** The name's middles, device px from its start: the "d" (char 11) at [d], the "n" before it at [n]. */
    private fun middles(d: Float, n: Float = 104f): FloatArray = FloatArray(name.length) { i ->
        when {
            i < 10 -> n - (10 - i) * 7f
            i == 10 -> n
            i == 11 -> d
            else -> d + (i - 11) * 7f
        }
    }

    /** One side's run, read as its dump reads it: shown, and the edges moved in and out by [ShownChars.EDGE]. */
    private fun read(mids: FloatArray, text: String = name, lines: Int = 1): ParityGates.Run {
        val edge = ShownChars.rightEdge(111, 111f)
        fun at(reach: Float) = buildString {
            for (i in text.indices) if (ShownChars.shows(mids[i], mids[i], -100, edge, reach)) append(text[i])
        }
        val shown = VitroDump.readable(at(0f))
        val edgeChars = VitroDump.edgeChars(shown, false, at(-ShownChars.EDGE), at(ShownChars.EDGE))
        return ParityGates.Run(shown, text, lines, null, 13.0, 600, inner = edgeChars?.first, outer = edgeChars?.second)
    }

    private fun problems(web: ParityGates.Run, vitro: ParityGates.Run) =
        ParityGates.matchTexts(listOf(web), listOf(vitro)).flatMap { it.problems }

    @Test
    fun theDOnTheEdgeReadsEitherWay() {
        // HA's page: the "d" at 111.024, just out. Vitro (Android's advances): 110.963, just in.
        val web = read(middles(111.024f))
        val vitro = read(middles(110.963f))
        assertEquals("Kitchen Pen", web.visible)
        assertEquals("Kitchen Pend", vitro.visible)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
        // And the other way round: the web shows it, Vitro doesn't.
        assertTrue(problems(vitro, web).isEmpty())
    }

    @Test
    fun aCharOnePxInsideStillFails() {
        val web = read(middles(111.024f))
        val vitro = read(middles(110f))
        assertEquals("Kitchen Pend", vitro.visible)
        assertTrue(problems(web, vitro).single().startsWith("shows other characters"))
    }

    @Test
    fun aCharOneOfTheEnginesLeavesOutStillFails() {
        val web = read(middles(111.024f))
        // The "n" before the "d" a px past the edge: Vitro shows "Kitchen Pe".
        val cut = read(middles(d = 113f, n = 112f))
        assertEquals("Kitchen Pe", cut.visible)
        assertTrue(problems(web, cut).single().startsWith("shows other characters"))
        // A char missing from what Vitro draws, far from the edge.
        val missing = read(middles(110.963f), text = "Kitchen Pndant!")
        assertTrue(problems(web, missing).isNotEmpty())
    }

    @Test
    fun theEdgeIsHalfADevicePxEitherSide() {
        // 0.4 px out on the web and 0.4 px in on Vitro: both on the edge.
        assertTrue(problems(read(middles(111.4f)), read(middles(110.6f))).isEmpty())
        // 0.6 px in on Vitro: not on the edge there, so it must show on the web too.
        assertTrue(problems(read(middles(111.024f)), read(middles(110.4f))).isNotEmpty())
        // 0.6 px out on the web: not on the edge there, so Vitro must leave it out too.
        assertTrue(problems(read(middles(111.6f)), read(middles(110.963f))).isNotEmpty())
    }

    @Test
    fun aMiddleExactlyHalfAPxInsideIsOnTheEdge() {
        // The "d" exactly 0.5 device px inside on Vitro, just out on the web: on the edge both ways, as 0.5 px out is.
        val web = read(middles(111.024f))
        val vitro = read(middles(110.5f))
        assertEquals("Kitchen Pend", vitro.visible)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isEmpty())
    }

    @Test
    fun anEdgeCharOnAnotherLineCountStillFails() {
        // The same edge-only difference, but Vitro lays the name out on two lines where the web has one.
        val web = read(middles(111.024f))
        val vitro = read(middles(110.963f), lines = 2)
        assertTrue(problems(web, vitro).toString(), problems(web, vitro).isNotEmpty())
    }

    @Test
    fun aVitroRunAnotherWebRunClaimedPartOfIsNotExcused() {
        // A web "Kitchen" claims that word inside Vitro's "Kitchen Pend"; the web's "Kitchen Pen" can't then pass the
        // edge rule on the same Vitro run, whose "Kitchen" it no longer has.
        val web = read(middles(111.024f))
        val vitro = read(middles(110.963f))
        val word = ParityGates.Run("Kitchen", "Kitchen", 1, null, 13.0, 600)
        val problems = ParityGates.matchTexts(listOf(word, web), listOf(vitro)).flatMap { it.problems }
        assertTrue(problems.toString(), problems.isNotEmpty())
    }
}
