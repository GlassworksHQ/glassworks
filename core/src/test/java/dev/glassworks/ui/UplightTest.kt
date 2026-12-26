/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import dev.glassworks.theme.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The baked light ([UplightMath]): where it is, its colours, and a picture Android can draw. */
class UplightTest {
    private val w = 330
    private val h = 306
    private val math = UplightMath()
    private fun at(x: Float, y: Float) = FloatArray(4).also { math.colorAt((x * (w - 1)).toInt(), (y * (h - 1)).toInt(), w, h, it) }

    @Test fun itIsBrightestAtTheFootAndGoneAtTheTopAndSides() {
        assertTrue(at(0.5f, 1f)[3] > 0.95f)
        assertTrue(at(0.5f, 0.5f)[3] in 0.1f..0.7f)
        for ((x, y) in listOf(0f to 0f, 0.5f to 0f, 1f to 0f, 0f to 0.5f, 1f to 0.5f)) assertEquals("at $x, $y", 0f, at(x, y)[3], 0.02f)
    }

    @Test fun itClimbsWithoutASingleStepBack() {
        var last = Float.MAX_VALUE
        for (y in h - 1 downTo 0) {
            val a = FloatArray(4).also { math.colorAt(w / 2, y, w, h, it) }[3]
            assertTrue("at row $y", a <= last + 1e-4f)
            last = a
        }
    }

    @Test fun skyLeansLeftAndVioletRight() {
        val left = at(0.2f, 0.8f)
        val right = at(0.8f, 0.8f)
        assertTrue("red over alpha: violet has more", left[0] / left[3] < right[0] / right[3])
    }

    @Test fun aThemesLightIsItsOwn() {
        assertEquals(LampLight.GLASSWORKS, LampLight.of(Themes.GLASSWORKS))
        val dune = FloatArray(4).also { UplightMath(LampLight.of(Themes.DUNE)).colorAt(w / 2, h * 3 / 4, w, h, it) }
        assertTrue("warm: more red than blue", dune[0] > dune[2])
    }

    @Test fun everyThemeGlowsOnNight() {
        val night = Themes.GLASSWORKS.dark.ground
        val dark = Themes.ha(Themes.Palette(0xff101030.toInt(), 0xff000000.toInt(), 0xffffffff.toInt()))
        for (t in Themes.ALL + dark) {
            val l = LampLight.of(t)
            assertTrue(t.name, Themes.contrast(l.a, night) >= 3.0 && Themes.contrast(l.b, night) >= 3.0)
            assertTrue("${t.name}'s ink", Themes.contrast(l.ink, night) >= 4.5)
        }
    }

    @Test fun colourNeverExceedsAlpha() {
        val px = math.bake(w, h)
        assertEquals(w * h * 4, px.size)
        for (i in px.indices step 4) {
            val a = px[i + 3].toInt() and 0xFF
            for (c in 0..2) assertTrue((px[i + c].toInt() and 0xFF) <= a)
        }
    }
}
