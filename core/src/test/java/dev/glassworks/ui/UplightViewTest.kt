/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The lamp on screen: a light there is no memory for (one more try each time the panel wakes), and how the light glides. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UplightViewTest {
    private val bakeOn = Uplight.bakeOn
    private val picture = Uplight.picture

    @After fun tearDown() { Uplight.bakeOn = bakeOn; Uplight.picture = picture }

    @Test fun aLightWithoutMemoryIsTriedAgainOnceWhenThePanelWakes() {
        var tries = 0
        var memory = false
        Uplight.bakeOn = { it.run() }
        Uplight.picture = { w, h, _ -> tries++; if (memory) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else throw OutOfMemoryError("test") }
        val lamp = Uplight(RuntimeEnvironment.getApplication()).apply {
            lamps(listOf(true))
            measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
            layout(0, 0, 200, 100)
        }
        fun draw() = repeat(3) { lamp.draw(Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))) }
        draw()
        assertEquals("not on every draw", 1, tries)
        lamp.retry()
        draw()
        assertEquals(2, tries)
        memory = true
        lamp.retry()
        draw()
        assertEquals("then it has its light", 3, tries)
        lamp.retry()
        draw()
        assertEquals(3, tries)
    }

    @Test fun theLightGlidesOnlyWhereItMayAndDrawsNothingAtRest() {
        Uplight.bakeOn = { it.run() } // else its light comes from another thread, and a frame with it
        val window = CountedWindow(Robolectric.buildActivity(Activity::class.java).setup().get())
        val lamp = Uplight(window.context).apply { lamps(listOf(true)) }
        window.addView(lamp)
        fun framesIn(ms: Long): Int { window.frames = 0; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); return window.frames }
        framesIn(1_000)
        lamp.glide()
        assertEquals("not while it mustn't", 0, framesIn(3_000))
        lamp.drifting = true
        assertEquals("nor by itself", 0, framesIn(600_000))
        lamp.glide()
        val n = framesIn(3_000)
        assertTrue("$n", n in 25..31)
        assertEquals(0, framesIn(600_000))
        lamp.glide()
        framesIn(500)
        lamp.drifting = false
        assertEquals("cut short, it rests at once and nothing is left waiting", 1, framesIn(600_000))
    }

    /** The longest glide on the S1's 1440x720, step by step: no pixel changes by more than an eye can tell in motion. */
    @Test fun noStepOfTheGlideShows() {
        val lw = 1318f
        val lh = 612f
        val steps = (Uplight.GLIDE_MS / Uplight.GLIDE_STEP_MS).toInt()
        val spots = Uplight.SPOTS.toList()
        val (from, to) = (spots + spots.first()).zipWithNext().maxBy { (a, b) -> kotlin.math.abs(a - b) }
        val c = FloatArray(4)
        val math = UplightMath()
        val fine = 100_000 // places the light between pixels
        fun color(x: Int, y: Int, swing: Float, out: FloatArray) {
            val h = lh * (1 - 0.02f * kotlin.math.abs(swing))
            val u = (x - 720 - lw * Uplight.DRIFT * swing) / lw + 0.5f
            val v = 1 - (720 - y) / h
            if (u < 0 || u >= 1 || v < 0) out.fill(0f) else math.colorAt((u * fine).toInt(), (v * fine).toInt(), fine, fine, out)
        }
        var most = 0f
        for (y in 100 until 720 step 12) for (x in 60 until 1380 step 12) {
            var before: FloatArray? = null
            for (i in 0..steps) {
                color(x, y, from + (to - from) * Uplight.eased(i / steps.toFloat()), c)
                before?.let { b -> for (n in 0..2) most = maxOf(most, 255 * kotlin.math.abs(c[n] - b[n])) }
                before = c.copyOf()
            }
        }
        println("the glide's largest step changes a pixel by $most of 255")
        assertTrue("$most", most <= 4f)
    }
}
