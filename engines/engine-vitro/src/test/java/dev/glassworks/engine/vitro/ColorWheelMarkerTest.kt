/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.RgbColorWheelView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The color wheel's marker (`ha-hs-color-picker`): its shadow, and how big it is under a finger (#2238). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class ColorWheelMarkerTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val wheel = RgbColorWheelView(activity).also {
        activity.setContentView(FrameLayout(activity).apply { addView(it, FrameLayout.LayoutParams(400, 400)) })
        it.setColor(Color.WHITE)
        idle()
    }

    private fun idle(ms: Long = 20) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun drawn() = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).also { wheel.draw(Canvas(it)) }
    private fun touch(action: Int, x: Float, y: Float) = MotionEvent.obtain(0, 0, action, x, y, 0).let { wheel.dispatchTouchEvent(it); it.recycle() }

    private fun shade(b: Bitmap, x: Int, y: Int) = Color.red(b.getPixel(x, y))

    @Test fun theShadowIsTwoBlursOfTheRingedCircle() {
        // Read off the filter: 0.3 blurred by 2 over 0.15 blurred by 3.
        assertEquals(1 - 0.7f * 0.85f, RgbColorWheelView.shadowAt(0f), 0.001f)
        assertEquals("about half of both at the ring's edge", 0.2f, RgbColorWheelView.shadowAt(17f), 0.02f)
        assertEquals(0f, RgbColorWheelView.shadowAt(26f), 0.002f)
        assertTrue((0..25).all { RgbColorWheelView.shadowAt(it.toFloat()) >= RgbColorWheelView.shadowAt(it + 1f) })
    }

    @Test fun itsMoreUnderTheMarkerThanOverIt() {
        val b = drawn()
        // White's place is the wheel's middle, where the wheel itself is white.
        val (over, under) = shade(b, 200, 181) to shade(b, 200, 219)
        assertTrue("$over over, $under under", under < over && over < 255)
        assertTrue("$under", under in 195..230)
    }

    @Test fun aDraggedMarkerIsBigAndOverTheFingerAndShrinksOnceItsLetGo() {
        touch(MotionEvent.ACTION_DOWN, 200f, 200f)
        assertEquals("a finger that only presses", 255, shade(drawn(), 200, 200 - 16))
        touch(MotionEvent.ACTION_MOVE, 215f, 200f)
        touch(MotionEvent.ACTION_MOVE, 200f, 200f)
        // 40 px round, its middle 25 over the finger: the ring's top is at 200 - 25 - 40.
        assertEquals(255, shade(drawn(), 200, 135))
        assertTrue("its shadow is under it", shade(drawn(), 200, 200 - 25 + 45) < 225)
        touch(MotionEvent.ACTION_UP, 200f, 200f)
        idle(150)
        val b = drawn()
        assertTrue("its shadow is back at the ring", shade(b, 200, 219) in 195..230)
        assertTrue("the ring isn't up there any more", shade(b, 200, 135) < 230)
    }

    @Test fun aHiddenWheelIsDrawnAgainWithItsNewTint() {
        val box = wheel.parent as android.view.View
        box.visibility = android.view.View.GONE
        shadowOf(wheel).clearWasInvalidated()
        wheel.tint = dev.glassworks.engine.vitro.cards.LightTint(120.0)
        assertTrue("its old colors aren't what shows with the box again", shadowOf(wheel).wasInvalidated())
    }

    @Test fun theFastSpectrumMatchesLinearCenterToRimInterpolation() {
        val tints = listOf(
            dev.glassworks.engine.vitro.cards.LightTint(),
            dev.glassworks.engine.vitro.cards.LightTint(255.0, white = 127.5),
            dev.glassworks.engine.vitro.cards.LightTint(153.0, cold = 76.5, warm = 178.5, minKelvin = 2000.0, maxKelvin = 6535.0),
        )
        val size = 200
        val r = size / 2f
        for (tint in tints) {
            val bmp = RgbColorWheelView.buildSpectrumBitmap(size, tint)
            val centerAlpha = Color.alpha(bmp.getPixel(size / 2, size / 2))
            assertTrue("center wedge-tip alpha=$centerAlpha", centerAlpha in 180..240)
            assertEquals("opaque outside wedge tips", 255, Color.alpha(bmp.getPixel(size / 2 + 40, size / 2)))
            val center = tint.at(0.0, 0.0)
            for (angle in listOf(0, 60, 120, 180, 240, 300)) {
                val rim = tint.at(angle.toDouble(), 1.0)
                val rad = Math.toRadians(angle.toDouble())
                for (t in listOf(0.0, 0.5, 0.92)) {
                    val x = (r + t * r * kotlin.math.cos(rad)).toInt().coerceIn(0, size - 1)
                    val y = (r + t * r * kotlin.math.sin(rad)).toInt().coerceIn(0, size - 1)
                    val px = bmp.getPixel(x, y)
                    val expR = ((1 - t) * Color.red(center) + t * Color.red(rim)).toInt()
                    val expG = ((1 - t) * Color.green(center) + t * Color.green(rim)).toInt()
                    val expB = ((1 - t) * Color.blue(center) + t * Color.blue(rim)).toInt()
                    assertTrue(
                        "tint=$tint angle=$angle t=$t got=#${Integer.toHexString(px)} exp=($expR,$expG,$expB)",
                        kotlin.math.abs(Color.red(px) - expR) <= 6 &&
                            kotlin.math.abs(Color.green(px) - expG) <= 6 &&
                            kotlin.math.abs(Color.blue(px) - expB) <= 6,
                    )
                }
            }
        }
    }
}
