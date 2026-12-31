/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoCutTransforms
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.NativeCut
import kotlin.math.ceil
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
        var hSpec = when {
            p.cssHeight != null -> MeasureSpec.makeMeasureSpec(max(minH, min(px(p.cssHeight!!.px(cardH / dp, p.fontPx)) + padH, maxH)).coerceAtLeast(0), MeasureSpec.EXACTLY)
            tPx != null && bPx != null && boxAlign == "stretch" && !p.fitContentHeight -> MeasureSpec.makeMeasureSpec(max(max(minH, padH), min(availH, maxH)).coerceAtLeast(0), MeasureSpec.EXACTLY)
            emptyText -> MeasureSpec.makeMeasureSpec(max(minH, min(padH, maxH)).coerceAtLeast(0), MeasureSpec.EXACTLY)
            maxH < Int.MAX_VALUE -> MeasureSpec.makeMeasureSpec(max(minH, maxH).coerceAtLeast(0), MeasureSpec.AT_MOST)
            else -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        }
        if (MeasureSpec.getMode(wSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getMode(hSpec) != MeasureSpec.EXACTLY &&
            isSingleWordOverflow(v, MeasureSpec.getSize(wSpec) - padW)
        ) {
            v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), hSpec)
            hSpec = MeasureSpec.makeMeasureSpec(max(minH, min(v.measuredHeight, maxH)).coerceAtLeast(0), MeasureSpec.EXACTLY)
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
        relaxEndPadding(v, p, v.measuredWidth, v.measuredHeight, rtl)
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

    internal class SavedPad(
        val l: Int,
        val t: Int,
        val r: Int,
        val b: Int,
        val gravity: Int,
        val clip: Boolean?,
        val ellipsize: TextUtils.TruncateAt?,
        val maxLines: Int?,
        val lineCount: Int,
    )

    internal fun isSingleWord(text: CharSequence): Boolean =
        text.isNotEmpty() && text.none { it == ' ' || it == '\n' || it == '\r' || it == '\t' || it == '-' || it == '\u00AD' }

    internal fun isSingleWordOverflow(v: View, availW: Int): Boolean =
        v is TextView && v.maxLines != 1 && isSingleWord(v.text) &&
            ceil(Layout.getDesiredWidth(v.text, v.paint)).toInt() > availW

    /** Restores any end/bottom padding reduced for overflow drawing so the next measure sees CSS paddings. */
    fun restorePadding(grid: ButtonGridLayout) {
        for (i in 0 until grid.childCount) {
            val v = grid.getChildAt(i)
            val p = v.layoutParams as? ButtonGridLayout.Params ?: continue
            val s = p.relaxed ?: continue
            p.relaxed = null
            v.setPadding(s.l, s.t, s.r, s.b)
            if (v is TextView) {
                v.gravity = s.gravity
                if (s.maxLines != null) {
                    v.maxLines = s.maxLines
                    v.setHorizontallyScrolling(s.maxLines == 1)
                }
                if (v is GeckoCutText && s.clip != null) {
                    v.clip = s.clip
                    v.setHorizontallyScrolling(v.maxLines == 1)
                    v.ellipsize = s.ellipsize
                }
            }
        }
    }

    /**
     * CSS `overflow: hidden` clips at the padding edge (`0..w`, `0..h`), whereas Android's `TextView` clips to its
     * content box (`l..w-r`, `t..h-b`). When padding fills or crowds the box so text would clip or vanish, hand the
     * `TextView` less bottom/end padding while keeping the first line at `(startPad, topPad)`, in both LTR and RTL.
     * For wrapped (`white-space: normal`/`pre-wrap`) text, horizontal relaxation runs only for a single unbreakable
     * word so multi-word lines keep CSS wrapping and alignment.
     */
    fun relaxEndPadding(v: View, p: ButtonGridLayout.Params, w: Int, h: Int, rtl: Boolean) {
        if (v !is TextView || v.text.isEmpty() || w <= 0 || h <= 0) return
        val l = v.paddingLeft
        val t = v.paddingTop
        val r = v.paddingRight
        val b = v.paddingBottom
        val origLines = v.lineCount
        var newL = l
        var newR = r
        var newB = b
        var forceStart = false
        var bareClip = false
        var singleWordWrap = false
        val startPad = if (rtl) r else l
        val endPad = if (rtl) l else r
        val availW = w - l - r
        if (endPad > 0) {
            if (v.maxLines == 1) {
                val desiredW = ceil(Layout.getDesiredWidth(v.text, v.paint)).toInt()
                if (desiredW > availW) {
                    val ellip = v.ellipsize != null || GeckoCutTransforms.isCut(v.transformationMethod)
                    val spills = !ellip || availW <= 0 ||
                        NativeCut.keep(v.text, v.paint, availW.toFloat(), desiredW.toFloat()) == GeckoTextCut.CLIP
                    if (spills) {
                        val newEnd = (w - startPad - desiredW).coerceIn(0, endPad)
                        if (newEnd < endPad) {
                            if (rtl) newL = newEnd else newR = newEnd
                            forceStart = true
                            if (ellip) bareClip = true
                        }
                    }
                }
            } else if (isSingleWord(v.text)) {
                val desiredW = ceil(Layout.getDesiredWidth(v.text, v.paint)).toInt()
                if (desiredW > availW) {
                    val newEnd = (w - startPad - desiredW).coerceIn(0, endPad)
                    if (newEnd < endPad) {
                        if (rtl) newL = newEnd else newR = newEnd
                        forceStart = true
                        singleWordWrap = true
                    }
                }
            }
        }
        val textH = if (singleWordWrap) {
            v.lineHeight
        } else {
            v.layout?.height?.takeIf { it > 0 } ?: v.lineHeight
        }
        if (b > 0 && (v.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP && h - t - b < textH) {
            newB = (h - t - textH).coerceIn(0, b)
        }
        if (newL == l && newR == r && newB == b) return
        val gct = v as? GeckoCutText
        val savedEllip = v.ellipsize ?: if (GeckoCutTransforms.isCut(v.transformationMethod)) TextUtils.TruncateAt.END else null
        p.relaxed = SavedPad(
            l, t, r, b, v.gravity,
            if (bareClip && gct != null) gct.clip else null,
            if (bareClip) savedEllip else null,
            if (singleWordWrap) v.maxLines else null,
            if (singleWordWrap) 1 else origLines,
        )
        if (bareClip && gct != null) {
            gct.clip = true
            gct.ellipsize = null
        }
        if (singleWordWrap) v.maxLines = 1
        v.setPadding(newL, t, newR, newB)
        if (v.maxLines == 1) v.setHorizontallyScrolling(true)
        if (forceStart) {
            v.gravity = (if (rtl) Gravity.RIGHT else Gravity.LEFT) or (v.gravity and Gravity.VERTICAL_GRAVITY_MASK)
        }
        v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }

    /** Recomputes [grid]'s CSS drawing order, toggling custom order and invalidating only when it changes. */
    fun refreshDrawingOrder(grid: ButtonGridLayout, current: IntArray?): IntArray? {
        val next = drawingOrder(grid)
        if (!current.contentEquals(next)) {
            grid.applyDrawingOrder(next != null)
            grid.invalidate()
        }
        return next
    }

    /**
     * CSS 2.1 Appendix E painting order for [grid]: static items (`opacity: 1`, `position: static`) in DOM order, then
     * positioned (`absolute`/`relative`, including `#img-cell`) and translucent (`opacity < 1`) items in DOM order.
     * Returns null when no layered child overlaps a later static sibling, keeping `isChildrenDrawingOrderEnabled` off.
     */
    fun drawingOrder(grid: ButtonGridLayout): IntArray? {
        val n = grid.childCount
        if (n <= 1) return null
        val layered = BooleanArray(n)
        for (i in 0 until n) {
            val v = grid.getChildAt(i)
            val p = v.layoutParams as? ButtonGridLayout.Params ?: continue
            layered[i] = v.visibility != View.GONE && (p.positionAbsolute || p.positionRelative || v.alpha < 1f)
        }
        var needsReorder = false
        for (a in 0 until n) {
            if (!layered[a]) continue
            val va = grid.getChildAt(a)
            for (b in a + 1 until n) {
                if (layered[b]) continue
                val vb = grid.getChildAt(b)
                if (vb.visibility != View.GONE && overlaps(va, vb)) {
                    needsReorder = true
                    break
                }
            }
            if (needsReorder) break
        }
        if (!needsReorder) return null
        val order = IntArray(n)
        var k = 0
        for (i in 0 until n) if (!layered[i]) order[k++] = i
        for (i in 0 until n) if (layered[i]) order[k++] = i
        return order
    }

    private fun overlaps(a: View, b: View): Boolean =
        a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
}

