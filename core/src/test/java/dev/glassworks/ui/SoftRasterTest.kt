/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftRasterTest {

    @Test
    fun gradientInterpolatesInPremultipliedSpace() {
        val stops = listOf(Stop(0f, 255, 0, 0, 1f), Stop(10f, 0, 0, 255, 0f))
        val out = FloatArray(4)
        FloatImage.sample(stops, 5f, smooth = false, out = out)
        // Halfway to *transparent* blue: no blue tint at all (CSS premultiplied interpolation).
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(0f, out[2], 1e-6f)
        assertEquals(0.5f, out[3], 1e-6f)
        FloatImage.sample(stops, -3f, smooth = false, out = out)
        assertEquals(1f, out[3], 0f)
        FloatImage.sample(stops, 30f, smooth = false, out = out)
        assertEquals(0f, out[3], 0f)
        FloatImage.sample(stops, 9.9f, smooth = true, out = out)
        assertTrue("smooth segment end is flat: ${out[3]}", out[3] < 0.001f)
    }

    @Test
    fun easeInOutCubicIsMonotoneAndSymmetric() {
        assertEquals(0f, Soft.easeInOutCubic(0f), 0f)
        assertEquals(1f, Soft.easeInOutCubic(1f), 0f)
        assertEquals(0.5f, Soft.easeInOutCubic(0.5f), 1e-6f)
        var prev = 0f
        for (i in 1..100) {
            val v = Soft.easeInOutCubic(i / 100f)
            assertTrue(v >= prev && v <= 1f) // never overshoots
            prev = v
        }
    }
}
