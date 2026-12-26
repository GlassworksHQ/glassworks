/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactRow
import dev.glassworks.engine.vitro.ui.pageRtl

/** A cell in a row of [LayoutCardView]: its params carry the fraction of its left edge and its exact width. */
internal open class LayoutCellParams(source: LinearLayout.LayoutParams) : ExactRow.RowParams(source), ExactOrigin.WidthCarrier {
    override var originFraction = 0f
    override var exactWidthPx = Float.NaN
    override var widthKnown = false
}

/**
 * The content box of a [LayoutCardView], across: from [left] to [right] in device px past the view's own left edge, with
 * its fractions. GeckoView lays grid tracks, gaps, margins and paddings out uncut and rounds each edge once, where it
 * falls on the page. Cut one by one to whole px they add up from column to column: at 1.33x the third of three 1fr
 * columns stood 5 px too far left (#3493). [hostPx] is the view's own width, uncut, [origin] is the view's own fraction ([ExactOrigin.of]), [known] whether its
 * width is HA's and not the view's whole px.
 */
internal data class LayoutCells(val hostPx: Double, val left: Double, val right: Double, val origin: Float, val known: Boolean, val rtl: Boolean) {
    /** A card [start] to [end] device px from where the row starts to read, with its physical margins [ml] and [mr]. */
    class Cell(val view: View, val start: Double, val end: Double, val ml: Double, val mr: Double)

    /** Its width in CSS px, a whole number of app units (1/60 px). */
    fun widthCss(dp: Float): Float = cssPx(right - left, dp)

    /** Puts [cells], in reading order, where they fall in [row], a horizontal row over the whole px box of [host], [measuredPx] wide. */
    fun place(host: View, measuredPx: Int, row: View, cells: List<Cell>) {
        val rowWidth = measuredPx - host.paddingLeft - host.paddingRight
        var at = 0
        for (c in cells) {
            val x0 = (if (rtl) right - c.end else left + c.start) + c.ml
            val x1 = maxOf(x0, (if (rtl) right - c.start else left + c.end) - c.mr)
            val from = ExactOrigin.roundHalfUp(origin + x0) - host.paddingLeft
            val to = ExactOrigin.roundHalfUp(origin + x1) - host.paddingLeft
            // The row lays its cells out in reading order and is mirrored after: from its right edge then.
            val start = if (rtl) rowWidth - to else from
            (c.view.layoutParams as LayoutCellParams).apply {
                width = to - from
                weight = 0f
                marginStart = start - at
                marginEnd = 0
                // Android reads them only as left and right margins, which it works out when the params are set.
                resolveLayoutDirection(row.layoutDirection)
            }
            at = start + to - from
            ExactOrigin.give(c.view, ExactOrigin.fraction(origin + x0), (x1 - x0).toFloat(), known)
        }
        row.forceLayout()
    }

    companion object {
        fun cssPx(px: Double, dp: Float): Float = Math.round(px / dp * 60) / 60f

        /** The box of [host], measured [measuredPx] wide, inside paddings of [leftDp] and [rightDp] CSS px. */
        fun of(host: View, measuredPx: Int, leftDp: Float, rightDp: Float): LayoutCells {
            val dp = host.resources.displayMetrics.density.toDouble()
            val exact = ExactOrigin.exactWidthOf(host, measuredPx)
            val width = exact?.toDouble() ?: measuredPx.toDouble()
            return LayoutCells(
                width, leftDp * dp, width - rightDp * dp,
                ExactOrigin.of(host), exact != null && ExactOrigin.knowsWidth(host), pageRtl(host),
            )
        }
    }
}

/** A card of a plain grid: its first track when `grid-column` names one, how many it spans, and whether it had a cell when last dealt. */
internal class GridCard(val view: View, val start: Int?, val span: Int, var dealt: Boolean = true)

/** What a row of a plain grid holds: a [card], or a filler for tracks left free (null), in [span] tracks from [first]. */
internal class DealtCell(val card: GridCard?, val first: Int, val span: Int)

/**
 * Deals [cards] into rows of [cols] tracks as CSS places them (css-grid-1 §8.5, sparse): one after the other, in its own
 * column when it names one, in the next row where it doesn't fit. A hidden card (`display: none`, not [GridCard.dealt])
 * takes no cell and the next one moves up; it's kept in the row it comes in, where it's looked at again when it shows.
 */
internal fun dealRows(cards: List<GridCard>, cols: Int): List<List<DealtCell>> {
    val rows = ArrayList<ArrayList<DealtCell>>()
    var used = 0
    fun close() {
        if (used in 1 until cols) rows.last() += DealtCell(null, used, cols - used)
    }
    for (c in cards) {
        val full = used + c.span > cols || (c.start != null && c.start < used)
        if (rows.isEmpty() || c.dealt && full) {
            close()
            rows += ArrayList<DealtCell>()
            used = 0
        }
        val row = rows.last()
        if (!c.dealt) {
            row += DealtCell(c, minOf(used, cols - c.span), c.span)
            continue
        }
        if (c.start != null && c.start > used) {
            row += DealtCell(null, used, c.start - used)
            used = c.start
        }
        row += DealtCell(c, used, c.span)
        used += c.span
    }
    close()
    return rows
}