/**
 * ha-card's `line-height: normal` as GeckoView, the panels' engine, lays [tv]'s lines out ([CssLineBoxSpan.normalLine]):
 * 16.8 px Roboto at 1.5x is a 33 device px line (22 CSS px), its 31 px of ascent and descent centered in it, where
 * Blink's line, which rounds the ascent and descent to CSS px, is 20 CSS px. TextView's own line is the 31: a wrapped
 * text's lines are spaced to the 33, and the padding over the first and under the last, returned, makes up the rest.
 */
internal fun normalLines(tv: TextView): Pair<Int, Int> {
    val fm = tv.paint.fontMetrics
    val (line, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize).let { it[0].roundToInt() to it[1] }
    // Against the integer metrics the TextView lays its line out with.
    val fmi = tv.paint.fontMetricsInt
    val extra = line - (fmi.descent - fmi.ascent)
    tv.setLineSpacing(extra.toFloat(), 1f)
    val top = above.roundToInt() + fmi.ascent
    return top to extra - top
}

/**
 * One side of the card's padding, [l], in device px as GeckoView resolves it for a card [wCss] CSS px wide at
 * [dp]: in app units (60 a CSS px), a percentage of the width floored to one, as Gecko computes a percentage of
 * its containing block. Unrounded: the card rounds its edges once ([snapSides]).
 */
internal fun geckoPaddingPx(l: ButtonCardCss.Length, wCss: Float, dp: Float, emPx: Float = 16f): Float {
    val au = if (l.unit == "%") {
        kotlin.math.floor(l.value.toDouble() * wCss.toDouble() * APP_UNITS / 100.0 + 1e-6)
    } else {
        l.px(wCss, emPx).takeIf { it.isFinite() }?.let { Math.round(it * APP_UNITS).toDouble() } ?: 0.0
    }
    return (au.coerceAtLeast(0.0) / APP_UNITS * dp).toFloat()
}

/**
 * The paddings [before] and [after] a box (device px, unrounded) as whole px, its edges snapped once: the content
 * starts at [before] rounded, and [after] takes what rounding the two together adds.
 */
internal fun snapSides(before: Float, after: Float): Pair<Int, Int> {
    val first = before.roundToInt()
    return first to ((before + after).roundToInt() - first)
}

/** Gecko's app units in a CSS px. */
private const val APP_UNITS = 60.0
