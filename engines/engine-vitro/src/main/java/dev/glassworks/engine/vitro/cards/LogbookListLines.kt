/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.BoringLayout
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.mirrorChildren
import kotlin.math.roundToInt

/**
 * A narrow list row's lines (`_renderList`, `.entry.layout-list`) as GeckoView stacks them from the row's exact top:
 * `.content`'s 8 px padding, `.primary` (the [subject] and the [value], baseline-aligned, 22.4 px a line), 4 px,
 * `.secondary` (the [context] line, 19.2 px, if it has any text, and `.trailing`: the cause [badge], 20 px, and the
 * [time] chip, `line-height: 1`, both centered in it), 4 px and the [cause] line (19.2 px) when it has its own, and 8
 * px. The track is that and `.body`'s border ([divider]: not on a day's last row), at least 60 px (`grid-auto-rows:
 * minmax(60px, auto)`); the [chevron] is centered in `.body` above the border. Gecko draws the border a whole device px
 * (1 at 1.5, where the dump's Kitchen row is 78.27 CSS px: 77.6 and 0.67) and each text's baseline on the device px
 * nearest it. Whole-px rows put the second day's rows of the narrow panel a px low, and stacked from them its chevrons
 * a px high (#3038).
 */
internal class LogbookListLines(
    private val node: View,
    private val subject: ClippedNameText,
    private val value: TextView,
    private val context: TextView,
    private val badge: View?,
    private val time: TextView,
    private val cause: TextView?,
    private val chevron: View,
    /** `.body`'s bottom border; null on a day's last row. */
    private val divider: View?,
    /** `.primary` (`--ha-font-size-m`) and `.secondary` (`--ha-font-size-s`) CSS px sizes as drawn. */
    private val primaryCss: Float,
    private val secondaryCss: Float,
    /** CSS px in whole device px. */
    private val px: (Float) -> Int,
) {
    /** The row's parts, in the order they're drawn. */
    fun addTo(row: ViewGroup) {
        for (v in listOfNotNull(node, subject, value, context, badge, time, cause, chevron, divider)) {
            row.addView(v, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    /** The width the texts are measured for, px; -1 when they have to be measured again. */
    private var measuredFor = -1
    private var contentPx = 0

    fun stale() { measuredFor = -1 }

    private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), View.MeasureSpec.EXACTLY)

    /** The body's left edge in [row], px: its padding, the 28 px node and 8 px. */
    private fun bodyLeft(row: View) = row.paddingLeft + px(NODE_CSS) + px(PART_GAP_CSS)

    /**
     * Measures the parts for a row [width] px wide and gives its height: [height], or with -1 its track's in whole px. Each
     * text is measured once for a width. The column gives a row the px its exact height rounds to where it lies ([FractionalColumn]),
     * often another one than this: the texts stay as they are then.
     */
    fun measure(row: View, width: Int, height: Int): Int {
        val dp = row.resources.displayMetrics.density
        if (measuredFor != width) {
            contentPx = (width - row.paddingRight - bodyLeft(row) - px(CHEVRON_CSS) - px(PART_GAP_CSS)).coerceAtLeast(0)
            measurePrimary(dp)
            measureSecondary()
            cause?.measure(exactly(contentPx), FREE)
            chevron.measure(exactly(px(CHEVRON_CSS)), exactly(px(CHEVRON_CSS)))
            // Last: fitting the subject asks for a layout, which is this one ([stale]).
            measuredFor = width
        }
        val h = if (height >= 0) height else Math.round(trackAu(dp) / GeckoSnap.perPx(dp).toFloat())
        node.measure(exactly(px(NODE_CSS)), exactly(h))
        divider?.measure(exactly(width - row.paddingRight - bodyLeft(row)), exactly(px(1f).coerceAtLeast(1)))
        return h
    }

    /**
     * `.primary`, a flex row 8 px apart: the subject takes what the value leaves (`flex: 1 1 auto`, cut short), and the
     * value its own width, at most 60 % (`flex: 0 0 auto; max-width: 60%`).
     */
    private fun measurePrimary(dp: Float) {
        val hasValue = value.text.isNotEmpty()
        val limit = contentPx * 0.6f
        if (hasValue) value.measure(View.MeasureSpec.makeMeasureSpec(limit.roundToInt(), View.MeasureSpec.AT_MOST), FREE)
        else value.measure(exactly(0), FREE)
        // Keep the fractional flex allocation when the value reaches its 60% limit.
        val used = if (hasValue && value.measuredWidth == limit.roundToInt()) limit else value.measuredWidth.toFloat()
        // A 28.85 px word fits Android's 29 px but exceeds the 28.8 px flex item (#5032).
        // Reflow only when a line actually used the extra fraction. The subject keeps its allocation.
        if (value.measuredWidth > limit && overLimit(limit)) value.measure(exactly(limit.toInt()), FREE)
        val left = (contentPx - used - if (hasValue) px(PART_GAP_CSS) else 0).coerceAtLeast(0f)
        subject.fitName(left / dp)
        subject.measure(exactly(left.roundToInt()), FREE)
    }

    private fun overLimit(limit: Float): Boolean {
        val lines = value.layout ?: return false
        // BoringLayout reports a whole-pixel width even for a shorter single line.
        if (lines is BoringLayout) return Layout.getDesiredWidth(lines.text, value.paint) > limit
        return (0 until lines.lineCount).any { lines.getLineMax(it) > limit }
    }

    /** `.secondary`: `.trailing` (the badge and the time, `flex-shrink: 0`) keeps its width, and the context has the rest. */
    private fun measureSecondary() {
        time.measure(FREE, FREE)
        badge?.measure(exactly(px(BADGE_CSS.toFloat())), exactly((badge as? BrandBadge)?.heightPx ?: px(BADGE_CSS.toFloat())))
        // An empty .secondary-text still takes the free width but has no line box.
        context.measure(exactly(contentPx - trailingPx()), if (context.text.isEmpty()) exactly(0) else FREE)
    }

    private fun trailingPx() = (badge?.let { px(PART_GAP_CSS) + it.measuredWidth } ?: 0) + px(PART_GAP_CSS) + time.measuredWidth

    /**
     * Puts the parts where they go across; [place] then moves each line and icon down to where Gecko has it. In a
     * right-to-left page the whole row turns over (#3104).
     */
    fun layout(row: ViewGroup) {
        val left = bodyLeft(row)
        fun View.at(x: Int, y: Int = 0) = layout(x, y, x + measuredWidth, y + measuredHeight)
        node.at(row.paddingLeft)
        subject.at(left)
        value.at(left + contentPx - value.measuredWidth)
        context.at(left)
        var x = left + context.measuredWidth + px(PART_GAP_CSS)
        badge?.let { it.at(x); x += it.measuredWidth + px(PART_GAP_CSS) }
        time.at(x)
        cause?.at(left)
        chevron.at(left + contentPx + px(PART_GAP_CSS))
        divider?.let { it.at(left, row.height - it.measuredHeight) }
        mirrorChildren(row)
    }

    /** What [trackAu] last found, app units: each part's height, and the tops of `.secondary` and the cause's line from the row's top. */
    private var secondaryTopAu = 0
    private var secondaryAu = 0
    private var contextAu = 0
    private var trailingAu = 0
    private var chipAu = 0
    private var causeTopAu = 0

    /** A line of [sizeCss] text at [lineHeight] times its size, as [lineBox] draws it, app units. */
    private fun lineAu(sizeCss: Float, lineHeight: Float, dp: Float) = GeckoSnap.au(lineHeight * sizeCss * dp, dp)

    /** The row's track, app units: its lines, padding and border, at least 60 CSS px. */
    fun trackAu(dp: Float): Int {
        val lines = if (value.text.isEmpty()) 1 else maxOf(1, value.layout?.lineCount ?: 1)
        contextAu = if (context.text.isEmpty()) 0 else lineAu(secondaryCss, LINE_HEIGHT, dp)
        // `.time-chip { line-height: 1 }`: a line as tall as its font size.
        chipAu = lineAu(secondaryCss, 1f, dp)
        trailingAu = maxOf(chipAu, if (badge != null) (badge as? BrandBadge)?.heightAu ?: (BADGE_CSS * AU_PER_CSS) else 0)
        secondaryAu = maxOf(contextAu, trailingAu)
        secondaryTopAu = PAD_AU + lines * lineAu(primaryCss, LINE_HEIGHT, dp) + GAP_AU
        causeTopAu = secondaryTopAu + secondaryAu + GAP_AU
        val end = (if (cause != null) causeTopAu + lineAu(secondaryCss, LINE_HEIGHT, dp) else secondaryTopAu + secondaryAu) + PAD_AU
        return maxOf(MIN_CSS * AU_PER_CSS, end + borderAu(dp))
    }

    /** `.body`'s 1 px border as Gecko draws it: whole device px, at least one. */
    private fun borderAu(dp: Float) = if (divider != null) GeckoSnap.perPx(dp) * maxOf(1, dp.toInt()) else 0

    private var wrappedBaselineAu: Int? = null

    /**
     * Moving the whole value to the first baseline can put the next one a pixel low. In w150
     * logbook-list-devices the two lines of “Locked” land 33 px apart even though each is 33.6 px
     * tall. Keep the first baseline's fraction when the span stacks the remaining lines.
     */
    private fun snapWrappedValue(firstAu: Int, lineAu: Int, dp: Float) {
        if (value.lineCount <= 1 || wrappedBaselineAu == firstAu) return
        wrappedBaselineAu = firstAu
        val per = GeckoSnap.perPx(dp).toFloat()
        val above = firstAu / per
        val run = CssLineBoxSpan.Run(0, 0, above, lineAu / per - above)
        val span = CssLineBoxSpan(emptyList(), run, cumulative = true, baselineAbove = above)
        value.text = SpannableString(value.text.toString()).apply {
            setSpan(span, 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        // setText can clear a wrap-content layout. The column reads the line count again in
        // this pass, so rebuild the layout at the same width before it measures the next row.
        fun fixed(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        value.measure(fixed(value.width), fixed(value.height))
    }

    /** Each line on Gecko's baseline and the chevron on Gecko's px, in [row] whose exact top is [topAu] under its px. */
    fun place(row: View, topAu: Int, dp: Float) {
        val track = trackAu(dp)
        // Each glyph sits in its line by the font it's drawn in (its paint), the line being the one drawn.
        val line = lineAu(primaryCss, LINE_HEIGHT, dp)
        val first = topAu + GeckoSnap.baselineInLine(subject.paint, line, dp)
        snapWrappedValue(first, line, dp)
        val primary = GeckoSnap.snap(PAD_AU + first, dp)
        subject.baselineIn(row, primary)
        value.baselineIn(row, primary)
        val secondaryTop = topAu + secondaryTopAu
        if (contextAu > 0) {
            context.baselineIn(row, GeckoSnap.snap(secondaryTop + (secondaryAu - contextAu) / 2 + GeckoSnap.baselineInLine(context.paint, contextAu, dp), dp))
        }
        val trailingTop = secondaryTop + (secondaryAu - trailingAu) / 2
        time.baselineIn(row, GeckoSnap.snap(trailingTop + (trailingAu - chipAu) / 2 + GeckoSnap.baselineInLine(time.paint, chipAu, dp), dp))
        badge?.let { b -> b.offsetTopAndBottom(GeckoSnap.centeredTop(trailingTop, trailingAu, b.height, dp) - GeckoSnap.topIn(b, row)) }
        cause?.let { c -> c.baselineIn(row, GeckoSnap.snap(topAu + causeTopAu + GeckoSnap.baselineInLine(c.paint, lineAu(secondaryCss, LINE_HEIGHT, dp), dp), dp)) }
        chevron.offsetTopAndBottom(GeckoSnap.centeredTop(topAu, track - borderAu(dp), chevron.height, dp) - GeckoSnap.topIn(chevron, row))
    }

    private companion object {
        val FREE: Int = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        const val NODE_CSS = 28f
        const val CHEVRON_CSS = 24f

        /** Between the node, the lines' parts and the chevron. */
        const val PART_GAP_CSS = 8f

        const val PAD_AU = 8 * AU_PER_CSS
        const val GAP_AU = 4 * AU_PER_CSS
        const val BADGE_CSS = 20
        const val MIN_CSS = 60

        const val LINE_HEIGHT = 1.6f

        /** Moves [this] so its (first) baseline is [baseline] px under [row]'s top, whatever lies between them. */
        fun View.baselineIn(row: View, baseline: Int) {
            val b = this.baseline
            if (b < 0) return
            val by = baseline - GeckoSnap.topIn(this, row) - b
            if (by != 0) offsetTopAndBottom(by)
        }
    }
}
