/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.Rect
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A one-line run's box, as both sides of the device run read it. The box is the glyph box (the font's ascent and
 * descent around the baseline), unless the line box is well under it: then it's the line box, about the same middle.
 * The web probe does that when `line-height` is at most 0.9 of the content area (lib/devicepage.mjs, `outBox`), so a
 * run's box doesn't take in the lines next to it. Vitro's line box is what the view draws of the line: the line's own
 * height, or the view's when the view is shorter. Without it, the calendar's "+1" (11 px on a 12 px line) read 12 px on
 * the web and 14 in Vitro, the extra 2 px holding the top of the day number under it, and the weight gate counted
 * that as ink: +39% at 324 px (device run, 2026-12-02).
 */
internal object RunBox {
    /** The share of the glyph box a line box must be under to stand for it, the web probe's. */
    const val LINE_BOX_SHARE = 0.9f

    /** [glyph] (px), or the [lineHeight] px about its middle when that's at most [LINE_BOX_SHARE] of its height. */
    fun cut(glyph: Rect, lineHeight: Float): Rect {
        val h = glyph.height().toFloat()
        if (lineHeight <= 0f || lineHeight > LINE_BOX_SHARE * h) return glyph
        val mid = (glyph.top + glyph.bottom) / 2f
        return Rect(glyph.left, floor(mid - lineHeight / 2f).toInt(), glyph.right, ceil(mid + lineHeight / 2f).toInt())
    }
}
