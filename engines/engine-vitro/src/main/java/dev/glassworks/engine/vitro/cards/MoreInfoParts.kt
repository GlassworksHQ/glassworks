/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.hebrewLine
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import java.util.TimeZone
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing

/*
 * The pieces HA's newer More Info controls are built from (frontend 20261028.5), drawn at HA's CSS sizes:
 * `ha-more-info-state-header`, `ha-control-button` in an `ha-control-button-group`, and `ha-control-select-menu` in an
 * `ha-more-info-control-select-container`.
 */

/** HA's `--disabled-color`, the surface of a control button or select menu (at 20 %). */
internal fun disabledColor(ctx: VitroCardContext): Int =
    ctx.theme.color("disabled-color")

/** A text sized as HA's CSS, its line box [lineHeight] times its size tall, the text centred in it. */
internal fun cssLine(ctx: VitroCardContext, sizeCss: Float, color: Int, weight: Int = Inter.REGULAR): TextView =
    cssText(ctx, sizeCss, color, weight).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
    }

/**
 * Center an unmargined child in its unpadded row. FrameLayout drops a half pixel on the left,
 * while Gecko rounds it to the right. Return the fraction for descendants that snap their own edges.
 */
internal fun View.snapCenteredLeft(rowWidth: Int): Float {
    val origin = (rowWidth - width) / 2f
    val snapped = Math.round(origin)
    if (left != snapped) offsetLeftAndRight(snapped - left)
    return origin - snapped
}

/** Center a complete line and return its advance for adjacent icons. Minikin still shapes the text. */
internal fun TextView.centerRunAt(center: Float): Float {
    val line = layout
    if (line == null || line.lineCount != 1 || line.getEllipsisCount(0) != 0) {
        translationX = 0f
        return width.toFloat()
    }
    val first = line.getPrimaryHorizontal(0)
    val last = line.getPrimaryHorizontal(line.getLineEnd(0))
    translationX = center - left - totalPaddingLeft - (first + last) / 2f
    return kotlin.math.abs(last - first)
}

/** [lineHeight] × [sizeCss] in pixels: a CSS line box. */
internal fun lineBoxPx(ctx: VitroCardContext, sizeCss: Float, lineHeight: Float): Int =
    Math.round(sizeCss * lineHeight * ctx.dp * ctx.theme.fontScale)

/** [tv]'s line in a `<button>`, px: the browser sets a button's `line-height` back to `normal`, whatever its host has, unless it sets one itself. */
internal fun buttonLinePx(tv: TextView): Int =
    tv.paint.fontMetrics.let { CssLineBoxSpan.normalLine(-it.ascent, it.descent, tv.textSize, tv.typeface)[0].toInt() }

/** [tv]'s line in a `<button>`, px, and how much of it is over the baseline: taller where another font draws the text too, as with Hebrew. */
internal fun buttonLine(tv: TextView): Pair<Int, Float> = normalLineOf(tv).let { (line, above) -> maxOf(buttonLinePx(tv), line) to above }

/** Makes [tv] as high as its line ([buttonLine]). */
internal fun takeButtonLine(tv: TextView) {
    val line = buttonLine(tv).first
    val lp = tv.layoutParams
    if (lp.height == line) return
    lp.height = line
    tv.layoutParams = lp
}

/**
 * `ha-more-info-state-header`: the state (36 px, `--ha-line-height-condensed`; in the primary color with
 * `stateAccent`) over the time row: when it last changed (16 px / 500, `ha-relative-time capitalize`; a tap shows
 * `ha-absolute-time` instead, and back), or `changedTextOverride` in its place, 20 px above what follows, with an
 * optional view at its end (the `after-time` slot, centred on the row).
 */
