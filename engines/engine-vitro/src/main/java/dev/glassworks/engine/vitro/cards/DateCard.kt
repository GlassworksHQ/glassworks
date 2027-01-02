/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.withNoSurfaceCss

/**
 * HA 2026's `date` card (`hui-date-card`): today's date, centered, with an optional title over it. The default is the
 * locale's weekday, day and month (`Intl.DateTimeFormat` with `weekday: long, day: numeric, month: long`); a
 * `date_format` list is written part by part as the clock card writes it ([ClockDate]). The zone is the card's
 * `time_zone`, else the server's; the text changes at midnight there. `date_size` medium and large make both bigger.
 */
class DateCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val raw = config.raw
    private val configuredZone = raw.truthyText("time_zone")?.trim().orEmpty()
    private val size = raw.optString("date_size", "").takeIf { it == "medium" || it == "large" }
    private val parts: ClockDate? = ClockDate.of(raw.opt("date_format"), HaRelease.has(HaChange.CLOCK_DATE_PRESETS, ctx.haConfig()))
    private val dateView: CssLineText
    private val column: DateColumn
    private var running = false

    /** The text changes at midnight; while the card waits ([paused]) it's left, and a midnight passed meanwhile shows on resume. */
    private val midnight = PausableTimer(ctx.main) { tick() }

    private val noBackground = raw.optBoolean("no_background", false)

    // hui-date-card.ts:239: `.no-background` beats plain `ha-card`, yields to `ha-card.no-background` and `!important`.
    override fun withOwnCss(style: String?): String? = if (noBackground) withNoSurfaceCss(style) else style

    init {
        if (noBackground) {
            dropSurface()
            elevation = 0f
        }
        val titleSize = when (size) { "medium" -> ctx.pageSize(PageSize.L); "large" -> 24f; else -> 14f }
        val dateSize = when (size) { "medium" -> 28f; "large" -> 40f; else -> 20f }
        val big = size != null
        val gap = ctx.px(if (big) 12f else 6f)
        val col = DateColumn(ctx.context, gap).apply {
            val v = ctx.px(if (big) 16f else 6f)
            val h = ctx.px(if (big) 16f else 8f)
            setPadding(h, v, h, v)
        }
        if (raw.has("title")) {
            // `.date-title` on its 1.2 line box. An empty title is an empty div: no line box at all, but still a flex
            // item, so the 6 px row gap stays (parity case s-date-title-empty, #1043).
            val title = raw.nullishText("title").orEmpty()
            col.addView(if (title.isEmpty()) View(ctx.context) else cssLineText(titleSize).smallStyle(ctx, titleSize, ctx.primaryInk).apply {
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                // `white-space: nowrap; overflow: hidden; text-overflow: ellipsis; text-align: center`.
                nowrap = true
                centerLines = true
                setLineBox(title)
                ctx.onColors(this) { setTextColor(ctx.primaryInk) }
            })
        }
        dateView = cssLineText(dateSize).smallStyle(ctx, dateSize, ctx.primaryInk, ctx.pageWeight(PageWeight.MEDIUM)).apply {
            // `max-width: 100%; text-align: center`, from the top of its box when the card squeezes it.
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            // `white-space: pre-line`: a `separator-new-line` part starts a line, and a line breaks at a space only. A word
            // wider than the box stays whole, overflows it and gets the block's own `text-overflow: ellipsis`, starting at the
            // box's start: "Thur…" and "Nov…" in a 150 px card, where Android broke "Thurs" and "day," (parity cases
            // s-date-date_size-large and -medium, #1405).
            maxLines = Int.MAX_VALUE
            ellipsize = null
            preLine = true
            centerLines = true
        }
        ctx.onColors(dateView) { dateView.setTextColor(ctx.primaryInk) }
        col.addView(dateView)
        addView(col, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        column = col
        render(Date(ctx.now()))
    }

    // The padding belongs to .date-wrapper, inside the ha-card that card-mod styles.
    override fun clearDefaultInnerPadding() = Unit

    /** Its lines' exact height with their gap and padding, for the card under it in a stack; NaN where card_mod sizes it. */
    override val exactHeightPx: Float
        get() = activeCardMod.let { if (it.positionFixed || it.fixedHeight != null || it.minHeight != null || it.maxHeight != null) Float.NaN else column.natural + paddingTop + paddingBottom }

    /**
     * The zone the card writes the date in: its `time_zone`, else the user's profile choice, the panel's or HA's
     * (`resolveTimeZone`, [dev.glassworks.engine.vitro.data.HaLocale.timeZone]).
     */
    internal fun zone(): TimeZone {
        return if (configuredZone.isNotEmpty()) TimeZone.getTimeZone(configuredZone) else dev.glassworks.engine.vitro.data.HaLocale.timeZone()
    }

    /** The text for [now] (tests): HA's weekday, day and month in the user's language, or the `date_format` parts. */
    internal fun textAt(now: Date): String {
        val tz = zone()
        parts?.let { return it.format(now, dev.glassworks.engine.vitro.data.HaLocale.current.language, tz) }
        // HA's own `weekday: long, day: numeric, month: long` in the user's language (HaIntl's data), in [tz].
        dev.glassworks.engine.vitro.data.HaFormat.formatDateWeekdayDay(now.time, tz = tz).takeIf { it.isNotEmpty() }?.let { return it }
        return weekdayMonthDay(now, tz)
    }

    /** `Intl.DateTimeFormat(language, {weekday: long, day: numeric, month: long, timeZone})`. */
    private fun weekdayMonthDay(now: Date, tz: TimeZone): String {
        val locale = Locale.forLanguageTag(dev.glassworks.engine.vitro.data.HaLocale.current.language)
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEMMMMd")
        return SimpleDateFormat(pattern, locale).apply { timeZone = tz }.format(now)
    }

    private fun render(now: Date) {
        val t = textAt(now)
        // The whole text, not getText(): a wrapped or cut date shows other characters than it holds, and would be set
        // again (and laid out again) on every render.
        if (dateView.wholeText.toString() != t) dateView.setLineBox(t)
    }

    /**
     * A text on CSS line boxes of `line-height: var(--ha-line-height-condensed)` (1.2): each line [lineHeightPx] tall,
     * its baseline where GeckoView puts it ([FlowLineSpan]), and as tall as its lines even where the card is shorter:
     * HA's `.date-wrapper` centers its column and lets it overflow both ways (`justify-content: center`), where a
     * LinearLayout would squeeze its last child (parity cases s-date-*, #1043). It wraps and cuts as GeckoView does
     * ([GeckoWrapText]).
     */
    private class CssLineText(context: android.content.Context, private val lineHeightPx: Float) : GeckoWrapText(context) {
        private var line = ""
        private var fraction = 0f

        fun setLineBox(value: String) {
            line = value
            applyLineBox()
        }

        /**
         * Where the first line box's top sits against the whole device px this view is laid out at, in [-0.5, 0.5): the
         * column's items land on fractions of a device px, and GeckoView snaps each baseline to the px nearest its
         * exact place, not to the line's own top.
         */
        fun setFraction(value: Float) {
            if (value == fraction) return
            fraction = value
            if (line.isNotEmpty()) applyLineBox()
        }

        private fun applyLineBox() {
            val fm = paint.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, paint.textSize, lineHeightPx)
            text = android.text.SpannableString(line).apply {
                if (line.isNotEmpty()) setSpan(FlowLineSpan(lineHeightPx, above, fraction), 0, line.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
        }

        /** The text's height on its exact CSS line boxes (`flex-basis: auto`), not the layout's whole px: after a measure. */
        val naturalHeight: Float get() = if (line.isEmpty()) 0f else (layout?.lineCount ?: 1) * lineHeightPx

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val fixed = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
            super.onMeasure(widthMeasureSpec, if (fixed) heightMeasureSpec else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
    }

    /**
     * One line box per line, laid where GeckoView lays it ([CssLineBoxSpan.geckoAbove]): each line [lineHeight] px tall
     * from the exact top of the first ([fraction] under the whole px it's drawn at), its baseline at the device px
     * nearest the line's exact top plus [above]. Lines are told apart by the newline before them (the wrap puts one
     * line to a paragraph), and each is as tall as the gap to the next line's snapped top, so 1.2 × 28 px lines
     * (50.4 device px) fall 50, 51, 50 apart as the exact tops do, and not 50 each.
     */
    internal class FlowLineSpan(private val lineHeight: Float, private val above: Float, private val fraction: Float) : android.text.style.LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: android.graphics.Paint.FontMetricsInt) {
            var k = 0
            for (i in 0 until start) if (text[i] == '\n') k++
            val top = fraction + k * this.lineHeight
            val t0 = Math.round(top)
            val t1 = Math.round(fraction + (k + 1) * this.lineHeight)
            val baseline = Math.round(top + above)
            fm.ascent = -(baseline - t0)
            fm.descent = t1 - baseline
            fm.top = fm.ascent
            fm.bottom = fm.descent
        }
    }

    /**
     * `.date-wrapper`: a flex column (`justify-content: center`, [gap] between items) as tall as the card. While its
     * items fit, they're centered as they are. Past that, both shrink (`flex-shrink: 1`, each by its share of their
     * exact heights; `overflow: hidden` lets them go to nothing) and start at the top, each clipped at its own bottom: a
     * large date that doesn't fit shows its first lines (parity cases s-date-date_size-*, #1043). Heights are exact
     * (a 1.2 line at 1.5x is 43.2 px, not 43), and each item's box lands on the device px nearest its exact edges, as
     * GeckoView snaps them: at 150 px wide the title ends at 24 + 18.67 = 42.67, and the date starts at 60.67 and ends at
     * 154, where an integer split gave 41 + 18 and 59 (parity cases date-large-title, s-date-title-living-room, #1405).
     */
    private class DateColumn(context: android.content.Context, private val gap: Int) : ViewGroup(context) {
        /** The lines, their gaps and the padding, px, unrounded, as last measured. */
        var natural = Float.NaN
            private set
        private var tops = IntArray(0)
        private var bottoms = IntArray(0)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val inner = (w - paddingLeft - paddingRight).coerceAtLeast(0)
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val natural = FloatArray(childCount) { i ->
                val c = getChildAt(i)
                c.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), unspecified)
                (c as? CssLineText)?.naturalHeight ?: c.measuredHeight.toFloat()
            }
            val gaps = (gap * (childCount - 1).coerceAtLeast(0)).toFloat()
            val sum = natural.sum()
            this.natural = sum + gaps + paddingTop + paddingBottom
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec)
                else kotlin.math.ceil(sum + gaps).toInt() + paddingTop + paddingBottom
            val space = h - paddingTop - paddingBottom - gaps
            val fits = sum <= space || sum == 0f
            val heights = if (fits) natural else {
                // Each shrinks by its share of the overflow, as flex does (the scaled shrink factor is the basis).
                val room = space.coerceAtLeast(0f)
                FloatArray(natural.size) { natural[it] - (sum - room) * natural[it] / sum }
            }
            var y = paddingTop + if (fits) (space - sum) / 2f else 0f
            tops = IntArray(childCount)
            bottoms = IntArray(childCount)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                tops[i] = Math.round(y)
                bottoms[i] = Math.round(y + heights[i])
                (c as? CssLineText)?.setFraction(y - tops[i])
                c.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(bottoms[i] - tops[i], MeasureSpec.EXACTLY))
                y += heights[i] + gap
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.layout(paddingLeft, tops[i], paddingLeft + c.measuredWidth, bottoms[i])
            }
        }
    }

    private fun cssLineText(cssPx: Float): CssLineText = CssLineText(ctx.context, cssPx * 1.2f * ctx.dp * ctx.theme.fontScale)

    private fun tick() {
        if (!running) return
        val now = ctx.now()
        render(Date(now))
        val cal = Calendar.getInstance(zone()).apply {
            timeInMillis = now
            add(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        midnight.schedule(max(1_000L, cal.timeInMillis - now))
    }

    /** Whether the midnight change is posted (tests: nothing is while the card waits). */
    internal val midnightPosted: Boolean get() = midnight.isPosted

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        midnight.setPaused(paused)
        // Resumed: the date as it is now, whatever moved the wall clock meanwhile (a midnight, a time zone, NTP, a
        // manual change); the text is set only if it differs, and the midnight is set again from now.
        if (!paused) tick()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        midnight.setPaused(paused)
        tick()
    }

    override fun onDetachedFromWindow() {
        running = false
        midnight.cancel()
        super.onDetachedFromWindow()
    }
}

// ---------------------------------------------------------------------------------------------
// statistic
// ---------------------------------------------------------------------------------------------

internal object DateCardSpec : CardSpec(
    type = "date",
    configError = { SmallCardConfigs.dateError(raw) },
    build = { DateCardView(ctx, card) },
    masonry = MasonrySize.Static { if (raw.optString("date_size") in setOf("medium", "large")) 2 else 1 },
    // hui-date-card: one row small, two medium, and large the whole width and three rows from January, before as medium.
    gridDefaults = {
        when (raw.optString("date_size")) {
            "medium" -> HaGridSize(6, 2)
            "large" -> if (HaRelease.has(HaChange.DATE_LARGE_SIZE, haConfig)) HaGridSize(12, 3) else HaGridSize(6, 2)
            else -> HaGridSize(6, 1)
        }
    },
    gridMinimums = {
        when (raw.text("date_size")) {
            "medium" -> HaGridSize(5, if (raw.truthyText("title") != null) 2 else 1)
            "large" -> HaGridSize(6, 2)
            else -> HaGridSize(4, 1)
        }
    },
    gridMaximums = { HaGridSize(null, 4) },
    fullHeight = true,
)
