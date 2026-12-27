/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the lamp's line throws up the glass, as numbers. */
class UplightThrowTest {
    private val amber = LampLight(0xfffbbf6b.toInt(), 0xfff08a5d.toInt())
    private fun ByteArray.at(x: Int, y: Int, w: Int, c: Int) = this[(y * w + x) * 4 + c].toInt() and 255

    @Test fun itIsBrightestAtTheLineAndEndsBeforeThePictureDoes() {
        val t = UplightThrow(1075f, 461f, 19f, under = false, thick = 3.5f, light = amber)
        val w = 269; val h = 120
        val px = t.bake(w, h)
        val line = (461f / 480f * h).toInt()
        val peak = px.at(w / 2, line, w, 3)
        assertTrue("$peak", peak > 210)
        for (y in 0 until line - 8 step 4) assertTrue("weaker further up, row $y", px.at(w / 2, y, w, 3) <= px.at(w / 2, y + 8, w, 3) + 2)
        for (x in 0 until w) assertTrue("nothing at the top", px.at(x, 0, w, 3) <= 3)
        for (y in 0 until h) { assertTrue("nor on the left", px.at(0, y, w, 3) <= 3); assertTrue("nor on the right", px.at(w - 1, y, w, 3) <= 8) }
        for (i in px.indices step 4) for (c in 0..2) assertTrue("no color without its light", (px[i + c].toInt() and 255) <= (px[i + 3].toInt() and 255))
    }

    /** Under a stack in the middle of the glass a little falls below the line too, and it's gone before the words. */
    @Test fun aLittleFallsBelowALineThatHangs() {
        val t = UplightThrow(582f, 171f, 92f, under = true, thick = 3f, light = amber)
        val w = 146; val h = 66
        val px = t.bake(w, h)
        val line = (171f / 263f * h).toInt()
        assertTrue(px.at(w / 2, line + 2, w, 3) > 120)
        assertTrue("it's shorter than above", px.at(w / 2, line + 8, w, 3) < px.at(w / 2, line - 8, w, 3) / 2)
        for (x in 0 until w) assertTrue(px.at(x, h - 1, w, 3) <= 2)
    }

    @Test fun onATallTabletTheLightFadesBeforeTheWords() {
        val tall = UplightThrow(1508f, 855f, 150f, under = true, thick = 4.9f, light = amber, fallBelow = 5.2f)
        val w = 151
        val h = 201
        val words = 182 // 56 dp below the lamp
        assertTrue(tall.bake(w, h).at(w / 2, words, w, 3) < tall.copy(fallBelow = 4.6f).bake(w, h).at(w / 2, words, w, 3))
    }

    @Test fun colorsFarApartNeverMeetInTheLamp() {
        val home = UplightThrow.colors(0xfffbbf6b.toInt(), 0xfff08a5d.toInt(), 0xff2dd4bf.toInt())
        assertEquals("the first is the lamp's", 0xfffbbf6b.toInt(), home.a)
        val (r, g, b) = Triple(home.b shr 16 and 255, home.b shr 8 and 255, home.b and 255)
        assertTrue("further out it's the same, deeper: $r $g $b", r > g && g > b && r >= 230)
        val near = UplightThrow.colors(0xfffbbf6b.toInt(), 0xfff08a5d.toInt(), 0xfff08a5d.toInt())
        assertEquals("near ones both show", 0xfff08a5d.toInt(), near.b)
    }

    @Test fun aPaleHomesLampStaysPale() {
        val pale = UplightThrow.colors(0xfff5e6c8.toInt(), 0xffe8d5b5.toInt(), 0xffc9dde8.toInt()).a
        val low = minOf(pale shr 16 and 255, pale shr 8 and 255, pale and 255)
        assertTrue("$low", low > 130)
        val white = 0xfffafaf8.toInt()
        assertEquals("white is white", white, UplightThrow.colors(white, white, white).a)
    }
}
