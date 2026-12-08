/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.Drawable
import dev.glassworks.engine.vitro.cards.HaSkeletonTextDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.tan

/**
 * HA's `ha-skeleton-text` (src/components/skeleton/ha-skeleton-text.ts and ha-skeleton.ts, frontend 20261125.1) as
 * [HaSkeletonTextDrawable] draws it: the bar in its line, from the side text starts on, and the sheen's 400 px wave
 * skewed 20° crossing the track (the bar's width and its height's lean) every 3 s, only while animations run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaSkeletonTextTest {
    private class Calls : Drawable.Callback {
        var scheduled = 0
        var unscheduled = 0
        override fun invalidateDrawable(who: Drawable) {}
        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) { scheduled++ }
        override fun unscheduleDrawable(who: Drawable, what: Runnable) { unscheduled++ }
    }

    private var reads = 0

    private fun skeleton(rtl: Boolean = false, animating: Boolean = true) = HaSkeletonTextDrawable(
        fill = 0xFF111111.toInt(), sheen = 0xFF222222.toInt(), radius = 4f, maxWidth = 140f, barHeight = 9f, waveWidth = 400f,
        rtl = { rtl }, animating = { reads++; animating },
    )

    private fun draw(d: Drawable, w: Int, h: Int) {
        d.setBounds(0, 0, w, h)
        d.draw(Canvas(Bitmap.createBitmap(maxOf(w, 1), maxOf(h, 1), Bitmap.Config.ARGB_8888)))
    }

    @Test fun theBarIs140pxWideAndThreeQuartersOfAnEmTallInTheMiddleOfItsLine() {
        val d = skeleton()
        draw(d, 300, 15)
        assertEquals(RectF(0f, 3f, 140f, 12f), d.bar)
    }

    @Test fun aLineNarrowerThanTheBarTakesIt() {
        val d = skeleton()
        draw(d, 100, 15)
        assertEquals(RectF(0f, 3f, 100f, 12f), d.bar)
    }

    @Test fun rightToLeftTheBarStartsOnTheRight() {
        val d = skeleton(rtl = true)
        draw(d, 300, 15)
        assertEquals(RectF(160f, 3f, 300f, 12f), d.bar)
    }

    @Test fun theWaveCrossesTheTrackFromBeforeItEveryThreeSeconds() {
        val d = skeleton()
        draw(d, 300, 15)
        // `translateX(-100%)` to `--ha-skeleton-track-width`: the bar's width and its height times tan(20°).
        val track = 140f + 9f * tan(Math.toRadians(20.0)).toFloat()
        assertEquals(-400f, d.waveOffset(0), 1e-3f)
        assertEquals(-400f + (track + 400f) / 2, d.waveOffset(1_500), 1e-3f)
        assertEquals("a new sweep", -400f, d.waveOffset(3_000), 1e-3f)
    }

    @Test fun itStopsWhenHiddenAndReadsTheSettingOncePerLoop() {
        val d = skeleton()
        val calls = Calls()
        d.callback = calls
        draw(d, 300, 15)
        draw(d, 300, 15)
        assertTrue("a frame comes next", calls.scheduled > 0)
        assertEquals("the setting read as the loop starts, not per frame", 1, reads)
        d.setVisible(false, false)
        assertTrue("hidden: no more frames", calls.unscheduled > 0)
        d.setVisible(true, false)
        draw(d, 300, 15)
        assertEquals("a new loop reads it again", 2, reads)
    }

    @Test fun theWavesShaderKeepsItsMatrixAsItMoves() {
        // `Shader.setLocalMatrix` drops the native shader on API 29 (the S1's) each time it changes: the canvas moves
        // under the wave instead, and its shader stays as it was made.
        val d = skeleton()
        draw(d, 300, 15)
        Thread.sleep(20)
        draw(d, 300, 15)
        val m = android.graphics.Matrix()
        val has = d.shader.getLocalMatrix(m)
        assertTrue("the shader has no matrix of its own: $m", !has || m.isIdentity)
    }

    @Test fun withAnimationsOffThereIsNoSweep() {
        val d = skeleton(animating = false)
        val calls = Calls()
        d.callback = calls
        draw(d, 300, 15)
        assertEquals(0, calls.scheduled)
    }
}
