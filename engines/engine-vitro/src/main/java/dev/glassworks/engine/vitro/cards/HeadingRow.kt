/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.ExactOrigin
import kotlin.math.roundToInt

/** The pill has a fixed height, but its centered label can be taller than the pill. */
internal class HeadingButtonBadge(ctx: VitroCardContext) : MirrorLinearLayout(ctx.context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(measuredWidth, resolveSize(measuredHeight, heightMeasureSpec))
    }
}

/**
 * hui-heading-card's `.container` (frontend 20261125.1): a flex row, `justify-content: space-between`, 8 px gaps,
 * items centered. [content] is `.content` (the icon, the title, the chevron); the badges sit in `.badges`, which
 * scrolls sideways (`overflow: auto`, its scrollbar hidden) and so clips them.
 *
 * Alone, `.content` is `flex: 0 1 max-content`: as wide as it needs, shrinking (the title cut with an ellipsis) when
 * the row is narrower. Beside badges it is `flex: 1 0 150px; max-width: max-content`: it starts at 150 px, or at its
 * own width when that is less, grows to its own width and never shrinks, while `.badges` (`flex: 0 1 auto;
 * min-width: 0`) gives way. So a narrow heading keeps its title and cuts its badges at the end, and with room to
 * spare the badges sit at the row's end.
 */
internal class HeadingRow(ctx: VitroCardContext) : ViewGroup(ctx.context) {
    /** Rounded width of a full, actionable title. Its TextView can be a pixel wider. */
    var chevronAdvance: Int? = null

