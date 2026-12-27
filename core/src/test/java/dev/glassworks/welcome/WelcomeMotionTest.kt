/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import dev.glassworks.setup.LoadingOverlay
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The welcome's moves as numbers: they start where the boot stands and end as the mark, on every screen. */
class WelcomeMotionTest {
    private val screens = listOf(960f to 480f, 480f to 480f, 1280f to 800f, 500f to 889f, 360f to 800f)
    private fun layout(w: Float, h: Float) = WelcomeShow.Layout(w, h, WelcomeShow.Spot(w / 2, h * 0.37f, 1.25f), WelcomeShow.Spot(w / 2, h * 0.33f, 1.86f), WelcomeShow.Spot(w / 4, h / 2, 1.9f))

    /** Piece [i]'s number [k]: 0 to 2 its middle, 3 to 8 its two edges, then what it's made of. */
    private fun WelcomeShow.at(i: Int, k: Int) = pieces[i * WelcomeShow.FLOATS + k]

    /** The first moment is the boot's last picture: three plates, each as high over its place as the boot left it, dead still. */
    @Test fun itStartsWhereTheBootStands() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f); at(start) }
        assertEquals(3, m.count)
        assertEquals(480f, m.cx, 0f)
        for (n in 0..2) { // back to front: the lowest first
            val i = 2 - n
            assertEquals("plate $i", -((1 - i) * 19f + LoadingOverlay.BOOT_LIFTS[i]) * 1.25f, m.at(n, 1), 0.02f)
            assertEquals("front on to the light, no depth", 0.866f * 30f * 1.25f, m.at(n, 3), 0.02f)
        }
        val still = FloatArray(3) { m.at(it, 1) }
        m.at(m.start + 0.016f)
        for (n in 0..2) assertEquals("it sets off slowly", still[n], m.at(n, 1), 0.02f)
        for (k in 0..3) assertEquals("no ring yet", 0f, m.rings[k * 4 + 3], 0f)
        assertEquals("nor light", 0f, m.lit.sum() + m.flare + m.flash, 0f)
    }

    /** It never jumps: from one frame to the next no whole plate moves further than an eye takes for a move. */
    @Test fun theStackDrawsBreathWithoutAJump() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f); at(start) }
        var last = FloatArray(3) { m.at(it, 1) }
        for (f in 1..70) { // up to just before the burst
            m.at(m.start + f / 50f)
            val glass = (0 until m.count).filter { m.at(it, 13) >= 0f }
            val now = FloatArray(3) { m.at(glass[it], 1) }
            for (n in 0..2) assertTrue("frame $f: ${last[n]} to ${now[n]}", abs(now[n] - last[n]) < 2.5f)
            last = now
        }
    }

    @Test fun itEndsAsTheMark() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f); at(5.6f) }
        val plates = (0 until m.count).filter { m.at(it, 13) == 0.3f && m.at(it, 19) == 1f }
        assertEquals("three whole plates", 3, plates.size)
        assertEquals(480f, m.cx, 0.1f)
        assertEquals(480f * 0.33f, m.cy, 0.1f)
    }

    /** The three are whole at the same moment, right where their tiles were, and then only open up, once. */
    @Test fun allThreeLockAtOnce() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f); at(WelcomeMotion.LOCK - 0.001f) }
        fun whole() = (0 until m.count).filter { m.at(it, 13) == 0.3f && m.at(it, 19) == 1f }.map { m.at(it, 1) }.sorted()
        val tiles = (0 until m.count).filter { m.at(it, 19) == 0.25f }
        assertEquals("none before", emptyList<Float>(), whole())
        assertEquals(48, tiles.size)
        assertEquals("and the tiles are plates by then", 1f, m.merge, 0.01f)
        val stood = tiles.map { m.at(it, 1) }.average()
        m.at(WelcomeMotion.LOCK)
        assertEquals(3, whole().size)
        assertEquals("nothing jumps", stood, whole().average(), 0.5)
        var apart = whole().let { it[2] - it[0] }
        for (f in 1..60) {
            m.at(WelcomeMotion.LOCK + f / 60f)
            val now = whole().let { it[2] - it[0] }
            assertTrue("$f: $now after $apart", now >= apart - 0.35f) // the slow float has begun by then
            apart = now
        }
        assertEquals(38f * 1.86f, apart, 3f)
    }

    /** "Get started": the light runs out of one plate after the other, the top one first, and their outlines go along. */
    @Test fun theWayOutEndsAsTheNextScenesOutlines() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f); at(8f, 0.12f) }
        fun kinds() = (0 until m.count).filter { m.at(it, 13) == 0.3f && m.at(it, 19) == 1f }.map { m.at(it, 20) }
        assertTrue("some half empty: ${kinds()}", kinds().any { it > WelcomeMotion.RUNS_OUT && it < 3f })
        m.at(8f, 0.86f)
        assertEquals(240f, m.cx, 0.01f)
        assertEquals(240f, m.cy, 0.01f)
        assertEquals("three outlines, whole, and no glass", List(3) { WelcomeMotion.EMPTIES - 1f }, kinds())
    }

    /** The one on top is drawn last, also where all three lie equally near. */
    @Test fun thePlatesLieOnEachOther() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f); at(8f, 0.8f) }
        val y = (0 until m.count).filter { m.at(it, 13) == 0.3f && m.at(it, 19) == 1f }.map { m.at(it, 1) }
        assertEquals(y.sortedDescending(), y)
    }

    /** The three panes lean after a finger, to either side, and stay where they stand. */
    @Test fun thePanesLeanAfterAFinger() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f); at(8f) }
        fun edge(k: Int) = (0 until m.count).first { m.at(it, 13) == 0.3f && m.at(it, 19) == 1f }.let { m.at(it, k) }
        val width = edge(3); val high = edge(4); val x = m.cx; val y = m.cy
        m.leanX = 1f; m.at(8f)
        val right = edge(3)
        assertTrue("$width to $right", abs(right - width) > 3f)
        m.leanX = -1f; m.at(8f)
        assertTrue("the other way", (edge(3) - width) * (right - width) < 0f)
        m.leanX = 0f; m.leanY = 1f; m.at(8f)
        assertTrue("up and down too", abs(edge(4) - high) > 3f)
        assertEquals(x, m.cx, 0f); assertEquals(y, m.cy, 0f)
    }

    /** One light runs over the plates, once, from one corner to the other, once the last one has landed. */
    @Test fun oneLightRunsOverIt() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f) }
        var last = -9f
        for (f in 0..600) {
            m.at(m.start + f / 60f)
            if (m.start + f / 60f < WelcomeMotion.LOCK) { assertEquals("before", -9f, m.sweep, 0f); continue }
            assertTrue("only on: ${m.sweep} after $last", m.sweep >= last)
            last = m.sweep
        }
        assertTrue("past the other corner: $last", last > 1.5f)
    }

    /** Every moment on every screen at every level: only numbers, and never more pieces than there's room for. */
    @Test fun everyMomentIsDrawable() {
        for ((w, h) in screens) for (l in WelcomeLevel.entries) {
            val m = WelcomeMotion().apply { layout = layout(w, h); level = l }
            var most = 0
            for (f in 0..420) {
                val t = m.start + f / 60f
                m.at(t, if (t > 6f) t - 6f else -1f)
                most = maxOf(most, m.count)
                for (k in 0 until m.count * WelcomeShow.FLOATS) assertTrue("$l $w x $h at $t: number $k is ${m.pieces[k]}", m.pieces[k].isFinite())
                assertTrue((m.rings + m.lights + m.lit).all { it.isFinite() })
                for (r in 0..3) assertTrue("$l at $t: the picture is divided by ring $r's width", m.rings[r * 4 + 1] > 0f)
            }
            assertTrue("$l: $most", most in 40..WelcomeShow.MOST)
        }
    }

    /** The same moment is the same picture, whatever came before it. */
    @Test fun aMomentIsAMoment() {
        val a = WelcomeMotion().apply { at(3f) }
        val b = WelcomeMotion().apply { for (f in 0..400) at(start + f / 60f); at(3f) }
        assertEquals(a.count, b.count)
        for (k in 0 until a.count * WelcomeShow.FLOATS) assertEquals("$k", a.pieces[k], b.pieces[k], 0f)
    }

    /** The corners' light is the burst's: once the stack is whole there's the lamp under it, and what's behind the picture shows. */
    @Test fun theCornersGoOutAndTheLampShowsThrough() {
        val m = WelcomeMotion().apply { layout = layout(960f, 480f) }
        m.at(WelcomeMotion.HANG)
        assertEquals("nothing shows through while it flies", 0f, m.through, 0f)
        assertTrue("the corners are lit, ${m.lit.toList()}", m.lit[0] > .24f && m.lit[1] > .25f)
        m.at(WelcomeMotion.LAMP)
        assertEquals("the lamp comes on behind a picture that lets it through", 1f, m.through, 0f)
        m.at(WelcomeMotion.LOCK + .7f)
        assertTrue("only what's left of the burst, ${m.lit.toList()}", m.lit[0] < .005f && m.lit[1] < .005f)
        m.at(12f, .5f)
        assertEquals("also on its way out", 1f, m.through, 0f)
    }
}
