/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import org.junit.Assert.assertEquals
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

    /** For overlays, white/gray homes become a soft neutral white lamp, opposite hues harmonize without mud, and close/equal hues stay unchanged. */
    @Test fun overlayLampFallsBackToNeutralWhiteOnGrayHomesAndGuardsOppositeHues() {
        val gray = dev.glassworks.theme.Themes.Palette(0xffe4e4e7.toInt(), 0xffa1a1aa.toInt(), 0xff101012.toInt())
        assertNull("setup itself stays null", SetupLight.of("#e4e4e7", "#a1a1aa"))
        assertEquals("gray palette unchanged by harmonizeOverlay", gray, LampLight.harmonizeOverlay(gray))
        assertEquals(LampLight.NEUTRAL, LampLight.forOverlay(gray))
        assertEquals(LampLight.NEUTRAL, LampLight.forOverlay(dev.glassworks.theme.Themes.HA_NEUTRAL_DARK))
        assertEquals(LampLight.NEUTRAL, LampLight.forOverlay(dev.glassworks.theme.Themes.HA_NEUTRAL_LIGHT))

        // Plain HA blue + orange (dark and light): stays in blue family, 50% mix keeps high saturation (no gray mud),
        // second light reaches 3:1 on light ground, and forOverlay produces the same two colors as harmonizeOverlay.
        for (ground in listOf(0xff111111.toInt(), 0xfffafafa.toInt())) {
            val raw = dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), ground)
            val harmonized = LampLight.harmonizeOverlay(raw)
            assertEquals(raw.a, harmonized.a)
            assertTrue("blue stays blue", Math.abs(UplightMath.hue(harmonized.a) - UplightMath.hue(harmonized.b)) < 35f)
            val mid = dev.glassworks.theme.Themes.mix(harmonized.a, harmonized.b, 0.5f)
            assertTrue("50% mix stays saturated (no mud): ${hsv(mid)[1]}", hsv(mid)[1] >= 0.7f)
            if (!harmonized.darkGround) {
                assertTrue("second light reaches 3:1 on light ground", dev.glassworks.theme.Themes.contrast(harmonized.b, harmonized.ground) >= 3.0)
            }
            val lamp = LampLight.forOverlay(dev.glassworks.theme.Themes.Palette(harmonized.a, harmonized.b, dev.glassworks.theme.Themes.GLASSWORKS.dark.ground))
            assertEquals(1f, lamp.gain, 0.001f)
            assertEquals("Appearance lamp matches overlay light a", harmonized.a, lamp.a)
            assertEquals("Appearance lamp matches overlay light b", harmonized.b, lamp.b)
        }

        // Pale cyan + orange on a light ground: harmonized second light still reaches 3:1 against the light ground.
        val paleLight = dev.glassworks.theme.Themes.Palette(0xff7dd3fc.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        val paleHarmonized = LampLight.harmonizeOverlay(paleLight)
        assertTrue("pale light second reaches 3:1", dev.glassworks.theme.Themes.contrast(paleHarmonized.b, paleHarmonized.ground) >= 3.0)

        // A primary too dark to glow has nothing to mix into mud: the accent stays, and the lamp is lit with it.
        val navy = dev.glassworks.theme.Themes.Palette(0xff000060.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        assertEquals(navy, LampLight.harmonizeOverlay(navy))
        val navyLamp = LampLight.forOverlay(LampLight.harmonizeOverlay(navy))
        assertEquals("the lamp is the accent's orange", navy.b, navyLamp.a)
        assertEquals(navy.b, navyLamp.b)

        // Equal hues (Lake House amber) and close hues (teal/green): left completely unchanged.
        val lake = dev.glassworks.theme.Themes.Palette(0xfff5ae5c.toInt(), 0xfff5ae5c.toInt(), 0xff08161e.toInt())
        assertEquals(lake, LampLight.harmonizeOverlay(lake))
        val lakeLamp = LampLight.forOverlay(lake)
        assertEquals(lake.a, lakeLamp.a)
        assertEquals(lake.b, lakeLamp.b)

        val tealGreen = dev.glassworks.theme.Themes.Palette(0xff14b8a6.toInt(), 0xff22c55e.toInt(), 0xff0a1412.toInt())
        assertEquals(tealGreen, LampLight.harmonizeOverlay(tealGreen))
        val tealLamp = LampLight.forOverlay(tealGreen)
        assertEquals(tealGreen.a, tealLamp.a)
        assertEquals(tealGreen.b, tealLamp.b)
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
