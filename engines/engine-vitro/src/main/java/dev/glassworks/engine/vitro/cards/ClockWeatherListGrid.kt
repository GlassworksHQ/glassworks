/* SPDX-License-Identifier: MIT
 *
 * Ported from clock-weather-card: pkissling/clock-weather-card, tag v3.1.0. Copyright (c) 2026 Patrick Kissling.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; the forecast list (forecast-list.ts, its styles), beside
 * ClockWeatherCard.kt. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * `.rows`: one grid for every row, `max-content 28px max-content 1fr max-content`, 8 px apart, rows at least 28 px,
 * 14 px text at weight 500 on 1-high lines. The label is at most 5em, cut with an ellipsis; the low temperature is
 * right-aligned, the high left. The bar's track is 60 % of the row (16.8 px) and round, in 10 % of the secondary
 * text color; its fill spans the day's low to high over every row's range, on the gradient; today's dot is
 * `max(14px, bar + 8px)` round, the card's background with a 2 px ring in the text color. Null [bars]: the
 * skeleton the card shows until the first forecast.
 */
internal class ListGrid(private val card: ClockWeatherCardView, private val bars: List<ClockWeatherCardModel.ListBar>?) : ViewGroup(card.context), ExactHeight {
    override val exactHeightPx get() = exacts.of(this)

    private val ctx = card.cardCtx
    private val model = card.model
    private val rem = card.rem
    private val exacts = card.exacts
    private fun em(css: Float) = card.em(css)
    private fun lined(tv: TextView, size: Float, lineHeight: Float) = card.lined(tv, size, lineHeight)
    private fun segment(size: Float, weight: Int = 400) = card.segment(size, weight)
    private fun whole(size: Float, weight: Int = 400) = card.whole(size, weight)