internal class MoreInfoStateHeader(
    private val ctx: VitroCardContext,
    private val centerRuns: Boolean = false,
) : LinearLayout(ctx.context), ExactHeight {
    override var exactHeightPx = Float.NaN
        private set

    private val timeSize = ctx.pageSize(PageSize.L)
    private val stateText = cssLine(ctx, ctx.fixedTextSize(36f), ctx.theme.primaryTextColor, ctx.pageWeight(PageWeight.NORMAL))
    private val timeText = cssLine(ctx, timeSize, ctx.theme.primaryTextColor, ctx.pageWeight(PageWeight.MEDIUM))
        .apply { setCssLetterSpacing(ctx.spacingEm(0.1f, timeSize)) }
    private val timeRow = FrameLayout(ctx.context)
    private var absolute = false
    private var changedMs = 0L
    private var neverTriggered = false
    private var changedText: String? = null

    init {
        orientation = VERTICAL
        addView(stateText, LayoutParams(MATCH_PARENT, lineBoxPx(ctx, ctx.fixedTextSize(36f), 1.2f)))
        // .last-changed: a 1.6× --ha-font-size-l line with 4 px above and below.
        timeRow.addView(timeText, FrameLayout.LayoutParams(WRAP_CONTENT, lineBoxPx(ctx, timeSize, 1.6f) + ctx.px(8f), Gravity.CENTER))
        if (centerRuns) timeText.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        timeText.isClickable = true
        timeText.setOnGuardedClick {
            absolute = !absolute
            showTime()
        }
        addView(timeRow, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(20f) })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // The optional after-time action can be taller than the 25.6 px time line and its two 4 px insets.
        exactHeightPx = if (timeRow.measuredHeight > timeText.measuredHeight) {
            stateText.textSize * 1.2f + timeRow.measuredHeight + 20f * ctx.dp
        } else naturalHeightPx
        setMeasuredDimension(measuredWidthAndState, resolveSize(Math.round(exactHeightPx), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Keep the fractional state height until snapping the time baseline. CENTER gravity floors half pixels.
        val dp = ctx.dp
        val line = GeckoSnap.lineAu(timeText.paint, dp)
        val start = GeckoSnap.au(stateText.textSize * 1.2f, dp)
        stateText.baselineAt(GeckoSnap.centeredBaseline(0, start, start, stateText.paint, dp))
        // Only taller after-time content grows the row beyond the line and its two 4 px insets.
        val box = if (timeRow.height > timeText.height) GeckoSnap.au(timeRow.height.toFloat(), dp)
        else line + GeckoSnap.au(8f * dp, dp)
        val baseline = GeckoSnap.centeredBaseline(start, box, line, timeText.paint, dp)
        timeText.snapCenteredLeft(timeRow.width)
        timeText.baselineAt(baseline - timeRow.top)
        if (centerRuns) {
            stateText.centerRunAt(width / 2f)
            timeText.centerRunAt(timeRow.width / 2f)
        }
    }

    /** The two CSS line boxes and their insets, before rounding, with an empty after-time slot. */
    val naturalHeightPx: Float
        get() = stateText.textSize * 1.2f + timeText.textSize * 1.6f + 28f * ctx.dp

    /** Puts [v] in the `after-time` slot: at the row's end, centred on it. */
    fun setAfterTime(v: View) {
        timeRow.addView(v, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, (if (pageRtl(this)) Gravity.LEFT else Gravity.RIGHT) or Gravity.CENTER_VERTICAL))
    }

    /**
     * Shows [state] and [s]'s last change ([changedOverrideMs] in its place, as HA's `changedOverride`), or
     * [changedText] instead of the time (`changedTextOverride`: a cover's "Requested 50%"), which a tap doesn't
     * change. [accent] draws the state in the primary color (`stateAccent`: what a drag will set).
     */
    fun bind(s: EntityState?, state: String, changedOverrideMs: Long? = null, changedText: String? = null, accent: Boolean = false) {
        if (stateText.text?.toString() != state) {
            stateText.text = state
            // A fixed-size TextView can replace its line without scheduling a new layout.
            if (centerRuns) requestLayout()
        }
        stateText.setTextColor(if (accent) ctx.theme.primaryColor else ctx.theme.primaryTextColor)
        changedMs = changedOverrideMs ?: ((s?.lastChanged ?: 0.0) * 1000).toLong()
        // A script supplies an explicit zero until its first run. The time remains tappable.
        neverTriggered = changedOverrideMs == 0L
        this.changedText = changedText
        timeText.isClickable = changedText == null
        // HA's visually hidden `aria-live="polite"` span with the hint ("Requested 25%"): TalkBack hears it when it
        // changes, and nothing while the row shows the time.
        timeText.accessibilityLiveRegion = if (changedText != null) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
        showTime()
    }

    /** The state's color now: a timer's finish pulse runs it through `--error-color` and back. */
    fun setStateColor(color: Int) = stateText.setTextColor(color)

    private fun showTime() {
        val t = when {
            changedText != null -> changedText.orEmpty()
            neverTriggered && !absolute -> HaFormat.capitalize(HaText.ui("ui.components.relative_time.never"))
            changedMs <= 0L -> if (absolute) HaText.ui("ui.components.absolute_time.never") else ""
            absolute -> absoluteTime(changedMs, ctx.now(), HaLocale.timeZone())
            else -> HaFormat.capitalize(HaFormat.relativeTime(changedMs, ctx.now()))
        }
        if (timeText.text?.toString() != t) timeText.text = t
    }

    companion object {
        /**
         * The text `ha-more-info-state-header` shows for [s]: [override] (a vacuum's status), else, for a `timestamp`
         * sensor that has one, `hui-timestamp-display` relative and capitalized, else HA's formatted state.
         */
        fun stateOf(s: EntityState?, nowMs: Long, override: String? = null): String {
            override?.let { return it }
            if (s == null) return HaText.ui("state.default.unknown")
            if (s.deviceClass == "timestamp" && !s.isUnavailable) {
                EntityStore.parseIsoEpochSeconds(s.state)?.let { return HaFormat.capitalize(HaFormat.relativeTime((it * 1000).toLong(), nowMs)) }
            }
            return s.formattedState()
        }

        /**
         * `state-card-display`'s state, the dialog row's: a `timestamp` sensor's date and time (`hui-timestamp-display`
         * `datetime`), an `uptime` sensor's time since (`total`, capitalized), else HA's formatted state.
         */
        fun stateCardDisplay(s: EntityState, nowMs: Long): String {
            if (s.domain == "sensor" && (s.deviceClass == "timestamp" || s.deviceClass == "uptime") && !s.isUnavailable) {
                val sec = EntityStore.parseIsoEpochSeconds(s.state)
                    ?: return HaText.ui("ui.panel.lovelace.components.timestamp-display.invalid")
                val ms = (sec * 1000).toLong()
                return if (s.deviceClass == "uptime") HaFormat.capitalize(HaFormat.relativeTime(nowMs, ms, includeTense = false))
                else HaFormat.formatDateTime(ms)
            }
            return s.formattedState()
        }

        /** `absoluteTime`: the time today, the short date and time this year, else with the year. */
        fun absoluteTime(ms: Long, nowMs: Long, tz: TimeZone): String {
            fun day(t: Long) = (t + tz.getOffset(t)).floorDiv(86_400_000L)
            if (day(ms) == day(nowMs)) return HaFormat.formatTime(ms)
            val year = { t: Long -> java.util.Calendar.getInstance(tz).apply { timeInMillis = t }.get(java.util.Calendar.YEAR) }
            return if (year(ms) == year(nowMs)) HaFormat.formatShortDateTime(ms) else HaFormat.formatShortDateTimeWithYear(ms)
        }
    }
}

