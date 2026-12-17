/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.widget.LinearLayout
import kotlin.math.floor

/**
 * Where GeckoView draws what's inside a card that starts between device pixels (#2843). Measured on Firefox 159.0.1,
 * GeckoView's pin, at dpr 1.5 and 1.0 (80 samples each, every fraction of a px and its ties): every border and every
 * icon is drawn at round_half_up(its own exact position), ties up, from its absolute position. Nothing between a card
 * and the page is a layer of its own that would snap from a rounded origin. A card at exact x is drawn at
 * round_half_up(x), with its fraction f = x − round_half_up(x) in [-0.5, 0.5). An element `off` px into it is drawn
 * at round_half_up(x) + [snap] (f, off), which Vitro's whole-px card and whole-px offsets miss by a px when the two
 * fractions add across a half: the w150 second tile of a horizontal stack at 1207.5 has its icon at 1207.5 + 14.5 =
 * 1222, where 1208 + 15 put it at 1223.
 *
 * The parent that places a card knows its exact x: it gives the card f on its layout params ([Carrier]) each time it
 * measures and places it, from its own f ([of]) and the card's exact offset in it ([place]). A whole-px parent
 * between them (a vertical stack, a wrapper) keeps the fraction, so [of] reads the nearest one up the tree. The
 * border stays at round_half_up(x). Layout only: nothing here runs in bind or draw, allocates or asks for a layout.
 */
internal object ExactOrigin {
    /** Layout params that carry their child's origin fraction, set by the parent that places it, each pass. */
    interface Carrier {
        var originFraction: Float
    }

    fun roundHalfUp(x: Double): Int = floor(x + 0.5).toInt()

    /** [exact] less where it's drawn, round_half_up([exact]): in [-0.5, 0.5). */
    fun fraction(exact: Double): Float = (exact - floor(exact + 0.5)).toFloat()

    /**
     * Where an element [offsetPx] past an origin of fraction [f] is drawn, in px from where the origin is drawn:
     * round_half_up(x + off) − round_half_up(x) for any x of that fraction.
     */
    fun snap(f: Float, offsetPx: Double): Int = floor(f + offsetPx + 0.5).toInt()

    /**
     * [view]'s origin fraction: its own params', else the nearest ancestor's that carries one (a whole-px placement
     * keeps it). 0 at the dashboard ([VitroView]) or the top of the tree.
     */
    fun of(view: View): Float {
        var v: View? = view
        while (v != null && v !is VitroView) {
            (v.layoutParams as? Carrier)?.let { return it.originFraction }
            v = v.parent as? View
        }
        return 0f
    }

    /**
     * Places [child] [exactOffsetPx] (device px, a fraction of one at times) past [parent]'s left: the whole px it's
     * drawn at from [parent]'s left, and the child's own fraction on its params.
     */
    fun place(parent: View, child: View, exactOffsetPx: Double): Int {
        val exact = of(parent) + exactOffsetPx
        (child.layoutParams as? Carrier)?.originFraction = fraction(exact)
        return roundHalfUp(exact)
    }

    /**
     * hui-tile-card's content, from the card's fraction. Its icon is the 1 px border snapped to whole device px, less
     * ha-tile-container's `margin: calc(-1 * var(--ha-card-border-width, 1px))`, plus `.content`'s [padDp] past the
     * card's left (14.5 px at 1.5x), and its name a whole number of px further, so one move of the [content] column
     * puts both where GeckoView draws them: snap(f, offset) less round_half_up(offset), 0 or -1 px. Called right after
     * the card lays its content out, each pass.
     */
    fun alignTile(card: CardSurface, content: View, borderDp: Float, padDp: Float) {
        val f = of(card)
        if (f == 0f) return
        val dp = card.resources.displayMetrics.density
        val offset = card.paddingLeft - borderDp * dp + padDp * dp.toDouble()
        val delta = snap(f, offset) - roundHalfUp(offset)
        if (delta != 0) content.layout(content.left + delta, content.top, content.right + delta, content.bottom)
    }
}

/** A [HorizontalStackRow]'s child params: a [LinearLayout.LayoutParams] that carries the child's origin fraction. */
internal class CarrierParams : LinearLayout.LayoutParams, ExactOrigin.Carrier {
    override var originFraction = 0f

    constructor(width: Int, height: Int) : super(width, height)
    constructor(source: android.view.ViewGroup.LayoutParams) : super(source)
    constructor(source: LinearLayout.LayoutParams) : super(source)
}
