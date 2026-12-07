/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.graphics.Canvas
import android.graphics.Paint
import dev.glassworks.ui.PlayerGlyphs

/**
 * The player's glyphs, drawn on a 24-unit grid centered on (cx, cy) at [size] px: drawn for Glassworks, nothing
 * taken from another player. Strokes are 1.8 units, as the panel's other icons. Play, Pause, Close, skip, volume and the
 * sources are the core's ([PlayerGlyphs]), shared with the audio halo.
 */
internal object VideoGlyphs {

    private inline fun grid(c: Canvas, cx: Float, cy: Float, size: Float, block: () -> Unit) = PlayerGlyphs.grid(c, cx, cy, size, block)
    private fun stroke(p: Paint, color: Int) = PlayerGlyphs.stroke(p, color)
    private fun fill(p: Paint, color: Int) = PlayerGlyphs.fill(p, color)

    // The core's, shared with the audio halo.
    fun play(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = PlayerGlyphs.play(c, cx, cy, size, color, p)
    fun pause(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = PlayerGlyphs.pause(c, cx, cy, size, color, p)
    fun close(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = PlayerGlyphs.close(c, cx, cy, size, color, p)

    // The ones the audio halo shares.
    fun skip(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, forward: Boolean, p: Paint, text: Paint) = PlayerGlyphs.skip(c, cx, cy, size, color, forward, p, text)
    fun volume(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, level: Float, muted: Boolean, p: Paint) = PlayerGlyphs.volume(c, cx, cy, size, color, level, muted, p)
    fun home(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = PlayerGlyphs.home(c, cx, cy, size, color, p)
    fun cast(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = PlayerGlyphs.cast(c, cx, cy, size, color, p)

    fun error(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, p: Paint) = grid(c, cx, cy, size) {
        stroke(p, color); p.strokeWidth = 2.2f
        c.drawLine(12f, 6.5f, 12f, 13.5f, p)
        fill(p, color); c.drawCircle(12f, 17.5f, 1.4f, p)
    }
}
