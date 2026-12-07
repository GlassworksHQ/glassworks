/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.ceil

/**
 * The box a text run has on the web side of the device run, and the one VitroDump now gives Vitro's runs (#1116). The
 * web probe reads Range rects, which are the font's glyph box, one per line: the ascent and the descent, each rounded up
 * to a device pixel. A TextView's line is taller when the card gives its text a line height, and the weight gate counts
 * what's inside the box: the media control card's two-line name at 150 px read +19% heavy because its box ran 8 device
 * px past the glyphs, over the artwork's sun. Every number is from device run 46832386994 (1.5x, Roboto 2.138's hhea
 * 1900 / -500 in 2048 units).
 */
class GeckoTextBoxTest {
    private fun glyphBox(px: Float): Int = ceil(px * 1900 / 2048.0).toInt() + ceil(px * 500 / 2048.0).toInt()

    @Test
    fun `a glyph box is the ascent and the descent each rounded up`() {
        // Web run boxes read from the dumps, in CSS px x 1.5: 14 (the calendar's "+1", 11 px), 17.33 (14 px text) and
        // 20.67 (16.8 px text).
        assertEquals(21, glyphBox(11f * 1.5f))
        assertEquals(26, glyphBox(14f * 1.5f))
        assertEquals(31, glyphBox(16.8f * 1.5f))
    }

    @Test
    fun `a two line run is its first line's top to its last line's glyph box`() {
        // The media control name: 14 px text in 22.4 px lines. Gecko's box is 39.73 CSS px; the TextView's is 2 lines.
        val line = 22.4f * 1.5f
        assertEquals(39.73, (line + glyphBox(21f)) / 1.5, 0.01)
        assertEquals(44.8, 2 * line / 1.5, 0.01)
    }
}
