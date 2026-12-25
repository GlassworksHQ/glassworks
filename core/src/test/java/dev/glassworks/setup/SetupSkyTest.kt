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

    /** Waits for the bake, and takes what it posted. */
    private fun baked() {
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
            baked()
            val after = drawn(sky)
            var most = 0
            for (y in 0 until h step 7) for (x in 0 until w step 7) {
                val p = before.getPixel(x, y); val q = after.getPixel(x, y)
                most = maxOf(most, abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
            }
            assertTrue("$light: off by $most of 255", most in 1..4)
        }
    }

    /** Rings are wide runs of one color with a sharp step to the next: with the dither no run is wide. */
    @Test
    fun noRings() {
        val sky = sky()
        baked()
        val b = drawn(sky)
        var longest = 0
        var run = 0
        // Along the top, where the glow falls all the way to the night.
        for (x in 1 until w * 9 / 20) {
            if (Color.blue(b.getPixel(x, 0)) == Color.blue(b.getPixel(x - 1, 0))) longest = maxOf(longest, ++run) else run = 0
        }
        assertTrue("$longest dots of one color in a row", longest < w / 16)
    }

    @Test
    fun aLightTurnedFromBeforeItsBakeIsDoneIsNotDrawn() {
        val sky = sky()
        sky.turnTo(SetupLight(Color.RED, Color.RED, Color.RED))
        sky.turnTo(SetupLight(Color.GREEN, Color.GREEN, Color.GREEN))
        sky.mix = 1f
        baked()
        val c = drawn(sky).getPixel(0, 0)
        assertTrue("green, not red: ${Integer.toHexString(c)}", Color.green(c) > 60 && Color.red(c) < 20)
        assertEquals(Color.GREEN, sky.light.a)
    }
}