/**
 * One `ha-control-button`: a [sizeDp] square with `--control-button-border-radius` corners, `--disabled-color` at 20 %
 * behind a 20 px icon ([iconDp] where `--mdc-icon-size` says otherwise) in `--primary-text-color`
 * (`--disabled-text-color` when disabled), named [label] for TalkBack.
 */
internal class HaControlButton(
    private val ctx: VitroCardContext,
    icon: String,
    label: String,
    radiusDp: Float,
    iconDp: Float = 20f,
) : FrameLayout(ctx.context) {
    val iconView = MdiIconView(ctx.context)
    private var iconName = icon

    private val fill = GradientDrawable().apply { cornerRadius = radiusDp * ctx.dp }
    private var activeColor: Int? = null

    init {
        VitroAccess.role(this, A11yRole.BUTTON, label)
        background = fill
        addView(iconView, LayoutParams(ctx.px(iconDp), ctx.px(iconDp), Gravity.CENTER))
        isClickable = true
        applyHaRipple(this, radiusDp * ctx.dp, ctx.theme.dark)
        paint()
    }

    fun setIcon(name: String) {
        iconName = name
        paint()
    }

    fun setLabel(label: String) {
        contentDescription = label
    }

    override fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled) return
        super.setEnabled(enabled)
        paint()
    }

    fun setActiveColor(color: Int?) {
        if (color == activeColor) return
        activeColor = color
        paint()
    }

    private fun paint() {
        fill.setColor(activeColor ?: CardSurface.withAlpha(disabledColor(ctx), 0.2f))
        // `.button ::slotted(*)` draws the icon at 95 %.
        val color = when {
            !isEnabled -> ctx.theme.disabledTextColor
            activeColor != null -> android.graphics.Color.WHITE
            else -> ctx.theme.primaryTextColor
        }
        iconView.setIcon(iconName, CardSurface.withAlpha(color, 0.95f * android.graphics.Color.alpha(color) / 255f))
    }
}

