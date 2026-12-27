/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.ui.Inter
import kotlin.math.max

/**
 * Home Assistant's `ha-grouped-list`: rows in one frame, a line between them, a name over it, their heights unrounded until
 * they're placed ([FractionalColumn]). For whoever draws some: the logbook's detail and an entity's.
 */
internal interface GroupedRows {
    val ctx: VitroCardContext

    /** [tv], its lines as tall as CSS has them: 22.4 px at 14, 19.2 at 12, unrounded until they're placed. [tall]: their `line-height`. */
    fun FractionalColumn.line(size: Float, tv: TextView, lp: LinearLayout.LayoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT), tall: Float = LINE) {
        addView(tv, lp)
        exactHeight(tv) { size * tall * ctx.dp * ctx.theme.fontScale * tv.lineCount }
    }

    fun FractionalColumn.list(list: FractionalColumn) {
        addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        exactHeight(list) { list.exactHeight }
    }

    /** [row], padded [padBlock] above and below what's tallest in it, and at least [minHeight]. [holder] is what stands in the list for it. */
    fun FractionalColumn.row(row: LinearLayout, minHeight: Float, padBlock: Float, holder: View = row) {
        addView(holder, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        exactHeight(holder) { rowHeight(row, minHeight, padBlock) }
    }

    fun rowHeight(row: LinearLayout, minHeight: Float, padBlock: Float): Float {
        val tallest = (0 until row.childCount).maxOf { i -> row.getChildAt(i).let { (it as? FractionalColumn)?.exactHeight ?: it.measuredHeight.toFloat() } }
        return max(minHeight * ctx.dp, 2 * padBlock * ctx.dp + tallest)
    }

    fun text(size: Float, color: Int, weight: Int, words: String, cut: Boolean = false, end: Boolean = false, view: GeckoCutText = GeckoCutText(ctx.context)): TextView = cssText(ctx, size, color, weight, exactEllipsis = cut, view = view).apply {
        (this as? GeckoCutText)?.pageParagraph = true
        text = words
        if (!cut) cssWrap()
        if (cut) { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        gravity = if (pageRtl(this) != end) Gravity.RIGHT else Gravity.LEFT
        lineBox(ctx, this, size, LINE, gecko = true)
    }

    /** `ha-grouped-list`'s `.base`: a 1 px border around the rows, its corners the cards'. */
    fun frame() = FractionalColumn(ctx.context).apply {
        val corner = (ctx.theme.vars["ha-card-border-radius"]?.removeSuffix("px")?.toFloatOrNull() ?: 12f) * ctx.dp
        background = GradientDrawable().apply { cornerRadius = corner; setStroke(line, ctx.theme.dividerColor); setColor(Color.TRANSPARENT) }
        clipToOutline = true
        setPadding(line, line, line, line)
    }

    /** A border's or a divider's 1 px, a whole device px or more of it as a page draws it. */
    val line: Int get() = CardSurface.borderPx(1f, ctx.dp)

    /**
     * `ha-list-item-value`: the label in what the value leaves, the value at most 60 % and at the row's end. [icon]: 20 px after
     * them both, for a row that's a button. Returns the row.
     */
    fun FractionalColumn.fact(label: String, value: View, first: Boolean = false, icon: View? = null): LinearLayout {
        if (!first) addView(View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }, LinearLayout.LayoutParams(MATCH_PARENT, line))
        val row = object : MirrorLinearLayout(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val inner = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - (if (icon == null) 0 else ctx.px(20f) + ctx.px(12f))
                value.measure(MeasureSpec.makeMeasureSpec((inner * 0.6f).toInt(), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                value.layoutParams.width = value.measuredWidth
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.span(0f, 40f)
            setPadding(ctx.px(12f), ctx.span(0f, 8f), ctx.px(12f), ctx.span(8f, 16f))
            addView(text(14f, ctx.theme.secondaryTextColor, Inter.REGULAR, label), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = ctx.px(if (icon == null) 16f else 12f) })
            addView(value, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            icon?.let { addView(it, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { leftMargin = ctx.px(12f) }) }
        }
        row(row, minHeight = 40f, padBlock = 8f)
        return row
    }

    /** The list's name over it, [on] whose page it is. [normal]: its line is the font's own (`line-height: normal`). */
    fun FractionalColumn.heading(words: String, on: View, top: Float, normal: Boolean = false) {
        val tv = text(14f, ctx.theme.secondaryTextColor, Inter.MEDIUM, words)
        val lp = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = ctx.span(0f, top)
            // `margin-inline-start`: from the page's own side.
            if (pageRtl(on)) rightMargin = ctx.px(13f) else leftMargin = ctx.px(13f)
            bottomMargin = ctx.span(top, top + 4f)
        }
        if (!normal) return line(14f, tv, lp)
        tv.text = words
        normalLineBox(tv)
        addView(tv, lp)
    }

    companion object {
        /** `--ha-line-height-normal`. */
        const val LINE = 1.6f
    }
}
