/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup

/**
 * A card that knows its CSS min-content width: the narrowest it lays out without overflowing, what a CSS grid track
 * sized `auto` or `1fr` (`minmax(auto, 1fr)`) never goes below ([LayoutCardView]'s grid layout). Android has no such
 * measure, and measuring a view at an unspecified width answers its max-content instead (a paragraph on one line),
 * so only cards that can tell implement it: an island ([WebIslandCardView]) asks its own page, which lays the card out
 * as HA's browser does.
 */
interface CssMinContent {
    /** The card's min-content width in px, or 0 while unknown (a grid track then takes none from it). */
    fun minContentWidthPx(): Int

    /** [minContentWidthPx] uncut, device px, for a grid that adds columns up. */
    fun minContentExactPx(): Float = minContentWidthPx().toFloat()

    /** The card's max-content width in px, for `auto` grid tracks; defaults to [minContentWidthPx]. */
    fun maxContentWidthPx(): Int = minContentWidthPx()

    /** A container asks for it: a card that measures it only on request starts now. */
    fun wantMinContent() {}

    companion object {
        /**
         * The card [view] holds, through the single-child frames a card is built in (a card-mod `margin`, the guard
         * round a card that isn't a surface), or null: a container of several cards, or a card that can't tell.
         */
        fun find(view: View): CssMinContent? {
            var v: View? = view
            while (v != null) {
                if (v is CssMinContent) return v
                v = (v as? ViewGroup)?.takeIf { it.childCount == 1 }?.getChildAt(0)
            }
            return null
        }

        /** [view]'s min-content width in px, the frames round its card included (their padding and the card's margins). */
        fun widthPx(view: View): Int = measureThroughFrames(view) { it.minContentWidthPx().toFloat() }.toInt()

        /** [widthPx] uncut. */
        fun exactWidthPx(view: View): Float = measureThroughFrames(view) { it.minContentExactPx() }

        /** [view]'s max-content width in px, the frames round its card included (their padding and the card's margins). */
        fun maxWidthPx(view: View): Int = measureThroughFrames(view) { it.maxContentWidthPx().toFloat() }.toInt()

        private fun measureThroughFrames(view: View, pick: (CssMinContent) -> Float): Float {
            var v: View? = view
            var frames = 0
            while (v != null) {
                if (v is CssMinContent) return pick(v).takeIf { it > 0f }?.let { it + frames } ?: 0f
                val g = (v as? ViewGroup)?.takeIf { it.childCount == 1 } ?: return 0f
                val child = g.getChildAt(0)
                val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
                frames += g.paddingLeft + g.paddingRight + (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
                v = child
            }
            return 0f
        }

        /**
         * Read-only natural unwrapped width of [view]: never calls `View.measure`, so sibling cards in `auto` grid
         * columns keep their measured widths and ellipsized text layouts across re-measure passes.
         */
        internal fun naturalWidthPx(view: View): Int {
            if (view.visibility == View.GONE) return 0
            if (view is EntityRowView) return view.naturalWidthPx()
            if (view is HaSwitchView) return view.naturalWidthPx
            if (view is android.widget.TextView) {
                val textW = kotlin.math.ceil(android.text.Layout.getDesiredWidth(view.text, view.paint).toDouble()).toInt()
                return textW + view.compoundPaddingLeft + view.compoundPaddingRight
            }
            if (view is android.widget.LinearLayout) {
                if (view.orientation == android.widget.LinearLayout.HORIZONTAL) {
                    var total = view.paddingLeft + view.paddingRight
                    for (i in 0 until view.childCount) {
                        val c = view.getChildAt(i)
                        if (c.visibility == View.GONE) continue
                        val lp = c.layoutParams as? ViewGroup.MarginLayoutParams
                        total += (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
                        total += if (lp != null && lp.width > 0) lp.width else naturalWidthPx(c)
                    }
                    return total
                }
                var widest = 0
                for (i in 0 until view.childCount) {
                    val c = view.getChildAt(i)
                    if (c.visibility == View.GONE) continue
                    val lp = c.layoutParams as? ViewGroup.MarginLayoutParams
                    val cw = (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0) +
                        if (lp != null && lp.width > 0) lp.width else naturalWidthPx(c)
                    if (cw > widest) widest = cw
                }
                return widest + view.paddingLeft + view.paddingRight
            }
            if (view is ViewGroup) {
                var widest = 0
                for (i in 0 until view.childCount) {
                    val c = view.getChildAt(i)
                    if (c.visibility == View.GONE) continue
                    val lp = c.layoutParams as? ViewGroup.MarginLayoutParams
                    val cw = (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0) +
                        if (lp != null && lp.width > 0) lp.width else naturalWidthPx(c)
                    if (cw > widest) widest = cw
                }
                return widest + view.paddingLeft + view.paddingRight
            }
            return view.layoutParams?.width?.takeIf { it > 0 }
                ?: view.minimumWidth.takeIf { it > 0 }
                ?: view.measuredWidth
        }
    }
}