    private val labels = ArrayList<TextView>()
    private val lows = ArrayList<TextView>()
    private val highs = ArrayList<TextView>()
    private val icons = ArrayList<MeteoconView>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(89, 0, 0, 0)
        maskFilter = android.graphics.BlurMaskFilter(MeteoconView.blurRadius(0.5f * ctx.dp), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val rect = RectF()
    private val trackPath = android.graphics.Path()
    /** `--cwc-list-row-height` (28 px): the icon column, and every row's least height. */
    private val iconCol = ctx.px(28f)
    /** `grid-auto-rows: minmax(row-height, auto)`: 28 px uncut, or the row's text when a larger font scale needs more. */
    private var rowPx = 28f * ctx.dp
    /**
     * The max-content columns, px, at the texts' widths in Gecko's advances, as Gecko sizes them: whole-px columns
     * (Android's advances, each text rounded up) put the w150 lows, the bar and today's dot a device px right of HA's.
     */
    private var col1 = 0f
    private var col3 = 0f
    private var col5 = 0f
    private val extentLow: Double
    private val range: Double

    init {
        setWillNotDraw(false)
        clipChildren = false
        val spans = bars.orEmpty().mapNotNull { it.span }
        extentLow = spans.minOfOrNull { min(it.first, it.second) } ?: 0.0
        range = (spans.maxOfOrNull { max(it.first, it.second) } ?: 0.0) - extentLow
        bars?.forEach { b ->
            labels += segment(rem, 500).apply { text = b.row.label; ellipsize = TextUtils.TruncateAt.END; maxWidth = em(rem * 5); lined(this, rem, 1f) }.also(::addView)
            icons += MeteoconView(ctx.context, besideHeader = true) { card.paused }.apply { set(model.listIconType, ClockWeatherCardModel.iconFile(b.row.forecast.condition.orEmpty(), b.row.isNight), model.listAnimated) }.also(::addView)
            lows += whole(rem, 500).apply { text = b.low.orEmpty(); fontFeatureSettings = "tnum"; gravity = Gravity.END; lined(this, rem, 1f) }.also(::addView)
            highs += whole(rem, 500).apply { text = b.high.orEmpty(); fontFeatureSettings = "tnum"; lined(this, rem, 1f) }.also(::addView)
        }
    }

    private val spill = dev.glassworks.engine.vitro.ui.CardSpill(this)

    private fun percent(v: Double): Float = if (range == 0.0) 50f else (((v - extentLow) / range) * 100).coerceIn(0.0, 100.0).toFloat()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        (labels + lows + highs).forEach { it.measure(unspecified, unspecified) }
        // Gecko's advances (app units, unhinted), not Android's: Android's are whole px on the device ("Today" is
        // 56 device px there, 55.95 in Gecko).
        val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(ctx.dp)
        fun exact(t: TextView): Float {
            val own = dev.glassworks.engine.vitro.ui.GeckoTextCut.advances(t.text, t.paint, au).sum().toFloat() / au + t.compoundPaddingLeft + t.compoundPaddingRight
            return if (t.maxWidth in 1 until Int.MAX_VALUE) min(own, t.maxWidth.toFloat()) else own
        }
        col1 = labels.maxOfOrNull(::exact) ?: 0f
        col3 = lows.maxOfOrNull(::exact) ?: 0f
        col5 = highs.maxOfOrNull(::exact) ?: 0f
        rowPx = max(28f * ctx.dp, ((labels + lows + highs).maxOfOrNull { it.measuredHeight } ?: 0).toFloat())
        icons.forEach { it.measure(MeasureSpec.makeMeasureSpec(iconCol, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(iconCol, MeasureSpec.EXACTLY)) }
        val rows = bars?.size ?: model.listCount
        exacts.set(this, rows * rowPx)
        setMeasuredDimension(w, ExactOrigin.roundHalfUp((rows * rowPx).toDouble()))
    }

    private val gap get() = 8f * ctx.dp
    private val barX get() = col1 + gap + iconCol + gap + col3 + gap
    private val barW get() = max(0f, width - barX - gap - col5)

    /** How far the grid's exact top (Gecko's, [ExactHeights]) is below its whole-px one: its rows are placed by it. */
    private var shiftY = 0f

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()

    /** Puts the rows where GeckoView has them, from the grid's own place in the card as it is now. */
    fun place() {
        var actual = 0f
        var c: View = this
        while (c !== card) { actual += c.top; c = c.parent as? View ?: break }
        // Rounding moves a box by under a px, and a column of them by a px or two at most. A larger difference means a
        // box ExactHeights doesn't model (a title that wrapped, a view another card added): the grid then keeps its
        // whole-px place rather than drawing its rows away from its texts' row boxes.
        val shift = (exacts.top(this, card) - actual).coerceIn(-2f, 2f)
        if (shift != shiftY) invalidate()
        shiftY = shift
        // The grid's columns run from inline-start: mirrored under RTL.
        val rtl = pageRtl(this)
        // All three text columns share the same font. Snap their baseline once a row, from the
        // fractional row center, before subtracting TextView's already rounded baseline.
        fun baseline(row: Int) = labels[row].let {
            GeckoSnap.centeredBaseline(GeckoSnap.au(shiftY, ctx.dp) + GeckoSnap.au(row * rowPx, ctx.dp), GeckoSnap.au(rowPx, ctx.dp),
                GeckoSnap.au(it.textSize, ctx.dp), it.paint, ctx.dp)
        }
        for (i in labels.indices) {
            val top = shiftY + i * rowPx
            val baseline = baseline(i)
            fun place(v: View, x: Int, w: Int = v.measuredWidth, h: Int = v.measuredHeight) {
                val y = if (v is TextView) baseline - v.baseline else (top + (rowPx - h) / 2f).roundToInt()
                val left = if (rtl) width - x - w else x
                v.layout(left, y, left + w, y + h)
            }
            // Each edge rounded where it falls, not each column's width.
            place(labels[i], 0)
            place(icons[i], (col1 + gap).roundToInt(), iconCol, iconCol)
            place(lows[i], (col1 + gap + iconCol + gap + col3).roundToInt() - lows[i].measuredWidth)
            // `1fr` has no least width but 0: past that the highs run on, out of the grid (`.rows` doesn't clip).
            place(highs[i], (barX + barW + gap).roundToInt())
        }
        // Past the grid, the highs run past the card too, as HA's do (`ha-card` doesn't clip): "15°C" at w150.
        val past = highs.any { it.right > width || it.left < 0 }
        if (past) spill.spill() else spill.unspill()
        (parent as? ListSection)?.runsPast = past
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // `.bar-track { position: relative }` (and its dot's `z-index: 1`): the track, its fill and the dot paint
        // over the row's texts, as a positioned box paints over in-flow ones. A high pushed past a zero bar (w150)
        // runs under today's dot in HA.
        // `.bar-track:dir(rtl) { transform: scaleX(-1) }`: the bars drawn mirrored, the low end on the right.
        val saved = canvas.save()
        if (pageRtl(this)) canvas.scale(-1f, 1f, width / 2f, 0f)
        drawBars(canvas)
        canvas.restoreToCount(saved)
    }

    private fun themeColor(name: String): Int? = ctx.theme.vars[name]?.let { ButtonCardCss.color(it, ctx.theme.vars) }
    private var track = 0
    private var dotColor = 0
    private var ring = 0

    /** The bars' colors, the card's own if its card_mod sets them. */
    private fun paintBars() {
        track = ctx.localFill("clock-weather-card-bar-track-color", themeColor("clock-weather-card-bar-track-color") ?: withAlpha(ctx.secondaryInk, 0.1f))
        dotColor = ctx.localFill("card-background-color", themeColor("card-background-color") ?: ctx.theme.plainCardColor)
        ring = card.text
        invalidate()
    }

    init {
        paintBars()
        ctx.onColors(this, ::paintBars)
    }

    private fun drawBars(canvas: Canvas) {
        // `--cwc-list-bar-thickness`: 60 % of the 28 px row height (the configured one, not the grown row).
        val thickness = max(8f * ctx.dp, iconCol * 0.6f)
        val rows = bars?.size ?: model.listCount
        for (i in 0 until rows) {
            val cy = shiftY + i * rowPx + rowPx / 2f
            val x0 = barX.toFloat()
            snapped(rect, x0, cy - thickness / 2f, x0 + barW, cy + thickness / 2f)
            paint.shader = null
            paint.style = Paint.Style.FILL
            // `box-shadow: 0 0 1px rgb(0 0 0 / 0.35)`: the track's shape blurred by a 1 px radius, outside it only.
            if (rect.width() > 0f) {
                val clip = canvas.save()
                trackPath.reset()
                trackPath.addRoundRect(rect, thickness / 2f, thickness / 2f, android.graphics.Path.Direction.CW)
                // Outside the track only. `clipPath(…, DIFFERENCE)` is in every Android this runs on (API 23 up; later
                // versions keep DIFFERENCE, refusing only the expanding ops), where `clipOutPath` is API 26.
                @Suppress("DEPRECATION") canvas.clipPath(trackPath, android.graphics.Region.Op.DIFFERENCE)
                canvas.drawRoundRect(rect, thickness / 2f, thickness / 2f, shadowPaint)
                canvas.restoreToCount(clip)
            }
            paint.color = track
            canvas.drawRoundRect(rect, thickness / 2f, thickness / 2f, paint)
            // The fill's gradient carries its own colors: the paint's alpha (the track's 10 %) must not dim it.
            paint.color = Color.BLACK
            val bar = bars?.getOrNull(i) ?: continue
            val span = bar.span ?: continue
            val from = x0 + barW * percent(span.first) / 100f
            val to = x0 + barW * percent(span.second) / 100f
            if (to > from) {
                snapped(rect, from, cy - thickness / 2f, to, cy + thickness / 2f)
                val stops = model.stops(span.first, span.second)
                paint.shader = LinearGradient(from, 0f, to, 0f, stops.map { it.second }.toIntArray(), stops.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(rect, thickness / 2f, thickness / 2f, paint)
                paint.shader = null
            }
            val current = bar.current ?: continue
            val dot = max(14f * ctx.dp, thickness + 8f * ctx.dp)
            // `clamp(dot / 2, left, 100% - dot / 2)`: CSS's clamp keeps the minimum when the bar is narrower than
            // the dot (a 150 px card), where coerceIn would throw.
            val cx = max(x0 + dot / 2f, min(x0 + barW * percent(current) / 100f, x0 + barW - dot / 2f))
            // `var(--card-background-color, var(--ha-card-background, #fff))`: the other way round from the card's own.
            paint.color = dotColor
            dotBox(rect, cx, cy, dot)
            canvas.drawOval(rect, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * ctx.dp
            paint.color = ring
            rect.inset(ctx.dp, ctx.dp)
            canvas.drawOval(rect, paint)
        }
    }
}

/**
 * Today's dot's box: one rule on both axes. A whole-px box (its 37.2 px is 37), as Gecko sizes the dot's box, placed
 * where `transform: translate(-50%, -50%)` puts it and snapped to a device px, as GeckoView paints a translated box:
 * on the December 16 w150 device run its ring's rows are [228, 265), symmetric about 246.5, and its first column is
 * fully lit, in the base card and the monochrome strip alike (#2797). Unsnapped, Vitro's were half a px off both ways.
 */
internal fun dotBox(out: RectF, cx: Float, cy: Float, dot: Float): RectF {
    val size = dot.roundToInt()
    val left = Math.round(cx - size / 2f).toFloat()
    val top = Math.round(cy - size / 2f).toFloat()
    return out.apply { set(left, top, left + size, top + size) }
}
