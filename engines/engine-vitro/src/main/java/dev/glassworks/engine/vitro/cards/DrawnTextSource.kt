/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Layout
import android.text.TextPaint
import dev.glassworks.engine.vitro.ui.ExactTextClip

/** A canvas text run with its position and clip in device pixels, shared by the views that paint their own text. */
internal class DrawnText(
    val text: CharSequence, val layout: Layout, val left: Int, val top: Int, val paint: TextPaint,
    val clipWidth: Int, val clipHeight: Int,
    /**
     * How far below its place in [layout] each line is drawn, px: a state that wraps is drawn a line every
     * 22.4 CSS px (an entity row), where its layout stacks them at the font's own height.
     */
    val lineShift: (Int) -> Float = { 0f },
    /**
     * For a name cut bare at its box in an entity row: where GeckoView lays its chars out and where its clip ends, for
     * reading which letters show (GeckoBareCut). Null for a text read where Android lays it out.
     */
    val exact: ExactTextClip? = null,
    /** Where the clip starts, px: [left], but for a name squeezed right to left, clipped left of its layout's start. */
    val clipLeft: Int = left,
    val clipTop: Int = top,
)

/**
 * A view that draws text on its own canvas and reports each laid-out run ([DrawnText]) for both parity
 * readers — device (`VitroDump`) and host (`ParityViews.drawnTexts`) — so the two share one source list and cannot
 * drift (#3441).
 */
internal interface DrawnTextSource {
    fun drawnTexts(): List<DrawnText>
}
