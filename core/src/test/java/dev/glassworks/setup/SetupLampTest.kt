/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.Uplight
import java.time.Duration
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The two views together, as setup draws them over the dashboard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupLampTest {
    private val bakeOn = Uplight.bakeOn
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val glass = FrameLayout(activity)
    private val lamp = SetupLamp(activity)
    private val night = Themes.GLASSWORKS.dark.ground
    private val dashboard = 0xff8090a0.toInt()
    private val home = SetupLight.of("#fbbf6b", "#2dd4bf")!!
    private val bitmap = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)

    @Before fun place() {
        Uplight.bakeOn = { it.run() }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        lamp.into(glass)
        activity.setContentView(glass)
        val shape = StageShape.of(960f, 480f)
        lamp.glass(960f, 480f, shape)
        lamp.place(shape.lamp.x, shape.lamp.y)
        lamp.level(.2f)
        draw()
        lamp.prepare(home)
        lamp.lamp(home, SetupStage.TURN_MS.toLong())
    }

    @After fun reset() {
        lamp.rest()
        ShadowChoreographer.setPaused(false)
        Uplight.bakeOn = bakeOn
    }

    private fun draw() {
        // The activity applies its system bars again as the clock advances. Measure the full glass.
        glass.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        glass.layout(0, 0, 960, 480)
        bitmap.eraseColor(dashboard)
        glass.draw(canvas)
    }

    private fun pass(frames: Int) = repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    @Test fun theHomeSpreadsOverNight() {
        val end = LampLight(home.a, home.b)
        val colors = mutableSetOf<LampLight>()
        assertEquals(LampLight.GLASSWORKS, lamp.colorNow)
        repeat(3) {
            pass(26)
            draw()
            assertNotEquals(LampLight.GLASSWORKS, lamp.colorNow)
            assertNotEquals(end, lamp.colorNow)
            colors.add(lamp.colorNow)
        }
        assertEquals(3, colors.size)
        pass(40)
        draw()
        assertEquals(end, lamp.colorNow)
    }

    @Test fun showFadesBothViewsOverTheDashboard() = fade(true)
    @Test fun turnLeavesNightInPlace() = fade(false)

    private fun fade(show: Boolean) {
        pass(54)
        // Expose the right edge of the room's bitmap, normally beyond the glass.
        lamp.place(48f, 463f)
        draw()
        val full = IntArray(960 * 480)
        val pixels = IntArray(full.size)
        bitmap.getPixels(full, 0, 960, 0, 0, 960, 480)
        assertEquals(night, full[959])
        assertEquals(night, full.last())
        assertTrue((full[463 * 960 + 48] and 255) > 180)
        var worst = 0
        for (step in 0..32) {
            val v = step / 32f
            if (show) lamp.show(v) else lamp.turn(v)
            draw()
            bitmap.getPixels(pixels, 0, 960, 0, 0, 960, 480)
            val ground = if (show) SetupLight.mix(dashboard, night, v) else night
            for (i in pixels.indices) {
                val expected = SetupLight.mix(ground, full[i], v)
                val actual = pixels[i]
                for (shift in 0..16 step 8) {
                    val delta = abs((actual shr shift and 255) - (expected shr shift and 255))
                    worst = maxOf(worst, delta)
                }
            }
            if (step == 16) println("Halfway at the unlit edge: ${bitmap.getPixel(959, 0).toUInt().toString(16)}")
        }
        println("Largest difference from the continuous fade: $worst")
        assertTrue("largest difference from the continuous fade: $worst", worst <= 3)
        assertNotEquals(LampLight(home.a, home.b), lamp.colorNow)
    }
}
