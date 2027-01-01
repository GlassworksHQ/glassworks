/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.rtlByHand
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A row whose [gapBefore] is applied to each visible child after the first, so a hidden control leaves no gap before the
 * button the row shows, as `mushroom-button-group` spaces the buttons Mushroom renders and no others.
 */
internal class GapRow(context: Context) : MirrorLinearLayout(context) {
    val gapBefore = java.util.WeakHashMap<View, Int>()

    /**
     * The cells laid out as `mushroom-button-group`'s non-fill buttons (beside the info), each with its `flex-basis` in
     * px: when they and their gaps are wider than the row, each shrinks by its share of the overflow (`flex-shrink: 1`,
     * so in proportion to its basis), down to 0 (`width: 0` leaves no automatic minimum). Mushroom 5.3.0
     * shared/button-group.ts: at a 150 px card the lock's two 36 px buttons and their 10 px gap share a 70 px half,
     * and are 30 px each (device parity run, `w150/mushroom-lock-horizontal-unlocked-open`).
     */
    val flexBasis = java.util.WeakHashMap<View, Int>()

    /**
     * Lays out a filled group (every shown cell weighted alike, `flex-grow: 1` from one basis) as GeckoView does: each
     * cell's exact share of the group's exact width, from the group's exact origin, its edges snapped to the nearest px,
     * half up. [geckoBox] gives (exact left minus this row's, exact width minus this row's, the exact gap). LinearLayout's
     * weights truncate each share and give the rest to the last cell instead: at a 324 px card (density 1.5) the four
     * 101.5 px media buttons from a host at -0.5 px start at 0, 116, 233 and 349 in GeckoView and at 0, 116, 232 and 349
     * in LinearLayout (device parity run 47921266114, `w324/s-mushroom-media-player-media_controls-…`, ink 19.5 %).
     */
    var geckoBox: (() -> DoubleArray?)? = null

    private data class Cell(val view: View, val left: Int, val right: Int, val center: Double)

    /** Snap the button edges once, retaining the unsnapped center for the glyph. */
    private fun snappedCells(w: Int = measuredWidth): List<Cell>? {
        val box = geckoBox?.invoke() ?: return null
        val cells = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }
        if (cells.isEmpty()) return null
        val weights = cells.map { (it.layoutParams as LayoutParams).let { lp -> if (lp.width == 0) lp.weight else 0f } }
        if (weights.any { it <= 0f } || weights.any { it != weights[0] }) return null
        val origin = box[0]
        val gap = box[2]
        val rtl = rtlByHand(this)
        val room = (w - paddingLeft - paddingRight + box[1] - gap * (cells.size - 1)).coerceAtLeast(0.0)
        return cells.mapIndexed { i, c ->
            // Adding repeated thirds loses the half-pixel tie at 324 CSS px; mirror fractional edges before snapping.
            val start = origin + i * gap
            val rawL = start + room * i / cells.size
            val rawR = start + room * (i + 1) / cells.size
            val left = if (rtl) w - paddingLeft - rawR else rawL
            val right = if (rtl) w - paddingLeft - rawL else rawR
            Cell(c, floor(left + 0.5).toInt(), floor(right + 0.5).toInt(), (left + right) / 2)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var shown = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            gapBefore[c]?.let { gap ->
                val lp = c.layoutParams as MarginLayoutParams
                val want = if (shown) gap else 0
                // Through setLayoutParams, which resolves the start margin to a side again.
                if (lp.marginStart != want) c.layoutParams = lp.apply { marginStart = want }
            }
            shown = true
        }
        shrinkToFit(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        snappedCells()?.forEach { (c, left, right) ->
            val w = right - left
            if (c.measuredWidth != w) {
                c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(c.measuredHeight, MeasureSpec.EXACTLY))
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        endControlsAt(b - t)
        val rtl = rtlByHand(this)
        snappedCells(r - l)?.forEach { (c, left, right, center) ->
            val lx = if (rtl) left else paddingLeft + left
            c.layout(lx, c.top, lx + right - left, c.bottom)
            c.snapMushroomButtonGlyph(center, if (rtl) lx else left)
        }
    }

    /** [flexBasis]'s cells at their basis, or shrunk by their share of what the row's width can't hold. */
    private fun shrinkToFit(widthMeasureSpec: Int) {
        if (flexBasis.isEmpty()) return
        val cells = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }
        val bases = cells.mapNotNull { c -> flexBasis[c]?.let { c to it } }
        var over = 0
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val used = cells.sumOf { c ->
                val lp = c.layoutParams as MarginLayoutParams
                (flexBasis[c] ?: lp.width.coerceAtLeast(0)) + lp.marginStart + lp.marginEnd
            }
            over = (used - (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)).coerceAtLeast(0)
        }
        val total = bases.sumOf { it.second }.coerceAtLeast(1)
        for ((c, basis) in bases) {
            val want = (basis - over.toFloat() * basis / total).roundToInt().coerceAtLeast(0)
            // Not set anew, which asks for a layout: the row measures its cells at it next. Asked with no limit first, it's another
            // each time, and a page that measures this as it's laid out never stopped laying out (#4784).
            c.layoutParams.width = want
        }
    }
}

/** MdiIconView floors its inset inside the snapped button. Center its glyph on the original
 * fractional box without moving the hit target. [center] and [snappedLeft] share an origin. */
internal fun View.snapMushroomButtonGlyph(center: Double, snappedLeft: Int) {
    val icon = (this as? FrameLayout)?.getChildAt(0) as? MdiIconView ?: return
    if (icon.glyphPx <= 0f) return
    val inset = floor((icon.width - icon.glyphPx) / 2f).toInt()
    val x = (center - icon.glyphPx / 2).roundToInt() - snappedLeft - inset
    icon.offsetLeftAndRight(x - icon.left)
}
