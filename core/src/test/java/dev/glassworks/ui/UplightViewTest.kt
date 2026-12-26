/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The lamp's light when there is no memory for it: the slits alone, and one more try each time the panel wakes. */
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
}
