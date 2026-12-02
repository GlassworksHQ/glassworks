/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.ChartView
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The bitmap row GeckoView's canvas puts a 12 px y label's baseline on, which Vitro draws its chart labels on (#1333).
 * Every pair below is a label HA's chart drew in the device run 46832386994 (the statistics graph at w150, w324, w498
 * and w672, 1.5x, no vertical stretch), read from the screenshot: the row under the digits' last ink row, from the
 * canvas' top. The label's center is ECharts' grid line, 21 + (H - 41) * i / (n - 1) CSS px from the canvas' top.
 */
class ChartLabelBaselineTest {
    private fun row(cy: Float) = Math.round(ChartView.baselineY(cy, 12f, 1.5f) * 1.5f)

    @Test
    fun `a label draws on the row GeckoView's chart did in the device run`() {
        val measured = listOf(
            // 200 CSS px tall: 6 labels from 21 to 180.
            21.0f to 37, 52.8f to 85, 84.6f to 132, 116.4f to 180, 148.2f to 228, 180.0f to 275,
            // 146 CSS px tall.
            42.0f to 68, 63.0f to 100, 84.0f to 131, 105.0f to 163, 126.0f to 194,
            // 114 CSS px tall.
            35.6f to 59, 50.2f to 81, 64.8f to 103, 79.4f to 125, 94.0f to 146,
            // 232 CSS px tall.
            59.2f to 94, 97.4f to 152, 135.6f to 209, 173.8f to 266, 212.0f to 323,
        )
        for ((cy, expected) in measured) assertEquals("a label centered $cy px down", expected, row(cy))
    }

    @Test
    fun `a label centered a thousandth of a device row under a whole row steps down, one on it does not`() {
        // 180 CSS px at 1.5x is device row 270.0: GeckoView's web-font Roboto draws it on 275 and a hair under on 276.
        assertEquals(275, row(180.0f))
        assertEquals(275, row(180.001f))
        assertEquals(276, row(180.004f))
        // The system Roboto's step, at .205 of a row (79.2 px is 52.8 CSS px), moved Vitro's label above HA's.
        assertEquals(85, row(52.8f))
    }

    @Test
    fun `the row is drawn as a whole device row whatever the density`() {
        val y = ChartView.baselineY(52.8f, 12f, 1.5f)
        assertEquals(85f, y * 1.5f, 1e-3f)
    }
}
