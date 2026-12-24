/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.ChartView
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The bitmap row GeckoView's software canvas puts a 12 px y label's baseline on, which Vitro draws its chart labels on
 * (#1333). Every pair below is a label HA's chart drew on the emulator with the device run's canvas acceleration off
 * (2026-12-02, the 70 history and statistics graph cases, 1.5x, no vertical stretch), the same on every chart: the
 * row under the digits' last ink row, from the canvas' top (`debug/chart_labels.py --statistics`). The label's center
 * is ECharts' grid line, 21 + (H - 41) * i / (n - 1) CSS px from the canvas' top.
 */
class ChartLabelBaselineTest {
    private fun row(cy: Float) = Math.round(ChartView.baselineY(cy, 12f, 1.5f) * 1.5f)

    @Test
    fun `a label draws on the row GeckoView's software canvas drew HA's on`() {
        val measured = listOf(
            // 200 CSS px tall: 6 labels from 21 to 180.
            21.0f to 37, 52.8f to 85, 84.6f to 132, 116.4f to 180, 148.2f to 228, 180.0f to 275,
            // 146 CSS px tall.
            42.0f to 68, 63.0f to 100, 84.0f to 131, 105.0f to 163, 126.0f to 194,
            // 114 CSS px tall: 119.1 device px is .1 of a row past 119, under Android's step (.1986), so the row above
            // where the woff2 step (.0025) Vitro had put it.
            35.6f to 59, 50.2f to 81, 64.8f to 103, 79.4f to 124, 94.0f to 146,
            // 232 CSS px tall: 146.1 device px, the same.
            59.2f to 94, 97.4f to 151, 135.6f to 209, 173.8f to 266, 212.0f to 323,
        )
        for ((cy, expected) in measured) assertEquals("a label centered $cy px down", expected, row(cy))
    }

    @Test
    fun `a label steps down a row once its center is a fifth of a device row past a whole row`() {
        // 180 CSS px at 1.5x is device row 270.0: drawn on 275 up to .1986 of a row under it, on 276 from there.
        assertEquals(275, row(180.0f))
        assertEquals(275, row(270.19f / 1.5f))
        assertEquals(276, row(270.21f / 1.5f))
        // 79.2 device px (52.8 CSS) is .2 of a row past 79, a hair over the step: on 85 in every run, as here.
        assertEquals(85, row(52.8f))
    }

    @Test
    fun `the row is drawn as a whole device row whatever the density`() {
        val y = ChartView.baselineY(52.8f, 12f, 1.5f)
        assertEquals(85f, y * 1.5f, 1e-3f)
    }

    /**
     * A flow's names shrink to fit: GeckoView has their rows where a font of whole CSS px has them. Each here was a row off
     * with its own size on the emulator (w498/gas-flow-sankey and its Hebrew twin, 2026-12-23).
     */
    @Test
    fun aNamesRowGoesByItsSizeInWholePixels() {
        fun row(cy: Float, size: Float) = Math.round(ChartView.baselineY(cy, size, 1.5f) * 1.5f)
        assertEquals("2.6 m\u00B3", 228, row(149.33334f, 7.875f))
        assertEquals("0.4 m\u00B3", 94, row(60f, 7.875f))
        assertEquals("0.22 m\u00B3", 38, row(23.6f, 7.11328f))
        assertEquals("one that was right stays", 37, row(22.5f, 7.11328f))
        assertEquals("the same as at 8 px", row(60f, 8f), row(60f, 7.875f))
    }
}