/**
 * `ha-control-select-menu`'s `.select-anchor::before`: `--control-select-menu-background-color` (the disabled color) at
 * `--control-select-menu-background-opacity` (20 %), in `--control-select-menu-border-radius` (`--ha-border-radius-lg`).
 */
internal fun selectMenuFill(ctx: VitroCardContext): GradientDrawable = GradientDrawable().apply {
    cornerRadius = 12f * ctx.dp
    setColor(CardSurface.withAlpha(disabledColor(ctx), 0.2f))
}

/**
 * `ha-control-select-menu` (no arrow): a 48 px row with `--ha-border-radius-lg` corners on `--disabled-color` at 20 %,
 * padded 6 × 10 px, its 20 px icon, then the label (12 px) over the selected option's label (14 px), 10 px apart. The
 * fill draws over the text, as HA's `.select-anchor::before` does, and the icon over the fill ([HaSelectMenuBox]). A tap lists the
 * options ([showOptions]: HA's dropdown, in the page's direction), the selected one highlighted; picking one calls [onPick].
 */
internal class HaControlSelectMenu(private val ctx: VitroCardContext, icon: String, label: String) :
    HaSelectMenuBox(ctx.context, selectMenuFill(ctx)) {
    private val iconView = MdiIconView(ctx.context).apply { setIcon(icon, ctx.theme.primaryTextColor) }
    private val labelText = cssText(ctx, ctx.pageSize(PageSize.S), ctx.theme.primaryTextColor, exactEllipsis = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(ctx.spacingEm(0.4f, ctx.pageSize(PageSize.S)))
        text = label
    }
    private val valueText = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor, exactEllipsis = true).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(ctx.spacingEm(0.25f, ctx.pageSize(PageSize.M)))
    }
    private var options: List<Pair<String, String>> = emptyList()
    private var optionIcon: ((String) -> String?)? = null
    private var selected: String? = null
    private var hasValue = false
    // .select-no-value .label inherits the button's 10pt font (40/3 CSS px), not the host's 14px body text.
    private val labelSizeCss get() = if (hasValue) ctx.pageSize(PageSize.S) else ctx.fixedTextSize(40f / 3f)
    private var rtl = false
    var onPick: ((String) -> Unit)? = null

    /** [tv] as high as its text's line on a left-to-right page: with Hebrew or Thai in it higher than its own font's, its baseline where that puts it. */
    private fun fitLine(tv: TextView) {
        takeButtonLine(tv)
        val (line, above) = buttonLine(tv)
        // Latin letters alone stay as Android centers them, also after a text that needed more.
        if (tv is GeckoCutText) if (line > buttonLinePx(tv)) tv.setNormalLineBox(line, Math.round(above)) else tv.dropLineBox()
    }

    /**
     * HA's menu anchor is a `<button>`, so both lines use Gecko's `line-height: normal` sized to the full text
     * including fallback faces, even when an RTL cut leaves only Latin glyphs (#2292).
     *
     * Hebrew takes Noto Sans Hebrew's exact FreeType-rounded `hhea` (2189, -600 of 2048: Noto's 1.069 and 0.293 em)
     * because Android rounds it a pixel low. That assumes Noto Sans Hebrew is the device's Hebrew fallback: AOSP's
     * fonts.xml maps `und-Hebr` to it on Android 8.1 (the NSPanel), 10 (the S1 Plus) and 11; the panels' vendor images
     * weren't read. Every text also takes Android's fallback line spacing on the full uncut text, measured once per
     * text, size and face ([fallbackLine]), never on every bind: Gecko's `line-height: normal` is the tallest of the faces
     * a line uses, so a Hebrew value with Arabic in it gets the Arabic face's box when it's taller. A pure Hebrew line
     * keeps its `hhea` box, which Android's fallback spacing, a px low, never exceeds.
     */
    private fun applyNormalLine(tv: GeckoCutText, fullText: CharSequence, sizeCss: Float): Int {
        val sizePx = sizeCss * ctx.dp * ctx.theme.fontScale
        val fm = tv.paint.fontMetrics
        val primary = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, sizePx)
        var line = primary[0].toInt()
        var above = primary[1].toInt()
        var ascent = above
        var descent = line - above
        hebrewLine(fullText, sizePx)?.let { (ha, hd) ->
            if (ha + hd > line) {
                line = ha + hd
                above = ha
            }
            if (ha > ascent) ascent = ha
            if (hd > descent) descent = hd
        }
        if (fullText.isNotEmpty()) {
            val (fa, fd) = fallbackLine(tv.paint, fullText)
            if (fa + fd > line) {
                line = fa + fd
                above = fa
            }
            if (fa > ascent) ascent = fa
            if (fd > descent) descent = fd
        }
        tv.setNormalLineBox(line, above, ascent, descent)
        val lp = tv.layoutParams
        if (lp != null && lp.height != line) {
            lp.height = line
            tv.layoutParams = lp
        }
        return line
    }

    internal companion object {
        /** Each text's fallback line, ascent and descent px, by text, size and face (most recent kept, [FALLBACK_LINES]). */
        private val fallbackLines = object : LinkedHashMap<Triple<String, Float, android.graphics.Typeface?>, IntArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<String, Float, android.graphics.Typeface?>, IntArray>) =
                size > FALLBACK_LINES
        }
        private const val FALLBACK_LINES = 64

        /** How many fallback lines were laid out to measure (tests: a menu bound again with the same text lays out none). */
        internal var fallbackLineBuilds = 0

        /** [text]'s one line in [paint] with Android's fallback line spacing: its ascent and descent, px, measured once. */
        fun fallbackLine(paint: TextPaint, text: CharSequence): IntArray = fallbackLines.getOrPut(Triple(text.toString(), paint.textSize, paint.typeface)) {
            fallbackLineBuilds++
            val full = StaticLayout.Builder.obtain(text, 0, text.length, TextPaint(paint), Int.MAX_VALUE / 2)
                .setIncludePad(false).setMaxLines(1).withFallbackSpacing().build()
            intArrayOf(-full.getLineAscent(0), full.getLineDescent(0))
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(10f), ctx.px(6f), ctx.px(10f), ctx.px(6f))
        // HA's profile can be RTL on an LTR panel. Keep the row order explicit even
        // when Android's compatibility mode ignores an RTL layout direction.
        val rtl = pageRtl(this)
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(iconView, LayoutParams(ctx.px(20f), ctx.px(20f)).apply {
            if (rtl) leftMargin = ctx.px(10f) else rightMargin = ctx.px(10f)
        })
        val content = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            // Gecko's `line-height: normal`, with every font the text needs (#2292), on a left-to-right page too: [fitLine].
            addView(labelText, LayoutParams(MATCH_PARENT, buttonLinePx(labelText)))
            addView(valueText, LayoutParams(MATCH_PARENT, buttonLinePx(valueText)))
        }
        addView(content, if (rtl) 0 else 1, LayoutParams(0, MATCH_PARENT, 1f))
        labelText.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
        valueText.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
        (labelText as GeckoCutText).rtlEllipsis = rtl
        (valueText as GeckoCutText).rtlEllipsis = rtl
        this.rtl = rtl
        if (rtl) {
            applyNormalLine(labelText, label, ctx.pageSize(PageSize.S))
            applyNormalLine(valueText, "", ctx.pageSize(PageSize.M))
        } else fitLine(labelText)
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
        contentDescription = label
        setOnGuardedClick { open() }
    }

    /**
     * The icon over the fill: the current option's (`iconPath`, or `renderIcon`'s attribute icon), else the `icon`
     * slot's. Null: `renderIcon` drew nothing for the value (an attribute value without an icon), and the box stays.
     */
    fun setIcon(icon: String?) {
        iconView.visibility = if (icon == null) INVISIBLE else VISIBLE
        if (icon != null) iconView.setIcon(icon, iconView.tintColor)
    }

    /** HA's `label`: what the menu sets (the attribute's name). */
    fun setLabel(label: String) {
        labelText.text = label
        contentDescription = label
        if (rtl) applyNormalLine(labelText as GeckoCutText, label, labelSizeCss) else fitLine(labelText)
    }

    /**
     * `ha-more-info-control-select-container ::slotted(*)`: 120 to 160 px wide, its content's width between; the
     * container's own width for it where it sets one ([SelectFlow]: 140 px, or at most 140).
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // SelectFlow offers a wrap-content menu an unspecified height. LinearLayout would
        // ignore the MATCH_PARENT text column when choosing its own height from the icon.
        // At default text size, keep HA's 48 px anchor height unless the lines alone exceed it;
        // at larger font scales, include vertical padding so scaled lines never clip.
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            val lines = labelText.layoutParams.height + if (hasValue) valueText.layoutParams.height else 0
            val needed = if (ctx.theme.fontScale > 1f) lines + paddingTop + paddingBottom else lines
            MeasureSpec.makeMeasureSpec(maxOf(minimumHeight, needed), MeasureSpec.EXACTLY)
        } else heightMeasureSpec
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) return super.onMeasure(widthMeasureSpec, h)
        val cap = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) minOf(ctx.px(160f), MeasureSpec.getSize(widthMeasureSpec)) else ctx.px(160f)
        super.onMeasure(MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST), h)
        val w = measuredWidth.coerceIn(minOf(ctx.px(120f), cap), cap)
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), h)
    }

    internal fun fitLines() {
        if (rtl) {
            applyNormalLine(labelText as GeckoCutText, labelText.text ?: "", labelSizeCss)
            applyNormalLine(valueText as GeckoCutText, valueText.text, ctx.pageSize(PageSize.M))
        } else {
            fitLine(labelText)
            fitLine(valueText)
        }
    }

    /** The options as (value, label), and the one selected. Without a match, the label alone (`.select-no-value`). */
    fun bind(options: List<Pair<String, String>>, value: String?, enabled: Boolean, icon: ((String) -> String?)? = null) {
        this.options = options
        optionIcon = icon
        selected = value
        val label = options.firstOrNull { it.first == value }?.second
        hasValue = label != null
        valueText.text = label.orEmpty()
        valueText.visibility = if (label == null) GONE else VISIBLE
        labelText.pageTextSize(ctx, labelSizeCss)
        labelText.setCssLetterSpacing(ctx.spacingEm(if (hasValue) 0.4f else 0.25f, labelSizeCss))
        fitLines()
        isEnabled = enabled
        val color = if (enabled) ctx.theme.primaryTextColor else disabledColor(ctx)
        labelText.setTextColor(color)
        valueText.setTextColor(color)
        iconView.tintColor = color
    }

    private fun open() {
        if (!isEnabled) return
        // The options as the menu shows them: a pick means what the user saw, even if a bind changes them meanwhile.
        // The menu is a window of its own: its pick runs outside the sheet's touch dispatch.
        showOptions(ctx.theme, options.toList(), selected, optionIcon) { v -> sheetGuarded("action") { onPick?.invoke(v) } }
    }
}

