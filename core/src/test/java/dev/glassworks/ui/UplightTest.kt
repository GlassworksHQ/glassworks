package dev.glassworks.ui

import dev.glassworks.theme.Themes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** The baked light ([UplightMath]): where it is, its colours, and a picture Android can draw. */
class UplightTest {
    private val w = 330
    private val h = 306
    private val math = UplightMath()
    private fun at(x: Float, y: Float) = FloatArray(4).also { math.colorAt((x * (w - 1)).toInt(), (y * (h - 1)).toInt(), w, h, it) }

    /** SHA-256 of the original premultiplied RGBA, before sharing the lamp (#4452, 8dd1943066). */
    @Test fun offlineIsByteForByteTheSame() {
        fun check(theme: Themes.Theme, w: Int, h: Int, expected: String) {
            val bytes = UplightMath(LampLight.of(theme)).bake(w, h)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            assertEquals("${theme.name} ${w}x$h", expected, digest.joinToString("") { "%02x".format(it) })
        }
        check(Themes.GLASSWORKS, 97, 83, "2e5d257e800a239b4294b90ba67cb0c0af130011f3bfce3fa668f846ebcc4319")
        check(Themes.GLASSWORKS, 330, 306, "a1b69403393799da01a4112bfe6d17c91f89a5cb7a409582ed6ddae184ac13c3")
        check(Themes.GLASSWORKS, 900, 466, "fbc3c945c005e68dc4ce23de88d64b45cee64120946fd843908d695bbb0ff073")
        check(Themes.DUNE, 97, 83, "820a5147142a6c6dfb6e1a826b234dcf5e14b275b35675f11abd16f38b2b780c")
        check(Themes.DUNE, 330, 306, "8ae56c10b394982c37c291b9403c426fa9823044ef2bf864ac3e54ff35c39854")
        check(Themes.DUNE, 900, 466, "9a20c49f3124f7c7f611314f47e5ac0f79eaa8c6c1874fb7af973f94db7ad9be")
    }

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

    private val pale = LampLight(0xfff5e6c8.toInt(), 0xffc9dde8.toInt())
    private val middle = 0xffe8d5b5.toInt()

    @Test fun theCurveIsSmoothAndNeverTurnsBack() {
        val radii = listOf(0f, .1f, .22f, .34f, .46f, .58f, .70f, .82f, .92f, 1f)
        val values = listOf(1f, .94f, .78f, .57f, .37f, .21f, .10f, .035f, .008f, 0f)
        radii.forEachIndexed { i, r ->
            assertEquals(values[i], UplightMath.fall(r), .00001f)
            if (i > 0) assertEquals(values[i] - UplightMath.fall(r - .001f), UplightMath.fall(r + .001f) - values[i], .00004f)
        }
        var last = 1f
        for (i in 0..10000) {
            val a = UplightMath.fall(i / 10000f)
            assertTrue("at $i", a in 0f..last)
            last = a
        }
    }

    @Test fun overAndAddHaveDifferentHearts() {
        val red = UplightMath.Layer(0f, 0f, 50f, 50f, .5f, 0xffff0000.toInt())
        val blue = red.copy(color = 0xff0000ff.toInt())
        val wash = UplightMath.Wash(100f, 60f, 10f, listOf(red, blue), pale, UplightMath.Level(.36f, .3f))
        val c = FloatArray(4)
        wash.sample(0f, 0f, c)
        assertArrayEquals(floatArrayOf(63.75f, 0f, 127.5f, 191.25f), c, .001f)
        wash.sample(0f, 10f, c)
        assertArrayEquals(FloatArray(4), c, 0f)
        wash.copy(limit = .165).sample(0f, 0f, c)
        val shoulder = 250f * (1f - kotlin.math.exp(-127.5f / 250f))
        assertArrayEquals(floatArrayOf(shoulder, 0f, shoulder, 255f), c, .001f)
    }

    @Test fun deepeningPreservesTheStrongestChannelAndTheAccentCanMoveAway() {
        assertEquals(0xffc83200.toInt(), UplightMath.deepened(0xffc86400.toInt(), 2.0))
        assertEquals(0xff000000.toInt(), UplightMath.deepened(0xff000000.toInt(), 1.7))
        val ours = UplightMath.setupLayers(null, 0)
        assertEquals(0xff88ceff.toInt(), ours.first().color)
        assertEquals(.6f, ours[2].cx, 0f)
        val home = UplightMath.setupLayers(pale, middle)
        assertEquals(.76f, home[2].cx, 0f)
        assertEquals(.70f, home[2].rx, 0f)
        assertEquals(.6f, UplightMath.setupLayers(LampLight(0xffff0044.toInt(), 0xffff4400.toInt()), middle)[2].cx, 0f)
    }

