/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.GeckoMiddleIcon
import dev.glassworks.engine.vitro.cards.GeckoSnap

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

    /**
     * Layout params that carry their child's exact-top fraction ([ofY]), set by the parent that stacks it as it measures
     * it: a sections grid's cell ([HaGridLayout.LayoutParams]), a sections sidebar's section ([SidebarColumn]).
     */
    interface CarrierY {
        var originFractionY: Float
    }

    /**
     * 1/9600 device px. An app unit (1/60 CSS px) is `densityDpi` of them, so every position GeckoView lays out is a
     * whole number of them, thirds and 40ths of a px included. Rounding happens on those whole numbers, never on a
     * float a hair short of a tie (#2921 review: 1/3 px is 0.33333334 as a Float).
     */
    private const val UNIT = 9600L

    private fun units(px: Double): Long = Math.round(px * UNIT)

    private fun halfUp(units: Long): Long = Math.floorDiv(units + UNIT / 2, UNIT)

    fun roundHalfUp(x: Double): Int = halfUp(units(x)).toInt()

    /** [exact] less where it's drawn, round_half_up([exact]): in [-0.5, 0.5). */
    fun fraction(exact: Double): Float {
        val u = units(exact)
        return (u - halfUp(u) * UNIT).toFloat() / UNIT
    }

    /**
     * Where an element [offsetPx] past an origin of fraction [f] is drawn, in px from where the origin is drawn:
     * round_half_up(x + off) − round_half_up(x) for any x of that fraction.
     */
    fun snap(f: Float, offsetPx: Double): Int = halfUp(units(f + offsetPx)).toInt()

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
     * [view]'s vertical origin fraction: the exact-top fraction the nearest stacking parent up the tree gave it
     * ([CarrierY]: a grid cell, a sidebar section), 0 at the dashboard. A section placed at 74.4 px rounds its own rows
     * from 0.4, as GeckoView rounds their edges on the page (#3007 review). Layout only, no allocation.
     */
    fun ofY(view: View): Float {
        var v: View? = view
        while (v != null && v !is VitroView) {
            (v.layoutParams as? CarrierY)?.let { return it.originFractionY }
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
        give(child, fraction(exact))
        return roundHalfUp(exact)
    }

    /**
     * Gives [child] its fraction [f]. A new one lays it and what's in it out again (#2921 review): a card whose
     * fraction changes and whose whole-px bounds don't would otherwise keep its content, since View skips measure and
     * layout at the same specs and bounds. Flags only: no layout request up the tree, no allocation.
     */
    fun give(child: View, f: Float, exactWidthPx: Float = Float.NaN) {
        val c = child.layoutParams as? Carrier ?: return
        // A stack card's exact width (#2919) is read the same way: a new one lays it out again too.
        val p = c as? CarrierParams
        val sameWidth = p == null || p.exactWidthPx == exactWidthPx || (p.exactWidthPx.isNaN() && exactWidthPx.isNaN())
        if (c.originFraction == f && sameWidth) return
        c.originFraction = f
        p?.exactWidthPx = exactWidthPx
        relayout(child)
    }

    /**
     * Lays [v] and what's in it out again on the next pass, at the same specs and bounds too: flags only, no layout
     * request up the tree, no allocation. For what's read as it measures and lays out (a fraction, an exact width).
     */
    fun relayout(v: View) {
        v.forceLayout()
        if (v is ViewGroup) for (i in 0 until v.childCount) relayout(v.getChildAt(i))
    }

    /**
     * [relayout] for a new vertical fraction, only on what reads it and the views between: a card that reads it as it
     * measures ([MeasuresFromOriginY]) or lays out ([LaysOutFromOriginY]), and down to the grids and stacks in [v]
     * ([HandsOnOriginY]), each of which measures again and lays out only the cards whose own fraction it changes. A card
     * that doesn't read it keeps its measure, stretched in its row too (#3235 review). Whether anything in [v] reads it.
     */
    fun relayoutY(v: View): Boolean {
        if (v is HandsOnOriginY) {
            v.forceLayout()
            v.fractionOnly = true
            return true
        }
        var reads = v is MeasuresFromOriginY || v is LaysOutFromOriginY
        if (v is ViewGroup) for (i in 0 until v.childCount) if (relayoutY(v.getChildAt(i))) reads = true
        if (reads) v.forceLayout()
        return reads
    }

    /**
     * [view]'s exact width, device px, when it spans a cell whose exact width its placing parent knows: a sections cell's
     * [HaGridLayout.LayoutParams.exactWidthCss], a horizontal stack card's [CarrierParams.exactWidthPx] (#2919: the
     * stack's `flex: 1 1 0` share, 106.5 px where the card is laid out 107). The whole-px paddings and margins between
     * them come off, when they add up to that cell's rounded width; null otherwise, and at the dashboard ([VitroView]).
     * Layout only, no allocation.
     */
    fun exactWidthOf(view: View): Float? {
        var insets = 0
        var v: View = view
        while (v !is VitroView) {
            val lp = v.layoutParams
            val exact = when (lp) {
                is HaGridLayout.LayoutParams -> lp.exactWidthCss * v.resources.displayMetrics.density
                is CarrierParams -> lp.exactWidthPx
                else -> null
            }
            if (exact != null) return if (!exact.isNaN() && view.width + insets == v.width) exact - insets else null
            if (lp is android.view.ViewGroup.MarginLayoutParams) insets += lp.leftMargin + lp.rightMargin
            val parent = v.parent as? View ?: return null
            insets += parent.paddingLeft + parent.paddingRight
            v = parent
        }
        return null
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

    /**
     * hui-tile-card's icon glyph, from the card's exact-top fraction (#3277). The 36 px shape ([frame]) sits a whole
     * 15 device px under the card's top at 1.5x and stays there; its 24 px svg sits [tileSvgOffset] further down, a
     * fraction past a whole px, and GeckoView snaps it from the card's exact top: a tile at 86.4 draws its glyph at
     * round_half_up(86.4 + 24.125) = 111, where Vitro's whole card put it at 110 (`sections-sidebar-tabs`' Back door).
     * Moves only the [glyph] in its wrap, to the wrap's padding plus snap(f, offset) less round_half_up(offset), so a
     * pass that lays nothing out again leaves it where it is. [face] is the card's font. Layout only, no allocation.
     */
    fun alignTileIconY(card: View, frame: View?, glyph: View, face: Typeface?) {
        val wrap = glyph.parent as? View ?: return
        var top = 0
        var v: View = frame ?: return
        while (v !== card) {
            top += v.top
            v = v.parent as? View ?: return
        }
        val exact = top + tileSvgOffset(face, card.resources.displayMetrics.density)
        val at = wrap.paddingTop + snap(ofY(card), exact) - roundHalfUp(exact)
        if (glyph.top != at) glyph.layout(glyph.left, at, glyph.right, at + glyph.height)
    }

    private var svgFace: Typeface? = null
    private var svgDp = 0f
    private var svgPx = 0.0

    /**
     * How far hui-tile-card's 24 px svg sits under its 36 px shape's top, device px, in the card's [face]: 6 CSS px and
     * half of what the line it sits on adds. ha-state-icon is a flex item of the shape (`.container ::slotted([slot=icon])
     * { display: flex }`), so its ha-icon is a block whose one line holds the svg (`ha-svg-icon`: `inline-flex`,
     * `vertical-align: middle`) beside the strut of the page's 14 px font at `line-height: 1.6` (`--ha-font-size-m`,
     * `--ha-line-height-normal`). The strut reaches above the svg's top by its ascent over the line (GeckoView's, rounded
     * out to device px) less 12 px and half the x-height: 0.25 device px for Roboto at 1.5x, which GeckoView lays out as
     * 10 app units. The line is that much taller than 24 px with the svg at its foot, and the shape centres it, so the
     * svg sits half of it, 5 app units (1/12 CSS px), under 6 px: 24.125 device px under the card's top, as #3285's
     * device run (50690721422) read on every standard tile of nine screens, where the boxes alone add up to 24.0.
     * Kept for the last face and density, so a layout pass allocates nothing.
     */
    fun tileSvgOffset(face: Typeface?, dp: Float): Double {
        if (face === svgFace && dp == svgDp) return svgPx
        val paint = android.graphics.Paint().apply {
            typeface = face
            textSize = 14f * dp
        }
        val fm = paint.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, paint.textSize, 1.6f * paint.textSize, face)
        val reach = (above - 12f * dp - GeckoMiddleIcon.xHeight(paint) / 2f).coerceAtLeast(0f)
        val perPx = GeckoSnap.perPx(dp)
        svgPx = 6.0 * dp + Math.round(reach * perPx) / 2.0 / perPx
        svgFace = face
        svgDp = dp
        return svgPx
    }

    /**
     * The name and state lines of a tile whose content [alignTile] just placed, drawn from the content's exact origin
     * (#2230): the same offset unsnapped. GeckoView snaps the icon's box but draws text glyphs at the fraction, so
     * each line gets what the snap took as its draw-time origin ([GeckoCutText.textOriginPx]): −0.5 px for a card at a
     * whole px at 1.5x (14.5 drawn at 15), 0 where the fraction lands the content on a whole px. Layout only.
     */
    fun alignTileText(card: CardSurface, borderDp: Float, padDp: Float, name: View, state: View) {
        val dp = card.resources.displayMetrics.density
        val f = of(card)
        val offset = card.paddingLeft - borderDp * dp + padDp * dp.toDouble()
        val origin = (f + offset - snap(f, offset)).toFloat()
        (name as? GeckoCutText)?.textOriginPx = origin
        (state as? GeckoCutText)?.textOriginPx = origin
    }
}

/** A [HorizontalStackRow]'s child params: a [LinearLayout.LayoutParams] that carries the child's origin fraction. */
internal class CarrierParams : LinearLayout.LayoutParams, ExactOrigin.Carrier {
    override var originFraction = 0f

    /** The card's exact width, device px, as the stack shares it ([HorizontalStackRow]); NaN when it isn't known. */
    var exactWidthPx = Float.NaN

    constructor(width: Int, height: Int) : super(width, height)
    constructor(source: android.view.ViewGroup.LayoutParams) : super(source)
    constructor(source: LinearLayout.LayoutParams) : super(source)
}
