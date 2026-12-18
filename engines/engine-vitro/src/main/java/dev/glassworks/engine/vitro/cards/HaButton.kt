/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter

/**
 * `ha-button` (webawesome's, 40 px): a pill with 16 px inside a 1 px border, a 14 px medium label. [accent]
 * (`appearance="accent"`, webawesome's default): filled in `--ha-color-fill-primary-loud-resting` with white text;
 * [filled] (`appearance="filled"`, ha-button.ts): `--ha-color-fill-primary-normal-resting` with its label in
 * `--ha-color-on-primary-normal`; else `plain`, the label in `--ha-color-on-primary-normal` on nothing. [small] is
 * `size="s"` (32 px, 12 px inside the border), as a timer's actions are. Disabled, each takes HA's disabled colors;
 * loading, the label hides behind a spinner. With [wraps] the label wraps (ha-button's `.button { text-wrap: wrap;
 * line-height: 1 }`) and the pill stays `--wa-form-control-height` (40 px) tall: a button its row narrows below its
 * text keeps its height, and its lines spill out of it above and below, as HA's do (GeckoView, device parity).
 */
internal class HaButton(
    private val ctx: VitroCardContext,
    private val accent: Boolean,
    small: Boolean = false,
    private val filled: Boolean = false,
    wraps: Boolean = false,
) : FrameLayout(ctx.context), dev.glassworks.engine.vitro.ui.FlexMinWidth {
    // One line cut as HA's `white-space: nowrap` text is (GeckoCutText), or lines broken between words as CSS breaks
    // them (CssBlockText) for a button whose text wraps.
    private val label: android.widget.TextView = (if (wraps) cssBlockText(ctx, 14f, Color.WHITE, Inter.MEDIUM) else cssText(ctx, 14f, Color.WHITE, Inter.MEDIUM)).apply {
        maxLines = if (wraps) Int.MAX_VALUE else 1
        gravity = Gravity.CENTER
    }
    private val wraps = wraps

    override fun minContentWidth(): Int {
        if (!wraps) return 0
        val t = label.text.toString()
        val bi = java.text.BreakIterator.getLineInstance(java.util.Locale.ROOT)
        bi.setText(t)
        var widest = 0f
        var start = bi.first()
        var end = bi.next()
        while (end != java.text.BreakIterator.DONE) {
            var trimEnd = end
            while (trimEnd > start && Character.isWhitespace(t[trimEnd - 1])) trimEnd--
            if (trimEnd > start) widest = maxOf(widest, label.paint.measureText(t, start, trimEnd))
            start = end
            end = bi.next()
        }
        val lp = label.layoutParams as LayoutParams
        return kotlin.math.ceil(widest.toDouble()).toInt() + paddingLeft + paddingRight + lp.marginStart + lp.marginEnd
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!wraps) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return roundStartSlotPill(widthMeasureSpec)
        }
        // The label as tall as its lines; the pill 40 px, the label centered on it (overflowing it, unclipped).
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(measuredWidth, ctx.px(40f))
    }
    /**
     * A content-sized pill with a start icon or spinner, as GeckoView sizes it (#2267): its borders, paddings, icon and
     * gap in whole device pixels (each 1 px border snapped to one), plus its label's exact advance, the sum rounded.
     * Android's wrap-content label rounds that advance up on its own, so "Stop talking" (112.01 px at 1.5x) made a
     * 193 px pill where HA's is 192. The label keeps its rounded-up width and runs into the end padding by the fraction.
     */
    private fun roundStartSlotPill(widthMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY || label.visibility != VISIBLE) return
        if (startIcon?.visibility != VISIBLE && startSpinner?.visibility != VISIBLE) return
        val lp = label.layoutParams as LayoutParams
        // Only when the label sets the pill's width, whole and on one line.
        if (paddingLeft + lp.leftMargin + label.measuredWidth + lp.rightMargin + paddingRight != measuredWidth) return
        val line = label.layout ?: return
        if (line.lineCount != 1 || line.getEllipsisCount(0) != 0) return
        val spare = label.measuredWidth - exactAdvance()
        if (spare > .5f && spare < 1f) setMeasuredDimension(measuredWidth - 1, measuredHeight)
    }

    // The label's exact advance, shaped once per text, typeface and size. The laid-out line can't stand in for it: it
    // reports the rounded-up width (113 for "Stop talking", whose advance is 112.01 at 1.5x).
    private var advanceText: String? = null
    private var advanceFace: android.graphics.Typeface? = null
    private var advanceSize = 0f
    private var advance = 0f

    private fun exactAdvance(): Float {
        val text = label.text
        if (!android.text.TextUtils.equals(text, advanceText) || label.typeface !== advanceFace || label.textSize != advanceSize) {
            advance = android.text.Layout.getDesiredWidth(text, label.paint)
            advanceText = text.toString()
            advanceFace = label.typeface
            advanceSize = label.textSize
        }
        return advance
    }

    private val spinner = HaSpinner(ctx, 14f, small = true)
    private val fill = GradientDrawable().apply { cornerRadius = 999f * ctx.dp }
    private var loading = false

    init {
        val side = ctx.px(if (small) 13f else 17f)
        setPadding(side, 0, side, 0)
        background = fill
        addView(label, LayoutParams(WRAP_CONTENT, if (wraps) WRAP_CONTENT else MATCH_PARENT, Gravity.CENTER))
        if (wraps) { clipChildren = false; clipToPadding = false }
        addView(spinner, LayoutParams(ctx.px(14f), ctx.px(14f), Gravity.CENTER))
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 999f * ctx.dp, ctx.theme.dark)
        setState(enabled = true, loading = false)
    }

    /**
     * Align a confirmation footer's inline labels from the end. Android rounds each wrap-content
     * width up and can inset a centered run by another pixel. Carry the spare fraction into the
     * preceding button, keeping the pill, touch target and Android's text layout intact.
     */
    fun alignFooterLabel(endRemainder: Float): Float {
        val line = label.layout
        if (line == null || line.lineCount != 1 || line.getEllipsisCount(0) != 0) {
            label.translationX = 0f
            return endRemainder
        }
        val first = line.getPrimaryHorizontal(0)
        val last = line.getPrimaryHorizontal(line.getLineEnd(0))
        val spare = label.width - kotlin.math.abs(last - first)
        if (spare < 0f || spare >= 1f) {
            label.translationX = 0f
            return endRemainder
        }
        val target = if (layoutDirection == LAYOUT_DIRECTION_RTL) -endRemainder else endRemainder + spare
        label.translationX = target - minOf(first, last)
        return endRemainder + spare
    }

    // A centered run can start a pixel inside its wrap-content TextView, clipping the last
    // column of "OK". Align the whole TextView in the footer instead.
    fun setFooterLabel(text: String) {
        label.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setLabel(text)
    }

    fun setLabel(text: String) {
        label.text = text
        // Wrapped lines on `line-height: 1`, 14 px each.
        if (wraps) lineBox(ctx, label, 14f, 1f, cumulative = true)
        contentDescription = text
    }

    /**
     * An icon in the `start` slot (`<ha-icon slot="start">`): ha-icon's 24 px, or the [sizeCss] a `--mdc-icon-size` on
     * the button sets (#2908), in the label's color, 4 px before the
     * label (`slot[name="start"]::slotted(*) { margin-inline-end: var(--ha-space-1) }`), the pill 8 px inside its
     * border on that side (`.button.has-start { padding-inline-start: var(--ha-space-2) }`), the icon centered on the
     * pill's height as its `inline-flex` centers its parts.
     */
    fun setStartIcon(icon: String, sizeCss: Float = ICON) {
        startSpinner?.visibility = GONE
        val glyph = startIcon ?: MdiIconView(ctx.context).also {
            startIcon = it
            addView(it, LayoutParams(ctx.px(sizeCss), ctx.px(sizeCss), Gravity.START or Gravity.CENTER_VERTICAL))
        }
        (glyph.layoutParams as LayoutParams).apply { width = ctx.px(sizeCss); height = ctx.px(sizeCss) }
        glyph.setIcon(icon, label.currentTextColor)
        // After the icon and its gap: FrameLayout would center the label first and shift it by its margin after.
        // Content-sized pills start the label at the slot gap. A constrained button
        // centers its wrapped lines as Web Awesome does.
        if (!wraps) label.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        labelAfterSlot(sizeCss)
        setPaddingRelative(ctx.px(START_INSET), paddingTop, paddingEnd, paddingBottom)
        // webawesome's `.loading wa-spinner { position: absolute; left: calc(50% - 0.5em) }`: the spinner on the whole
        // pill's middle, not inside its now uneven padding (FrameLayout centers a child, then shifts it by its margin).
        spinner.layoutParams = (spinner.layoutParams as LayoutParams).apply { marginStart = (paddingEnd - paddingStart) / 2 }
        startIcon?.visibility = label.visibility
    }
    private var startIcon: MdiIconView? = null
    private var startSpinner: HaSpinner? = null

    /**
     * The label [slotCss] and the slot's gap from the start. Set back as the label's params, not changed in place: a
     * margin start only becomes the left (or right) margin FrameLayout lays out by when the params are resolved, which
     * a laid-out view does again only on setLayoutParams. Changed in place, the Talk pill kept the icon's 28 px after
     * turning to the 16 px spinner (#2880).
     */
    private fun labelAfterSlot(slotCss: Float) {
        label.layoutParams = (label.layoutParams as LayoutParams).apply {
            marginStart = ctx.px(slotCss + START_GAP)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
    }

    /** A tiny spinner in the start slot. The camera's connecting button must still accept Stop. */
    fun setStartSpinner() {
        startIcon?.visibility = GONE
        labelAfterSlot(16f)
        setPaddingRelative(ctx.px(START_INSET), paddingTop, paddingEnd, paddingBottom)
        // HA's standalone ha-spinner keeps its 4 px stroke even at size=tiny. The button's own
        // loading indicator is thinner and hides the label, so leave it alone.
        val tiny = startSpinner ?: HaSpinner(ctx, 16f).also {
            startSpinner = it
            addView(it, LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.START or Gravity.CENTER_VERTICAL))
        }
        tiny.color = label.currentTextColor
        tiny.visibility = VISIBLE
    }

    fun setState(enabled: Boolean, loading: Boolean) {
        isEnabled = enabled && !loading
        this.loading = loading
        val dark = ctx.theme.dark
        fun v(name: String) = ThemeResolver.parseColor(ctx.theme.vars[name])
        val (bg, fg) = when {
            !enabled && accent -> (v("ha-color-fill-disabled-loud-resting") ?: if (dark) 0xFF4A4A4A.toInt() else 0xFFCCCCCC.toInt()) to
                (v("ha-color-on-disabled-loud") ?: if (dark) 0xFF7A7A7A.toInt() else 0xFFF3F3F3.toInt())
            // `:host([appearance~="filled"]) .button.disabled` (ha-button.ts): neutral-20 / -50 dark, -95 / -70 light.
            !enabled && filled -> (v("ha-color-fill-disabled-normal-resting") ?: if (dark) 0xFF363636.toInt() else 0xFFF3F3F3.toInt()) to
                (v("ha-color-on-disabled-normal") ?: if (dark) 0xFF7A7A7A.toInt() else 0xFFB1B1B1.toInt())
            !enabled -> Color.TRANSPARENT to (v("ha-color-on-disabled-quiet") ?: if (dark) 0xFF5E5E5E.toInt() else 0xFFCCCCCC.toInt())
            accent -> (v("ha-color-fill-primary-loud-resting") ?: 0xFF009AC7.toInt()) to (v("ha-color-on-primary-loud") ?: Color.WHITE)
            filled -> filledFill(ctx) to onPrimaryNormal(ctx)
            else -> Color.TRANSPARENT to onPrimaryNormal(ctx)
        }
        fill.setColor(bg)
        label.setTextColor(fg)
        spinner.color = fg
        // webawesome's button, which ha-button extends: `:host([disabled]) { opacity: .5 }` over the disabled colors
        // (ha-button resets only `.button.disabled`'s own opacity). Device parity run: the installing update's Skip
        // read 94 in Vitro where HA's page drew 61 on its 28 background.
        alpha = if (enabled) 1f else DISABLED_OPACITY
        // `:host([loading])`: the label keeps its room, hidden; the spinner turns in its place.
        label.visibility = if (loading) INVISIBLE else VISIBLE
        spinner.visibility = if (loading) VISIBLE else GONE
        startIcon?.let { it.tintColor = fg; it.visibility = label.visibility }
    }

    internal companion object {
        /** ha-icon's `--mdc-icon-size`, 24 px. */
        private const val ICON = 24f
        /** `--ha-space-1` after the start slot. */
        private const val START_GAP = 4f
        /** `.button.has-start`'s `--ha-space-2`, inside the 1 px border. */
        private const val START_INSET = 9f

        /** A disabled button's opacity: webawesome's `:host([disabled])`. */
        const val DISABLED_OPACITY = 0.5f
    }
}

/** HA's `--ha-color-fill-primary-normal-resting`: a filled button's fill (the alarm panel's tinted buttons'). */
internal fun filledFill(ctx: VitroCardContext): Int =
    ThemeResolver.parseColor(ctx.theme.vars["ha-color-fill-primary-normal-resting"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
        ?: if (ctx.theme.dark) 0xFF002E3E.toInt() else 0xFFDFF3FC.toInt()

/** HA's `--ha-color-on-primary-normal`: a plain button's label and the progress bar's indicator. */
internal fun onPrimaryNormal(ctx: VitroCardContext): Int =
    ThemeResolver.parseColor(ctx.theme.vars["ha-color-on-primary-normal"]) ?: if (ctx.theme.dark) 0xFF37C8FD.toInt() else 0xFF009AC7.toInt()