    /** `.content`, its items centered in the row's own line box ([centerIn]). */
    val content: LinearLayout = object : LinearLayout(ctx.context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val y = centerIn(c.measuredHeight) - top
                c.layout(c.left, y, c.right, y + c.measuredHeight)
            }
            // Only the trailing chevron follows the fractional title. A clipped title
            // uses the space LinearLayout actually gave it, including the ellipsis.
            val advance = chevronAdvance
            val extra = if (advance == null) 0 else getChildAt(childCount - 2).width - advance
            if (extra > 0) {
                getChildAt(childCount - 1).offsetLeftAndRight(if (layoutDirection == LAYOUT_DIRECTION_RTL) extra else -extra)
            }
            // `.content` is a flex row: from the right in a right-to-left page.
            mirrorChildren(this)
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val badgesRow = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
    }

    // Both button labels and entity states can extend beyond the CSS line.
    private var badgeTextHeight = 0

    /** `.badges`: its row laid out whole from the start, cut at its own bounds. */
    private val badges = object : ViewGroup(ctx.context) {
        private var extra = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            badgesRow.measure(unspecified, unspecified)
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) badgesRow.measuredWidth
            else MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, badgesRow.measuredHeight)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            // `.badges-row` starts at the inline start: the right in a right-to-left page, cut on its left.
            val x = inlineLeft(pageRtl(this), r - l, 0, badgesRow.measuredWidth)
            badgesRow.layout(x, 0, x + badgesRow.measuredWidth, badgesRow.measuredHeight)
            // The scrolling viewport clips at both ends. Put the clip on the view so visible bounds and
            // drawing agree even when the heading lets a tall label reach above and below the line.
            extra = ((badgeTextHeight - height).coerceAtLeast(0) + 1) / 2
            clipBounds = if (badgesRow.width > width) Rect(0, -extra, width, height + extra) else null
        }

        /**
         * `.scroll-fade-end` (`scrollFadeStyles`, hui-heading-card.ts:144-145): while the row holds more than the box
         * shows (`scrollWidth - clientWidth - scrollLeft > 1`), `mask-image: linear-gradient(to right, transparent 0%,
         * black 0px, black calc(100% - 16px), transparent 100%)` fades the last 16 CSS px to nothing, so a badge the
         * card's edge cuts melts away ("On" of "On · 5%" at 150 px) instead of ending in a hard edge.
         */
        override fun dispatchDraw(canvas: Canvas) {
            val w = width
            if (w <= 0) return
            if (badgesRow.measuredWidth - w <= ctx.dp) return super.dispatchDraw(canvas)
            val top = -extra.toFloat()
            val bottom = (height + extra).toFloat()
            val fade = minOf(w, ctx.px(16f)).toFloat()
            val save = canvas.saveLayer(0f, top, w.toFloat(), bottom, null)
            super.dispatchDraw(canvas)
            // `.scroll-fade-end:dir(rtl)`: `--scroll-fade-direction: to left`, so a right-to-left row fades on the left,
            // where it's cut (scroll-fade-controller.ts). The gradient follows the width: made once per width and side.
            val rtl = pageRtl(this)
            if (fadeShader == null || fadeShaderWidth != w || fadeShaderRtl != rtl) {
                fadeShader = if (rtl) LinearGradient(fade, 0f, 0f, 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                else LinearGradient(w - fade, 0f, w.toFloat(), 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                fadeShaderWidth = w
                fadeShaderRtl = rtl
            }
            fadePaint.shader = fadeShader
            if (rtl) canvas.drawRect(0f, top, fade, bottom, fadePaint)
            else canvas.drawRect(w - fade, top, w.toFloat(), bottom, fadePaint)
            canvas.restoreToCount(save)
        }

        /** The mask: only the faded stretch is drawn, keeping the layer's pixels in proportion to the gradient's alpha. */
        private val fadePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        private var fadeShader: LinearGradient? = null
        private var fadeShaderWidth = -1
        private var fadeShaderRtl = false
    }.apply {
        clipChildren = false
        addView(badgesRow)
    }
    private val dp = ctx.dp
    private val gap = ctx.px(8f)
    private val basis = ctx.px(150f)
    private var badgesLeft = 0

    /** Whether the badges are at the row's end, with room to spare; else [badgesStart] is where they start, unrounded. */
    private var badgesAtEnd = false
    private var badgesStart = 0f

    /**
     * The row's CSS height in device px, unrounded (25.6 CSS px is 38.4 at 1.5x). GeckoView centers the items in it
     * and draws them at the fraction, so an 18 px icon lands 5.7 px down (6 px), not the 5 a 38 px row gives.
     */
    var lineBox = 0f

    /** Where an item [size] px tall starts so it's centered in the row (`align-items: center`), from the row's top. */
    private fun centerIn(size: Int): Int {
        val h = height
        val box = if (lineBox > 0f && kotlin.math.abs(h - lineBox) < 1f) lineBox else h.toFloat()
        return ((box - size) / 2f).roundToInt()
    }

    val hasBadges: Boolean get() = badgesRow.childCount > 0

    init {
        clipChildren = false
        addView(content)
    }

    /** One badge, [gap] after the one before it (`.badges-row { gap: 8px }`). */
    fun addBadge(v: View) {
        if (!hasBadges) addView(badges)
        if (v is ViewGroup) for (i in 0 until v.childCount) {
            val text = v.getChildAt(i) as? TextView ?: continue
            badgeTextHeight = maxOf(badgeTextHeight, text.lineHeight)
        }
        // A badge of a set height (the button badge's 26 px pill) keeps it.
        val lp = LinearLayout.LayoutParams(WRAP_CONTENT, v.layoutParams?.height ?: WRAP_CONTENT)
        if (hasBadges) lp.marginStart = gap
        badgesRow.addView(v, lp)
    }

    /**
     * The badges' gaps again after one was hidden or shown ([View.GONE]: HA's `display: none` takes it out of the flex
     * row, gap and all): [gap] before each shown badge but the first shown.
     */
    fun restackBadges() {
        var first = true
        for (i in 0 until badgesRow.childCount) {
            val v = badgesRow.getChildAt(i)
            if (v.visibility == GONE) continue
            val lp = v.layoutParams as LinearLayout.LayoutParams
            val margin = if (first) 0 else gap
            if (lp.marginStart != margin) { lp.marginStart = margin; v.layoutParams = lp }
            first = false
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        content.measure(unspecified, unspecified)
        val maxContent = content.measuredWidth
        val slack = if (hasBadges) slack(content) else 0f
        if (hasBadges) badges.measure(unspecified, unspecified)
        // The sidebar asks how wide the heading wants to be (AT_MOST) before sharing the free space.
        // Resolve that width before placing the badges at the far edge of the row (#3263).
        val desired = paddingLeft + maxContent + paddingRight + if (hasBadges) gap + badges.measuredWidth else 0
        val w = resolveSize(desired, widthMeasureSpec)
        val inner = w - paddingLeft - paddingRight
        val contentW: Int
        if (!hasBadges) {
            contentW = minOf(maxContent, inner.coerceAtLeast(0))
        } else {
            val wanted = badges.measuredWidth
            val hypothetical = minOf(basis, maxContent)
            val free = inner - hypothetical - gap - wanted
            contentW = if (free >= 0) minOf(maxContent, hypothetical + free) else hypothetical
            val badgesW = if (free >= 0) wanted else (inner - contentW - gap).coerceAtLeast(0)
            badges.measure(MeasureSpec.makeMeasureSpec(badgesW, MeasureSpec.EXACTLY), unspecified)
            // space-between: what's left over goes between the two, the badges at the end.
            badgesAtEnd = free > 0
            badgesStart = paddingLeft + contentW - (if (contentW == maxContent) slack else 0f) + 8f * dp
            badgesLeft = if (badgesAtEnd) paddingLeft + inner - badgesW else badgesStart.roundToInt()
        }
        content.measure(MeasureSpec.makeMeasureSpec(contentW, MeasureSpec.EXACTLY), unspecified)
        val h = maxOf(content.measuredHeight, if (hasBadges) badges.measuredHeight else 0) + paddingTop + paddingBottom
        setMeasuredDimension(w, maxOf(h, suggestedMinimumHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(v: View, x: Int) {
            val y = centerIn(v.measuredHeight)
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
        // `.container`'s flex row: the content at the inline start and the badges at the end, mirrored in a
        // right-to-left page.
        val rtl = pageRtl(this)
        place(content, inlineLeft(rtl, r - l, paddingLeft, content.measuredWidth))
        if (hasBadges) {
            place(badges, inlineLeft(rtl, r - l, badgesLeft, badges.measuredWidth))
            settleBadges(rtl)
        }
    }

    /**
     * [tv]'s width before its view rounded it up. Not its layout's `getLineMax`: a plain left-to-right line's (BoringLayout)
     * is rounded up already, which put each badge a px further right than the one before it. And not its layout's text, which
     * can start with a direction mark, no wider than its letter spacing. A text its view cut is as wide as the view.
     */
    private fun exactWidth(tv: TextView): Float =
        (android.text.Layout.getDesiredWidth(tv.text, tv.paint) + tv.paddingLeft + tv.paddingRight).coerceAtMost(tv.measuredWidth.toFloat())

    /** What whole px add to the widths of the texts right in [group]. */
    private fun slack(group: ViewGroup): Float =
        (0 until group.childCount).map(group::getChildAt).filterIsInstance<TextView>().filter { it.visibility != GONE }.sumOf { (it.measuredWidth - exactWidth(it)).toDouble() }.toFloat()

    /**
     * The badges where GeckoView draws them. The browser keeps every width's fraction along the row, a text's and the 3 px
     * between an icon and its state, and draws an icon at the nearest px and a text at its fraction: a Hebrew heading
     * 324 px wide has its badges' icons at 441.68, 288.85 and 145.42, where whole px put the first two on 441 and 288.
     */
    private fun settleBadges(rtl: Boolean) {
        val space = 3f * dp
        fun shown(group: ViewGroup) = (0 until group.childCount).map(group::getChildAt).filter { it.visibility != GONE }
        fun widthOf(v: View): Float = when {
            v is TextView -> exactWidth(v)
            // A button badge is one box, its text centered in it.
            v !is ViewGroup -> v.measuredWidth.toFloat()
            v is HeadingButtonBadge -> v.measuredWidth - slack(v)
            else -> shown(v).let { all -> all.sumOf { widthOf(it).toDouble() }.toFloat() + space * (all.size - 1).coerceAtLeast(0) }
        }
        val badgeViews = shown(badgesRow)
        val exactRow = ExactOrigin.exactWidthOf(this) ?: width.toFloat()
        // How far the next one starts from the row's inline start.
        var at = if (badgesAtEnd) exactRow - paddingRight - badgeViews.sumOf { widthOf(it).toDouble() }.toFloat() - 8f * dp * (badgeViews.size - 1) else badgesStart
        /** [v], now at [x] in this row, to where it starts: an icon and a box on a whole px. */
        fun settle(v: View, x: Int) {
            val shift = if (rtl) exactRow - at - (x + v.measuredWidth) else at - x
            v.translationX = if (v is TextView) shift else shift.roundToInt().toFloat()
        }
        for (badge in badgeViews) {
            val x = badges.left + badgesRow.left + badge.left
            val pill = badge !is ViewGroup || badge is HeadingButtonBadge
            if (pill) settle(badge, x) else {
                val start = at
                for (v in shown(badge as ViewGroup)) {
                    settle(v, x + v.left)
                    at += widthOf(v) + space
                }
                at = start
            }
            at += widthOf(badge) + 8f * dp
        }
    }
}