/**
 * `ha-icon-button-group` with its `ha-icon-button-toggle`s ([items]: icon, label, value): a 48 px pill in
 * `rgba(139, 145, 151, 0.1)`, the chosen toggle under a 40 px thumb in the text color, its icon in the background
 * color. The thumb slides to a new choice over 150 ms. Disabled ([setToggles]), the toggles take no tap and their icons
 * HA's disabled color.
 */
internal open class HaIconToggleGroup<T>(private val ctx: VitroCardContext, private val items: List<Triple<String, String, T>>) :
    LinearLayout(ctx.context) {
    private val toggles = items.map { (icon, label, value) -> toggle(icon, label, value) }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.theme.primaryTextColor }
    private var thumbX = -1f
    private var thumbAnimator: android.animation.ValueAnimator? = null
    private var selected: T? = null
    private var enabled = true
    private val rtl = pageRtl()
    var onPick: ((T) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false)
        background = GradientDrawable().apply {
            cornerRadius = 28f * ctx.dp
            setColor(0x1A8B9197)
        }
        // The row starts on the right in a right-to-left page. Panels lay views out left to right, so the order is ours.
        layoutDirection = LAYOUT_DIRECTION_LTR
        (if (rtl) toggles.asReversed() else toggles).forEach { addView(it, LayoutParams(ctx.px(48f), ctx.px(48f))) }
    }

    private fun toggle(icon: String, label: String, value: T) = FrameLayout(ctx.context).apply {
        val view = MdiIconView(ctx.context).apply { setIcon(icon, ctx.theme.primaryTextColor) }
        addView(view, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        contentDescription = label
        isClickable = true
        isFocusable = true
        tag = view
        VitroAccess.role(this, A11yRole.TOGGLE_BUTTON, label) { selected == value }
        setOnGuardedClick { if (enabled) onPick?.invoke(value) }
    }

    internal fun toggleLeft(index: Int): Int = toggles[index].left
    internal val thumbLeft: Float get() = thumbX

    /** The toggles take taps ([on]) or not, their icons in the text or the disabled color. */
    fun setToggles(on: Boolean) {
        if (enabled == on) return
        enabled = on
        tint()
    }

    private fun tint() {
        val background = ThemeResolver.parseColor(ctx.theme.vars["primary-background-color"]) ?: ctx.theme.backgroundColor
        val idle = if (enabled) ctx.theme.primaryTextColor else ctx.theme.disabledTextColor
        toggles.forEachIndexed { i, v -> (v.tag as MdiIconView).tintColor = if (items[i].third == selected) background else idle }
    }

    fun bind(value: T) {
        if (selected == value) return
        val first = selected == null
        selected = value
        tint()
        val index = items.indexOfFirst { it.third == value }.coerceAtLeast(0)
        val target = ctx.dp * (4f + 48f * if (rtl) items.lastIndex - index else index)
        thumbAnimator?.cancel()
        val animate = !first && thumbX >= 0f && AnimatorScale.animating(context)
        if (!animate) {
            thumbX = target
            invalidate()
            return
        }
        thumbAnimator = android.animation.ValueAnimator.ofFloat(thumbX, target).apply {
            duration = 150L
            interpolator = android.view.animation.PathInterpolator(0.42f, 0f, 0.58f, 1f)
            addUpdateListener {
                thumbX = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (thumbX < 0f) return
        val r = 20f * ctx.dp
        canvas.drawCircle(thumbX + r, height / 2f, r, thumbPaint)
    }
}