    @Test fun theLimitHoldsEvenAfterRoundingAndNoise() {
        val wash = UplightMath.setup(480f, 480f, 282f, .105, pale, middle)
        val px = wash.bake(320, 208)
        var peak = 0.0
        for (i in px.indices step 4) {
            val rgb = ((px[i].toInt() and 255) shl 16) or ((px[i + 1].toInt() and 255) shl 8) or (px[i + 2].toInt() and 255)
            peak = maxOf(peak, Themes.luminance(rgb))
        }
        assertTrue("peak $peak", peak in 0.098..0.105)
    }

    @Test fun theLevelGrowsBothWaysAndFades() {
        val setup = UplightMath.setup(1440f, 720f, 720f, .165).level
        assertEquals(.93f, setup.scale(.5f), .0001f)
        assertEquals(.91f, setup.opacity(.5f), .0001f)
        val settings = UplightMath.Level(.36f, .3f)
        assertEquals(.424f, settings.scale(.1f), .0001f)
        assertEquals(.65f, settings.opacity(.5f), .0001f)
        assertEquals(1f, settings.scale(2f), 0f)
        assertEquals(.3f, settings.opacity(-1f), 0f)
    }

    /** The film's clean pixels on #0a0b0f, across and down the glass (#4462, comment 8080709095). */
    @Test fun setupMatchesTheFilm() {
        fun check(square: Boolean, home: LampLight?, vararg expected: Float) {
            val width = if (square) 480f else 1440f
            val height = if (square) 480f else 720f
            val x = if (square) 240f else 354f
            val y = if (square) 282f else 720f
            val wash = UplightMath.setup(width, height, y, if (square) .105 else .165, home, middle)
            val scale = minOf(1f, kotlin.math.sqrt(420000f / (wash.width * wash.height)))
            val gain = wash.gain((wash.width * scale).toInt(), (wash.height * scale).toInt())
            val c = FloatArray(4)
            var i = 0
            for (v in listOf(.15f, .45f, .75f, .95f)) for (u in listOf(.1f, .5f, .9f)) {
                wash.sample(width * u - x, height * v - y, c)
                for (n in 0..2) {
                    val actual = listOf(10, 11, 15)[n] + c[n] * gain
                    assertEquals("$width $home at ($u, $v), channel $n", expected[i++], actual, 3f)
                }
            }
        }
        check(false, null,
            13.2f, 16.3f, 25.5f, 14.7f, 17.1f, 28.1f, 15.4f, 16.4f, 27.7f,
            17.9f, 29.2f, 46.8f, 24.0f, 30.8f, 54.3f, 27.0f, 26.2f, 51.1f,
            27.6f, 54.2f, 83.7f, 37.5f, 52.4f, 90.8f, 43.6f, 39.8f, 81.6f,
            45.8f, 83.6f, 118.4f, 48.1f, 68.5f, 112.4f, 51.7f, 46.5f, 95.5f,
        )
        check(true, null,
            16.3f, 21.1f, 34.8f, 19.0f, 24.4f, 41.2f, 20.4f, 23.6f, 41.4f,
            33.4f, 50.9f, 82.2f, 46.4f, 68.3f, 102.6f, 43.5f, 55.0f, 91.7f,
            28.3f, 42.7f, 69.8f, 38.9f, 57.5f, 88.0f, 35.6f, 45.6f, 77.1f,
            13.3f, 16.9f, 26.5f, 14.5f, 18.8f, 29.8f, 14.9f, 17.8f, 29.0f,
        )
        check(false, pale,
            18.2f, 18.4f, 21.0f, 17.6f, 17.8f, 20.5f, 17.8f, 19.0f, 22.7f,
            35.4f, 34.0f, 33.5f, 31.6f, 30.8f, 31.3f, 32.1f, 34.6f, 38.7f,
            64.4f, 60.7f, 55.9f, 53.7f, 51.4f, 48.8f, 50.9f, 55.2f, 60.2f,
            90.1f, 85.6f, 78.5f, 68.5f, 65.5f, 61.4f, 59.6f, 64.7f, 70.0f,
        )
        check(true, pale,
            23.1f, 23.4f, 25.7f, 27.0f, 27.0f, 28.7f, 27.5f, 28.3f, 30.9f,
            55.8f, 55.5f, 55.2f, 71.5f, 70.1f, 68.0f, 63.0f, 63.7f, 64.3f,
            47.3f, 47.0f, 47.3f, 61.0f, 59.8f, 58.3f, 52.8f, 53.4f, 54.2f,
            18.2f, 18.7f, 21.6f, 20.2f, 20.4f, 22.7f, 19.5f, 20.2f, 23.1f,
        )
    }
}
