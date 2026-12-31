/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lays out `position: absolute` items inside `custom:button-card` (`name`, `state`, `label`, and `custom_fields`):
 * - Insets, margins, and percentages use `ha-card`'s padding box ([cardW]×[cardH]).
 * - An axis with neither inset aligns inside `#container` ([w]×[h]) via `justify-self`/`align-self`.
 * - With both insets set, `auto`/`normal` stretches while `center` (button-card's default on `#name`/`#state`/`#label`)
 *   keeps content size and centers in the inset box (Gecko 129+, verified in Firefox 162 / GeckoView 144 & 159).
 * - With one inset set, wrapping text shrinks to the remaining inset room; `white-space: nowrap` keeps its unwrapped
 *   min-content width capped only by `max-width` (CSS 2.1 §10.3.7).
 */
internal object ButtonCardAbsolute {
    fun measure(
        v: View,
        p: ButtonGridLayout.Params,
        cardW: Int,
        cardH: Int,
        cardLeft: Int,
        cardTop: Int,
        w: Int,
        h: Int,
        rtl: Boolean,
        dp: Float,
        justifyItems: String?,
        alignItems: String,
        padW: Int,
        padH: Int,
        margins: IntArray,
        px: (Float) -> Int,
        align: (View, ButtonGridLayout.Params, Int) -> Unit = { _, _, _ -> },
    ) {
        val (t, r, b, l) = p.insets.map { it?.takeIf { i -> !i.isAuto } }
        val lPx = l?.let { px(it.px(cardW / dp, p.fontPx)) }
        val rPx = r?.let { px(it.px(cardW / dp, p.fontPx)) }
        val tPx = t?.let { px(it.px(cardH / dp, p.fontPx)) }
        val bPx = b?.let { px(it.px(cardH / dp, p.fontPx)) }
        val boxJustify = p.justifySelf?.takeIf { it != "auto" && it != "normal" } ?: "stretch"
        val boxAlign = p.alignSelf?.takeIf { it != "auto" && it != "normal" } ?: "stretch"
        val staticJustify = p.justifySelf?.takeIf { it != "auto" } ?: justifyItems ?: "stretch"
        val staticAlign = p.alignSelf?.takeIf { it != "auto" } ?: alignItems
        val maxW = p.maxWidth?.let { px(it.px(cardW / dp, p.fontPx)) + padW } ?: Int.MAX_VALUE
        val minW = p.minWidth?.let { px(it.px(cardW / dp, p.fontPx)) + padW } ?: 0
        val maxH = p.maxHeight?.let { px(it.px(cardH / dp, p.fontPx)) + padH } ?: Int.MAX_VALUE
        val minH = p.minHeight?.let { px(it.px(cardH / dp, p.fontPx)) + padH } ?: 0
        val staticEdge = if (lPx == null && rPx == null) (if (rtl) cardW - cardLeft - w else cardLeft) else 0
        val availW = (cardW - (lPx ?: 0) - (rPx ?: 0) - staticEdge - margins[1] - margins[3]).coerceAtLeast(0)
        val availH = (cardH - (tPx ?: 0) - (bPx ?: 0) - margins[0] - margins[2]).coerceAtLeast(0)
        val nowrap = v is TextView && v.maxLines == 1
        val emptyText = v is TextView && v.text.isEmpty()
        val wSpec = when {
            p.cssWidth != null -> MeasureSpec.makeMeasureSpec(max(minW, min(px(p.cssWidth!!.px(cardW / dp, p.fontPx)) + padW, maxW)).coerceAtLeast(0), MeasureSpec.EXACTLY)
            lPx != null && rPx != null && boxJustify == "stretch" && !p.fitContent -> MeasureSpec.makeMeasureSpec(max(max(minW, padW), min(availW, maxW)).coerceAtLeast(0), MeasureSpec.EXACTLY)
            nowrap -> if (maxW < Int.MAX_VALUE) MeasureSpec.makeMeasureSpec(maxW.coerceAtLeast(0), MeasureSpec.AT_MOST) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            else -> {
                val minContent = if (v is TextView) v.buttonMinContentWidth() + padW else padW
                MeasureSpec.makeMeasureSpec(max(padW, min(max(availW, minContent), maxW)), MeasureSpec.AT_MOST)
            }
        }
        val hSpec = when {
            p.cssHeight != null -> MeasureSpec.makeMeasureSpec(max(minH, min(px(p.cssHeight!!.px(cardH / dp, p.fontPx)) + padH, maxH)).coerceAtLeast(0), MeasureSpec.EXACTLY)
            tPx != null && bPx != null && boxAlign == "stretch" && !p.fitContentHeight -> MeasureSpec.makeMeasureSpec(max(max(minH, padH), min(availH, maxH)).coerceAtLeast(0), MeasureSpec.EXACTLY)
            emptyText -> MeasureSpec.makeMeasureSpec(max(minH, min(padH, maxH)).coerceAtLeast(0), MeasureSpec.EXACTLY)
            maxH < Int.MAX_VALUE -> MeasureSpec.makeMeasureSpec(max(minH, maxH).coerceAtLeast(0), MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        }
        align(v, p, if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(wSpec))
        v.measure(wSpec, hSpec)
        if (minW > 0 && v.measuredWidth < minW) {
            align(v, p, minW)
            v.measure(MeasureSpec.makeMeasureSpec(minW, MeasureSpec.EXACTLY), hSpec)
        }
        if (minH > 0 && v.measuredHeight < minH) {
            v.measure(
                MeasureSpec.makeMeasureSpec(v.measuredWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(minH, MeasureSpec.EXACTLY),
            )
        }
        val autoL = p.margins.getOrNull(3)?.isAuto == true
        val autoR = p.margins.getOrNull(1)?.isAuto == true
        val autoT = p.margins.getOrNull(0)?.isAuto == true
        val autoB = p.margins.getOrNull(2)?.isAuto == true
        val selfJustifyExplicit = p.justifySelf != null && p.justifySelf != "auto"
        val selfAlignExplicit = p.alignSelf != null && p.alignSelf != "auto"
        p.x = when {
            lPx != null && rPx != null -> {
                val free = availW - v.measuredWidth
                val off = if (free > 0 && (autoL || autoR)) autoMargin(free, autoL, autoR) else alignHorizontal(free, boxJustify, rtl)
                val rawX = lPx + margins[3] + off
                (if (free < 0 && selfJustifyExplicit) clampOverflow(rawX, margins[3], cardW - v.measuredWidth - margins[1], rtl) else rawX) - cardLeft
            }
            lPx != null -> lPx + margins[3] - cardLeft
            rPx != null -> cardW - cardLeft - rPx - margins[1] - v.measuredWidth
            else -> margins[3] + alignHorizontal(w - margins[1] - margins[3] - v.measuredWidth, staticJustify, rtl)
        }
        p.y = when {
            tPx != null && bPx != null -> {
                val free = availH - v.measuredHeight
                val off = if (free > 0 && (autoT || autoB)) autoMargin(free, autoT, autoB) else alignVertical(free, boxAlign)
                val rawY = tPx + margins[0] + off
                (if (free < 0 && selfAlignExplicit) clampOverflow(rawY, margins[0], cardH - v.measuredHeight - margins[2]) else rawY) - cardTop
            }
            tPx != null -> tPx + margins[0] - cardTop
            bPx != null -> cardH - cardTop - bPx - margins[2] - v.measuredHeight
            else -> margins[0] + alignVertical(h - margins[0] - margins[2] - v.measuredHeight, staticAlign)
        }
    }

    /** CSS Box Alignment safe-overflow shift inside the containing block: keeps the start edge when the item exceeds it. */
    private fun clampOverflow(raw: Int, startEdge: Int, endEdge: Int, rtl: Boolean = false): Int =
        if (rtl) raw.coerceAtLeast(startEdge).coerceAtMost(endEdge)
        else raw.coerceAtMost(endEdge).coerceAtLeast(startEdge)

    private fun autoMargin(free: Int, before: Boolean, after: Boolean): Int =
        if (before && after) free / 2 else if (before) free else 0

    private fun alignHorizontal(free: Int, justify: String, rtl: Boolean): Int = when (justify) {
        "left" -> 0
        "right" -> free
        "end", "self-end", "flex-end" -> if (rtl) 0 else free
        "center" -> (free / 2f).roundToInt()
        else -> if (rtl) free else 0
    }

    private fun alignVertical(free: Int, align: String): Int = when (align) {
        "start", "self-start", "flex-start", "baseline" -> 0
        "end", "self-end", "flex-end" -> free
        "center" -> Math.floorDiv(free + 1, 2)
        else -> 0
    }

    /** CSS 2.1 Appendix E painting order: non-positioned items first in DOM order, then positioned (`absolute`/`relative`). */
    fun drawingOrder(grid: ButtonGridLayout, childCount: Int, drawingPosition: Int): Int {
        var pos = 0
        for (pass in 0..1) {
            for (i in 0 until childCount) {
                val p = grid.getChildAt(i).layoutParams as? ButtonGridLayout.Params
                val positioned = p != null && (p.positionAbsolute || p.positionRelative)
                if (positioned == (pass == 1) && pos++ == drawingPosition) return i
            }
        }
        return drawingPosition
    }
}
