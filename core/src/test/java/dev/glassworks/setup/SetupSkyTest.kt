/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.SetupLight
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupSkyTest {
    private val w = 480
    private val h = 240

    private fun drawn(sky: SetupSky) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { sky.draw(Canvas(it)) }

    private fun sky(light: SetupLight = SetupLight.BRAND) = SetupSky(1.5f).apply { setBounds(0, 0, w, h); if (light != SetupLight.BRAND) { turnTo(light); mix = 1f } }

    /** Drawn once, which starts it, waits for the bake, and takes what it posted. */
    private fun baked(sky: SetupSky) {
        drawn(sky)
        val done = java.util.concurrent.CountDownLatch(1)
        Bakery.bake("nothing", { done.countDown(); 0 }) {}
        assertTrue(done.await(30, java.util.concurrent.TimeUnit.SECONDS))
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test
    fun theBakeLooksLikeTheGradientsItTakesOverFrom() {
        for (light in listOf(SetupLight.BRAND, SetupLight(0xFFFBBF6B.toInt(), 0xFF94CA95.toInt(), 0xFF2DD4BF.toInt()))) {
            val sky = sky(light)
            val before = drawn(sky)
            baked(sky)
            val after = drawn(sky)
            var most = 0
            for (y in 0 until h step 7) for (x in 0 until w step 7) {
                val p = before.getPixel(x, y); val q = after.getPixel(x, y)
                most = maxOf(most, abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
            }
            assertTrue("$light: off by $most of 255", most in 1..4)
        }
    }

    /**
     * A ring is the edge where one level ends and the next begins. A plain glow only ever falls away from its corner, one
     * edge for each level; with the dither the dots of two levels mix, and it goes up again all the time.
     */
    @Test
    fun noRings() {
        val sky = sky()
        baked(sky)
        val b = drawn(sky)
        var ups = 0
        // Where only the corner's glow is, which falls all the way from left to right.
        for (y in 0 until h step 2) for (x in 2 until w / 3 step 2) if (Color.blue(b.getPixel(x, y)) > Color.blue(b.getPixel(x - 2, y))) ups++
        assertTrue("only $ups dots brighter than the one before", ups > 100)
    }

    /** Halfway from one light to the other it is halfway between them, not darker: with the pictures, and without. */
    @Test
    fun aChangeOfLightDoesntDip() {
        val warm = SetupLight(0xFFFBBF6B.toInt(), 0xFF94CA95.toInt(), 0xFF2DD4BF.toInt())
        fun mean(b: Bitmap) = (0 until 40).map { b.getPixel(it, it / 2) }.let { p -> listOf(p.map(Color::red).average(), p.map(Color::green).average(), p.map(Color::blue).average()) }
        val sky = sky()
        baked(sky)
        val from = mean(drawn(sky))
        sky.turnTo(warm)
        baked(sky)
        assertEquals("both lights' pictures", 2, sky.pictures)
        sky.mix = 0.5f
        val half = mean(drawn(sky))
        sky.mix = 1f
        val to = mean(drawn(sky))
        for (c in 0..2) assertEquals("color $c: $from, $half, $to", (from[c] + to[c]) / 2, half[c], 2.5)
        assertEquals("the old one's picture is let go", 1, sky.pictures)
    }

    /** Half gone is half there. */
    @Test
    fun itGoesEvenly() {
        val sky = sky()
        baked(sky)
        fun over(shown: Float) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); sky.shown = shown; sky.draw(Canvas(it)) }.getPixel(w / 2, h / 2)
        assertEquals((255 + Color.red(over(1f))) / 2f, Color.red(over(0.5f)).toFloat(), 3f)
    }

    /** A panel that is set up makes no picture, and after setup none is kept or made. */
    @Test
    fun picturesOnlyWhileItIsDrawn() {
        val sky = sky(SetupLight(Color.RED, Color.RED, Color.RED))
        val done = java.util.concurrent.CountDownLatch(1)
        Bakery.bake("nothing", { done.countDown(); 0 }) {}
        done.await(30, java.util.concurrent.TimeUnit.SECONDS)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("not drawn yet", 0, sky.pictures)
        baked(sky)
        assertEquals(1, sky.pictures)
        sky.rest()
        assertEquals(0, sky.pictures)
        assertEquals(SetupLight.BRAND, sky.light)
    }

    @Test
    fun aLightTurnedFromBeforeItsBakeIsDoneIsNotDrawn() {
        val sky = sky()
        sky.turnTo(SetupLight(Color.RED, Color.RED, Color.RED))
        drawn(sky)
        sky.turnTo(SetupLight(Color.GREEN, Color.GREEN, Color.GREEN))
        sky.mix = 1f
        baked(sky)
        val c = drawn(sky).getPixel(0, 0)
        assertTrue("green, not red: ${Integer.toHexString(c)}", Color.green(c) > 60 && Color.red(c) < 20)
        assertEquals(Color.GREEN, sky.light.a)
    }
}
