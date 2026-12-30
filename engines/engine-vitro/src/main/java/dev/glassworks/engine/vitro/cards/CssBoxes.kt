/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.startLinesAt
import kotlin.math.abs

/**
 * A column of one-line CSS boxes, each [line]'s `line-height` in device px, laid out as GeckoView lays out block
 * lines: each at its fractional top snapped to the nearest px, and the column as tall as their sum rounded, where each
 * TextView alone rounds its own box up (22.4 + 14.4 px at 1.5x: 55 px, not 34 + 22). A line that isn't one box of its
 * line height (wrapped, or resized by card-mod) lays the column out as a [LinearLayout] does.
 */
internal open class CssLinesColumn(context: Context) : TileLabelColumn(context) {
    /** Remeasure the lines when a stack changes their origin without changing their width. */
    class FromOrigin(context: Context) : CssLinesColumn(context), dev.glassworks.engine.vitro.ui.MeasuresFromOriginY

    private val lineHeights = HashMap<View, Float>()

    /** The gravity last set: [LinearLayout.getGravity] is API 24, and the legacy build runs on API 23. */
    private var cssGravity = Gravity.START or Gravity.TOP

    override fun setGravity(gravity: Int) {
        super.setGravity(gravity)
        cssGravity = gravity
    }

    /** [v]'s CSS line box, [px] device px tall, or each of its lines' where it has several. */
    fun line(v: View, px: Float) {
        lineHeights[v] = px
    }

    /**
     * Where the first line box's top is in the page, px from where this view is drawn: its texts' baselines then go to the
     * px nearest their exact places ([startLinesAt]). Null leaves each text on whole px of its own.
     */
    var originPx: (() -> Float)? = null

    private fun height(v: View): Float? = lineHeights[v]?.let { px -> px * ((v as? TextView)?.lineCount?.coerceAtLeast(1) ?: 1) }

    /** Before the measure: a text above another is one line. */
    private fun startLines(origin: Float) {
        var top = 0f
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            (c as? TextView)?.startLinesAt(origin + top - Math.round(top))
            top += lineHeights[c] ?: return
        }
    }

    /** The visible children and their line heights, or null when one isn't a single line box of it. */
    private fun lines(): List<Pair<View, Float>>? {
        if (orientation != VERTICAL) return null
        val out = ArrayList<Pair<View, Float>>()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lh = height(c) ?: return null
            val lp = c.layoutParams as MarginLayoutParams
            if (lp.topMargin != 0 || lp.bottomMargin != 0 || kotlin.math.abs(c.measuredHeight - lh) >= if (originPx == null) 1f else 1.5f) return null
            out += c to lh
        }
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val before = originPx?.invoke()
        if (before != null) startLines(before)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Wrapping can change the centered block's top. Its width and breaks stay the same.
        val after = originPx?.invoke()
        if (after != null && after != before) {
            startLines(after)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        val ls = lines() ?: return
        setMeasuredDimension(measuredWidth, paddingTop + paddingBottom + Math.round(ls.sumOf { it.second.toDouble() }).toInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val ls = lines() ?: return super.onLayout(changed, l, t, r, b)
        val inner = r - l - paddingLeft - paddingRight
        val centered = cssGravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.CENTER_HORIZONTAL
        var top = 0f
        for ((c, lh) in ls) {
            val y = paddingTop + Math.round(top)
            val x = paddingLeft + if (centered) ((inner - c.measuredWidth) / 2).coerceAtLeast(0) else 0
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            top += lh
        }
    }
}

/**
 * A box that centres its children as a browser snaps a centred box: at half a px, down and right (`(63 - 24) / 2` is
 * 19.5, which GeckoView draws at 20), where Android's gravity floors it to 19.
 */
internal open class CssCenterBox(context: android.content.Context) : FrameLayout(context) {
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left - paddingLeft - paddingRight
        val h = bottom - top - paddingTop - paddingBottom
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val x = paddingLeft + Math.floorDiv(w - c.measuredWidth + 1, 2)
            val y = paddingTop + Math.floorDiv(h - c.measuredHeight + 1, 2)
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
        }
    }
}
