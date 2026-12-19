/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import kotlin.math.floor
import kotlin.math.max

/**
 * A text view that draws its text a fraction of a device px from where its layout puts it, and clips it at a
 * fractional edge, as GeckoView does where a CSS box lands between device pixels. A view's own bounds and clip are
 * whole px, so what it draws can't say this by itself: the device parity run's dump (`VitroDump`, androidTest) reads
 * the text where the view draws it, with this.
 */
internal interface ExactTextClip {
    /** Device px the view adds to its layout's x when it draws its text (negative: to the left). */
    val textShiftPx: Float

    /** The right edge of what the view shows of its text, device px from its left, or null: its content box. */
    val clipRightPx: Float?

    /**
     * Where the char at [offset] of the view's text starts as the view draws it (an [offset] of the text's length:
     * where it ends), device px from the view's left, or null where the layout's own place for it holds (plus
     * [textShiftPx]). A view that places its glyphs as Gecko does, at Gecko's advances rather than Android's, says so. A
     * text cut bare at its box says where Gecko lays each char out (`GeckoBareCut`, an entities row's squeezed name): the
     * web probe decides a letter on the edge by that, while the glyphs both engines draw there cover the same pixels.
     */
    fun drawnX(offset: Int): Float? = null

    /**
     * Where the char at [offset] is drawn, its left and right edge, device px from the view's left, or null where
     * [drawnX] holds (the char runs from its start to the next char's). A line with right-to-left text in it says so:
     * there a char's logical neighbour isn't the one beside it (`GeckoBareCut`, #2828).
     */
    fun drawnSpan(offset: Int): Pair<Float, Float>? = null

    companion object {
        /**
         * How far a box inside a `border-inline: 1px; margin-inline: -1px` frame moves left, device px, from the frame's
         * own box at [density]: Gecko draws a border at whole device px, rounded down and at least one
         * (`NS_ROUND_BORDER_TO_PIXELS`, nsStyleStruct.h), while the margin stays 1 CSS px. At density 1.5 the border is
         * 1 device px and the margin 1.5, so the content box starts half a device px left of the frame and ends half a
         * device px short of its right edge; at a whole density it doesn't move.
         */
        fun hairlineShift(density: Float): Float = density - max(1f, floor(density))
    }
}
