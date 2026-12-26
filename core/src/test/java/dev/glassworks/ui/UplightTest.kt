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
        fun layers(colors: LampLight?) = UplightMath.setup(1f, 1f, .165, colors, middle, UplightMath.Shape.WIDE).layers
        val ours = layers(null)
        assertEquals(0xff88ceff.toInt(), ours.first().color)
        assertEquals(.6f, ours[2].cx, 0f)
        val home = layers(pale)
        assertEquals(.76f, home[2].cx, 0f)
        assertEquals(.70f, home[2].rx, 0f)
        assertEquals(.6f, layers(LampLight(0xffff0044.toInt(), 0xffff4400.toInt()))[2].cx, 0f)
    }

    @Test fun aWhiteHomeGetsOurLightAndGrayAccentsTakeThePrimary() {
        fun wash(home: LampLight?, mid: Int) = UplightMath.setup(480f, 480f, .09, home, mid)
        assertEquals(wash(null, 0), wash(LampLight(-1, pale.b), middle))
        val primary = 0xff3399ff.toInt()
        assertEquals(wash(LampLight(primary, primary), primary), wash(LampLight(primary, -1), 0xff888888.toInt()))
        assertEquals(primary, UplightMath.asLight(primary))
        assertEquals(null, UplightMath.asLight(0xff000000.toInt()))
        assertEquals(null, UplightMath.asLight(0xfff8ffff.toInt()))
        val cream = wash(pale, middle).color.a
        assertEquals(245, cream shr 16 and 255)
        assertTrue((cream and 255) < (pale.a and 255))
    }

    @Test fun theLimitHoldsEvenAfterRoundingAndNoise() {
        val wash = UplightMath.setup(480f, 480f, .09, pale, middle)
        val px = wash.bake(320, 208)
        var peak = 0.0
        for (i in px.indices step 4) {
            val rgb = ((px[i].toInt() and 255) shl 16) or ((px[i + 1].toInt() and 255) shl 8) or (px[i + 2].toInt() and 255)
            peak = maxOf(peak, Themes.luminance(rgb))
        }
        assertTrue("peak $peak", peak in 0.083..0.09)
    }

    @Test fun aNarrowPeakBetweenGridPointsCannotEscapeTheLimit() {
        val wash = UplightMath.setup(480f, 480f, .09).copy(width = 100f, above = 60f, below = 40f,
            layers = listOf(UplightMath.Layer(11.5f, -20.5f, .7f, .7f, 1f, -1)))
        val px = wash.bake(100, 100)
        val i = (39 * 100 + 61) * 4
        for (c in 0..2) assertTrue((px[i + c].toInt() and 255) in 70..95)
    }

    @Test fun theLevelGrowsBothWaysAndFades() {
        val setup = UplightMath.setup(1440f, 720f, .165).level
        assertEquals(.93f, setup.scale(.5f), .0001f)
        assertEquals(.91f, setup.opacity(.5f), .0001f)
        val settings = UplightMath.Level(.36f, .3f)
        assertEquals(.424f, settings.scale(.1f), .0001f)
        assertEquals(.65f, settings.opacity(.5f), .0001f)
        assertEquals(1f, settings.scale(2f), 0f)
        assertEquals(.3f, settings.opacity(-1f), 0f)
    }

    /** The film's clean pixels on #0a0b0f, across and down the glass (#4462, comment 8080949564). */
    @Test fun setupMatchesTheFilm() {
        fun check(square: Boolean, home: LampLight?, vararg expected: Float) {
            val width = if (square) 480f else 1440f
            val height = if (square) 480f else 720f
            val x = if (square) 240f else 354f
            val y = if (square) 282f else 720f
            val wash = UplightMath.setup(width, height, if (square) .09 else .165, home, middle)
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
            17.2f, 24.1f, 39.9f, 23.0f, 37.1f, 59.6f, 29.2f, 32.1f, 59.0f,
            21.5f, 32.7f, 54.5f, 46.6f, 74.5f, 103.4f, 39.7f, 44.2f, 80.1f,
            18.4f, 26.8f, 44.4f, 32.1f, 52.4f, 77.6f, 30.9f, 34.8f, 63.4f,
            12.2f, 14.5f, 22.2f, 13.4f, 17.9f, 27.6f, 14.4f, 16.2f, 26.4f,
        )
        check(false, pale,
            18.9f, 17.7f, 18.3f, 18.2f, 17.3f, 18.1f, 16.2f, 18.2f, 21.9f,
            37.5f, 31.9f, 24.8f, 32.9f, 29.0f, 24.5f, 25.4f, 32.2f, 38.3f,
            69.0f, 56.8f, 37.3f, 55.9f, 48.0f, 35.3f, 37.2f, 51.1f, 60.9f,
            96.9f, 81.7f, 54.1f, 71.7f, 61.6f, 44.1f, 42.8f, 59.9f, 71.4f,
        )
        check(true, pale,
            28.1f, 27.0f, 26.0f, 44.7f, 37.8f, 27.8f, 32.2f, 34.1f, 34.9f,
            38.1f, 36.8f, 33.7f, 81.2f, 70.5f, 50.0f, 43.5f, 46.1f, 45.8f,
            31.2f, 30.1f, 28.4f, 59.9f, 51.1f, 36.7f, 35.1f, 36.8f, 36.9f,
            15.6f, 15.6f, 17.7f, 20.6f, 19.0f, 18.7f, 16.6f, 16.9f, 19.1f,
        )
    }
}
