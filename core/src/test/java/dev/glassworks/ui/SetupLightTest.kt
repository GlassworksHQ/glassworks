/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import dev.glassworks.theme.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The light of someone's theme in setup, and the icons that are lit in it (#1878). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupLightTest {
    @Test fun aThemesTwoColorsAreItsLight() {
        val l = SetupLight.of("#fbbf6b", "rgb(45, 212, 191)")!!
        assertEquals(0xFFFBBF6B.toInt(), l.a)
        assertEquals(0xFF2DD4BF.toInt(), l.b)
        assertEquals(0xFFFF0000.toInt(), SetupLight.of("#f00", null)!!.b)
        assertEquals(0xFF38BDF8.toInt(), SetupLight.of("#38BDF8ff", null)!!.a)
    }

    /** Gray, near black, a variable or nothing: the brand's light stays. */
    @Test fun whatCantGlowIsNoLight() {
        for (c in listOf(null, "", "var(--accent-color)", "#444444", "#101820", "#e0e0e0", "red", "#12345")) assertNull("$c", SetupLight.of(c, c))
        assertEquals("one that glows is enough", 0xFF2DD4BF.toInt(), SetupLight.of("#222", "#2dd4bf")!!.a)
    }

    private fun hueDelta(a: Int, b: Int): Float =
        Math.abs(UplightMath.hue(a) - UplightMath.hue(b)).let { minOf(it, 360f - it) }

    /** Every named theme (including Aurora, 82° apart) and Custom opposite hues keep both lights verbatim in forOverlay. */
    @Test fun forOverlayPreservesNamedAndCustomPairsWithoutHarmonizing() {
        for (theme in Themes.ALL) {
            for (palette in listOf(theme.dark, theme.light)) {
                val lamp = LampLight.forOverlay(palette)
                if (theme == Themes.GRAPHITE) {
                    assertEquals("${theme.id} gray becomes NEUTRAL", LampLight.NEUTRAL, lamp)
                } else {
                    assertEquals("${theme.id} full gain", 1f, lamp.gain, 0.001f)
                    assertTrue("${theme.id} keeps light a hue: ${Themes.hex(palette.a)} -> ${Themes.hex(lamp.a)}", hueDelta(palette.a, lamp.a) < 5f)
                    assertTrue("${theme.id} keeps light b hue: ${Themes.hex(palette.b)} -> ${Themes.hex(lamp.b)}", hueDelta(palette.b, lamp.b) < 5f)
                    assertTrue("${theme.id} light a meets 3:1", Themes.contrast(lamp.a, palette.ground) >= 3.0)
                    assertTrue("${theme.id} light b meets 3:1", Themes.contrast(lamp.b, palette.ground) >= 3.0)
                }
            }
        }

        // Aurora dark specifically keeps both its teal (~171°) and violet (~252°), over the old 70° cutoff.
        val aurora = LampLight.forOverlay(Themes.AURORA.dark)
        assertTrue("Aurora keeps teal + violet apart (${hueDelta(aurora.a, aurora.b)}°)", hueDelta(aurora.a, aurora.b) > 75f)

        // Custom opposite hues (blue + orange) keep both hues verbatim on dark and light grounds.
        for (ground in listOf(0xff111111.toInt(), 0xfffafafa.toInt())) {
            val customOpposite = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), ground)
            val lamp = LampLight.forOverlay(customOpposite)
            assertTrue("Custom keeps blue hue", hueDelta(customOpposite.a, lamp.a) < 5f)
            assertTrue("Custom keeps orange hue", hueDelta(customOpposite.b, lamp.b) < 5f)
            assertTrue("Custom meets 3:1 a", Themes.contrast(lamp.a, ground) >= 3.0)
            assertTrue("Custom meets 3:1 b", Themes.contrast(lamp.b, ground) >= 3.0)
        }
    }

    /** Gray homes become NEUTRAL white, too-dark primaries still let a chosen accent glow, and SetupLight.forHome shares Themes.haLights. */
    @Test fun overlayLampNeutralForGrayAndSetupLightForHomeSharesHaRule() {
        val gray = Themes.Palette(0xffe4e4e7.toInt(), 0xffa1a1aa.toInt(), 0xff101012.toInt())
        assertNull("setup itself stays null", SetupLight.of("#e4e4e7", "#a1a1aa"))
        assertEquals(LampLight.NEUTRAL, LampLight.forOverlay(gray))
        assertEquals(LampLight.NEUTRAL, LampLight.forOverlay(Themes.HA_NEUTRAL_DARK))
        assertEquals(LampLight.NEUTRAL, LampLight.forOverlay(Themes.HA_NEUTRAL_LIGHT))

        // Untouched HA blue + orange derives a +35° blue neighbor for both overlays and SetupLight.forHome.
        val stockBlue = 0xff009ac7.toInt()
        val stockOrange = 0xffff9800.toInt()
        val expectedB = Themes.haLights(stockBlue, stockOrange, accentChosen = false).second
        val setupUntouched = SetupLight.forHome(stockBlue, stockOrange, accentChosen = false)!!
        assertEquals(stockBlue, setupUntouched.a)
        assertEquals(expectedB, setupUntouched.b)
        assertNotEquals(stockOrange, setupUntouched.b)

        // Picked green + violet, picked equal-to-primary, and picked stock orange all stay verbatim in SetupLight.forHome.
        val green = 0xff2e9e5b.toInt()
        val violet = 0xff7c3aed.toInt()
        assertEquals(green, SetupLight.forHome(green, violet, accentChosen = true)!!.a)
        assertEquals(violet, SetupLight.forHome(green, violet, accentChosen = true)!!.b)
        assertEquals(green, SetupLight.forHome(green, green, accentChosen = true)!!.b)
        assertEquals(stockOrange, SetupLight.forHome(stockBlue, stockOrange, accentChosen = true)!!.b)

        // Gray primary with untouched stock orange stays null in SetupLight.forHome (never flashes stock orange).
        assertNull(SetupLight.forHome(0xff8e8e93.toInt(), stockOrange, accentChosen = false))

        // A primary too dark to glow with an explicitly chosen accent lights the lamp with the chosen accent.
        val navy = Themes.Palette(0xff000060.toInt(), stockOrange, 0xff111111.toInt())
        val navyLamp = LampLight.forOverlay(Themes.haPalette(navy, accentChosen = true))
        assertEquals("the lamp is the accent's orange", navy.b, navyLamp.a)
        assertEquals(navy.b, navyLamp.b)
    }

    private fun hsv(c: Int) = FloatArray(3).also { android.graphics.Color.colorToHSV(c, it) }

    /** Two colors that are far apart make no mud between them, and two that are near mix as ever. */
    @Test fun theMiddleKeepsItsColor() {
        val blue = 0xFF03A9F4.toInt(); val orange = 0xFFFF9800.toInt()
        for ((name, a, b) in listOf(Triple("amber and teal", 0xFFFBBF6B.toInt(), 0xFF2DD4BF.toInt()), Triple("Home Assistant's own", blue, orange),
            Triple("red and cyan", 0xFFF44336.toInt(), 0xFF00BCD4.toInt()))) {
            val m = SetupLight.middle(a, b)
            assertTrue("$name: ${hsv(m)[1]} of ${hsv(a)[1]}", hsv(m)[1] >= hsv(a)[1])
            assertTrue("$name stays near its first color", Math.abs(hsv(m)[0] - hsv(a)[0]).let { minOf(it, 360 - it) } < 25)
        }
        val violet = 0xFF7C4DFF.toInt()
        assertEquals("near ones mix", SetupLight.mix(blue, violet, .5f), SetupLight.middle(blue, violet))
        val gray = 0xFF9E9E9E.toInt()
        assertEquals("grays as before", SetupLight.mix(gray, 0xFFB0B0B0.toInt(), .5f), SetupLight.middle(gray, 0xFFB0B0B0.toInt()))
        assertNull("and two of them make no light", SetupLight.of("#9e9e9e", "#b0b0b0"))
    }

    /** Turning the second color all the way round, the middle never jumps. */
    @Test fun theMiddleNeverJumps() {
        val a = 0xFF03A9F4.toInt()
        var was: Int? = null
        for (hue in 0..360) {
            val now = SetupLight.middle(a, android.graphics.Color.HSVToColor(floatArrayOf(hue % 360f, .8f, 1f)))
            was?.let { w -> for (s in listOf(16, 8, 0)) assertTrue("at $hue", Math.abs((now shr s and 255) - (w shr s and 255)) <= 14) }
            was = now
        }
    }

    /** Whatever the home, setup's wide light stays within its limit with that middle. */
    @Test fun theLightStaysWithinItsLimit() {
        for ((p, q) in listOf("#fbbf6b" to "#2dd4bf", "#03a9f4" to "#ff9800", "#03a9f4" to "#7c4dff", "#f44336" to "#00bcd4")) {
            val l = SetupLight.of(p, q)!!
            val wash = UplightMath.setup(960f, 480f, home = LampLight(l.a, l.b), middle = l.middle)
            val px = wash.bake(240, 120)
            var most = 0f
            for (i in px.indices step 4) most = maxOf(most, LitGlass.luminance(android.graphics.Color.rgb(px[i].toInt() and 255, px[i + 1].toInt() and 255, px[i + 2].toInt() and 255)))
            assertTrue("$p and $q: $most of ${wash.limit}", most <= wash.limit!!.toFloat() + .004f)
        }
    }

    @Test fun everyIconIsALineInsideItsGrid() {
        for (i in LineIcon.entries) {
            val d = i.drawable(0)
            d.bounds = Rect(0, 0, 240, 240)
            val path = LineIcon.Tinted::class.java.getDeclaredField("fitted").apply { isAccessible = true }.get(d) as Path
            val lines = PathMeasure(path, false)
            var length = 0f
            val at = FloatArray(2)
            do {
                // The line itself, every pixel of it: a curve's handles may lie outside the grid.
                for (px in 0..lines.length.toInt()) {
                    lines.getPosTan(px.toFloat(), at, null)
                    assertTrue("$i at ${at.toList()}", at.all { it in 25f..215f })
                }
                length += lines.length
            } while (lines.nextContour())
            assertTrue("$i has lines, $length long", length > 100f)
        }
    }
}
