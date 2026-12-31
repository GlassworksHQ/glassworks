/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.WeatherForecastHelpers.ForecastType
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * `hui-weather-entity-row` (frontend 20261125.5): the condition's 40 px picture, the name (over its secondary line), and
 * at the end the temperature over today's high and low, or the first forecast's precipitation, or the humidity. It has
 * no state badge: the row's `icon`, `image` and `color` change nothing. The forecast is subscribed to while the row is
 * attached, as `connectedCallback` does. HA's row never asks again once its subscription is refused (HA just started and
 * the integration isn't there yet); this one does at a change of its entity, at most every [RETRY_MS].
 */
@SuppressLint("ViewConstructor")
internal class WeatherRow(private val ctx: VitroCardContext, private val row: EntityRowConfig) : ViewGroup(ctx.context), FractionalHeight {
    internal val picture = WeatherIconView(ctx.context).apply { themeVars = ctx.theme.vars; fallbackColor = ctx.cardInk }

    /** `ha-state-icon`, for a state HA has no weather picture or glyph for ("unavailable"). */
    internal val glyph = MdiIconView(ctx.context)
    internal val name = cutTextView(ctx, ctx.pageSize(PageSize.M), ctx.cardInk, Inter.REGULAR).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val content = ContentLine.row(ctx, row)
    internal val secondary = if (!(content?.visible ?: EntityRowSupport.hasSecondaryLine(row))) null else
        cutTextView(ctx, ctx.pageSize(PageSize.M), ctx.secondaryInk, Inter.REGULAR).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val labels = secondary?.let { TwoLineLabels(ctx, name, it, 0) }
    private val info: View = labels ?: name
    internal val temperature = endText(ctx.cardInk)
    internal val extra = endText(ctx.secondaryInk)
    internal val extraIcon = MdiIconView(ctx.context)

    private var state: EntityState? = null
    private var forecast: List<ForecastDay>? = null
    private var forecastType: ForecastType? = null
    private var unsubscribe: (() -> Unit)? = null

    /** When Home Assistant refused the subscription ([VitroCardContext.now]), or null while it hasn't. */
    private var refusedAt: Long? = null
    private val retry = Runnable { subscribe() }

    /** Which subscription a forecast belongs to: one of an earlier attachment is dropped. */
    private var turn = 0
    private var exactAu: Int? = null

    private val line get() = 1.6f * ctx.pageSize(PageSize.M) * ctx.dp * ctx.theme.fontScale
    private val iconPx = ctx.span(16f, 56f)
    /** From the icon to the text, and from the text to the end: 16 and 8 px. */
    private val textGap = ctx.span(56f, 72f)
    private val endGap = ctx.span(0f, 8f)
    private val extraIconPx = ctx.px(24f)
    private val space = extra.paint.measureText(" ")

    /** The icon doesn't fit beside its text: the text goes under it. */
    private var stacked = false
    private var endWidth = 0

    init {
        clipToPadding = false
        setPadding(ctx.span(0f, 16f), 0, ctx.span(0f, 16f), 0)
        for (v in listOf(picture, glyph, info, temperature, extraIcon, extra)) addView(v)
        isClickable = true
        applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
        setGuardedClickListener { ctx.performAction(row.tapAction ?: ActionConfig("more-info"), row.entity) }
        bindHoldAction(ctx, row.holdAction ?: ActionConfig("none"), row.entity)
        bindDoubleTapAction(ctx, row.doubleTapAction, row.entity)
        ctx.onColors(this) {
            val ink = ctx.cardInk
            val sec = ctx.secondaryInk
            picture.fallbackColor = ink
            glyph.tintColor = ink
            name.setTextColor(ink)
            temperature.setTextColor(ink)
            secondary?.setTextColor(sec)
            extra.setTextColor(sec)
            extraIcon.tintColor = sec
        }
    }

    private fun endText(color: Int) = textView(ctx, ctx.pageSize(PageSize.M), color, Inter.REGULAR).apply {
        gravity = Gravity.RIGHT
        val natural = paint.getFontMetricsInt(null)
        if (line > natural) setLineSpacing(line - natural, 1f)
    }

    fun bind(s: EntityState?) {
        state = s
        subscribe()
        val drawn = s != null && (s.state in HaWeatherSvg.CONDITIONS || s.state == "exceptional")
        picture.visibility = if (drawn) VISIBLE else GONE
        glyph.visibility = if (drawn) GONE else VISIBLE
        if (drawn) picture.setCondition(s!!.state) else glyph.setIcon(MdiIcons.resolveIconName(null, s), ctx.cardInk)
        name.setTextIfChanged(row.nameFor(s) ?: s?.displayName ?: row.entity)
        secondary?.let {
            if (content != null) return@let content.bind(it, s)
            val spec = row.secondaryInfoSpec ?: row.secondaryInfo
            fun shown(st: EntityState?, now: Long) = EntityRowSupport.secondaryDisplay(st, spec, now, ctx.haConfig(), name.text.toString(), row.timeFormat)
            ctx.showRelativeOr(it, s, shown(s, ctx.now())?.text.orEmpty()) { st, now -> shown(st, now)?.takeIf { d -> d.tickMs != null }?.text }
        }
        val reads = s != null && !s.isUnavailable && s.attributes["temperature"] != null
        temperature.setTextIfChanged(if (reads) WeatherForecastHelpers.formatWeatherAttributeValue(ctx.haConfig(), s!!, "temperature") else s?.formattedState().orEmpty())
        bindExtra()
    }

    /** `getSecondaryWeatherAttribute`, from the forecast of the subscription, else of the entity's old attribute. */
    private fun bindExtra() {
        val s = state
        val days = WeatherForecastHelpers.resolveForecast(s?.attributes, forecast, forecastType, null, hasConfiguredType = false)?.items.orEmpty()
        val more = WeatherForecastHelpers.defaultSecondaryInfo(ctx.haConfig(), s, days, ctx.now(), roundTemperature = false)
        extra.setTextIfChanged(more.text)
        extra.visibility = if (more.text.isEmpty()) GONE else VISIBLE
        extraIcon.visibility = if (more.icon == null) GONE else VISIBLE
        more.icon?.let { extraIcon.setIcon(it, ctx.secondaryInk) }
        requestLayout()
    }

    private fun subscribe() {
        val type = WeatherForecastHelpers.defaultForecastType(state)
        if (!isAttachedToWindow || unsubscribe != null || type == null) return
        ctx.main.removeCallbacks(retry)
        val wait = refusedAt?.let { RETRY_MS - (ctx.now() - it) } ?: 0L
        if (wait in 1..RETRY_MS) {
            ctx.main.postDelayed(retry, wait)
            return
        }
        val mine = ++turn
        val message = JSONObject().put("type", "weather/subscribe_forecast").put("entity_id", row.entity).put("forecast_type", type.wire)
        unsubscribe = ctx.whileShown.subscribeWs(message, { event ->
            val days = ForecastDay.parseList(event.optJSONArray("forecast") ?: JSONArray())
            ctx.main.post {
                if (mine == turn) { refusedAt = null; forecast = days; forecastType = type; bindExtra() }
            }
        }, {
            ctx.main.post {
                if (mine == turn) { unsubscribe = null; refusedAt = ctx.now() }
            }
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        subscribe()
    }

    override fun onDetachedFromWindow() {
        turn++
        ctx.main.removeCallbacks(retry)
        unsubscribe?.invoke()
        unsubscribe = null
        refusedAt = null
        super.onDetachedFromWindow()
    }

    /** How far above and below its baseline the line of [extra] reaches, px: its icon is centered on half an x's height (`vertical-align: middle`). */
    private fun extraLine(): Pair<Float, Float> {
        val per = GeckoSnap.perPx(ctx.dp)
        val above = GeckoSnap.baselineInLine(extra.paint, GeckoSnap.lineAu(extra.paint, ctx.dp), ctx.dp).toFloat() / per
        val x = Rect().also { extra.paint.getTextBounds("x", 0, 1, it) }.height() / 2f
        return if (extraIcon.visibility == GONE) above to line - above else max(above, extraIconPx / 2f + x) to max(line - above, extraIconPx / 2f - x)
    }

    private fun endHeight(): Float {
        val (above, below) = extraLine()
        val more = when {
            extra.visibility == GONE -> 0f
            stacked -> above + below + extra.lineCount * line
            else -> above + below + (extra.lineCount - 1) * line
        }
        return temperature.lineCount * line + more
    }

    override fun fractionalHeight(): Float = maxOf(40f * ctx.dp, labels?.exactHeight ?: line, endHeight())

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val content = max(0, width - paddingLeft - paddingRight)
        val rest = content - iconPx - textGap - endGap
        // `.info` never gets under its 60 px (`flex: 1 0 60px`); `.attributes` shrinks to its longest word, then runs out of the row.
        val (tFull, tWord) = EntityRowSupport.textWrapWidths(temperature)
        val (eFull, eWord) = if (extra.visibility == GONE) 0 to 0 else EntityRowSupport.textWrapWidths(extra)
        val beside = if (extraIcon.visibility == GONE) 0 else ceil(extraIconPx + space).toInt()
        val full = max(tFull, beside + eFull)
        endWidth = min(full, maxOf(rest - ctx.px(60f), tWord, eWord, if (beside > 0) extraIconPx else 0))
        stacked = beside > 0 && beside + eWord > endWidth
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        temperature.measure(MeasureSpec.makeMeasureSpec(endWidth, MeasureSpec.AT_MOST), free)
        extra.measure(MeasureSpec.makeMeasureSpec(if (stacked) endWidth else endWidth - beside, MeasureSpec.AT_MOST), free)
        extraIcon.measure(MeasureSpec.makeMeasureSpec(extraIconPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(extraIconPx, MeasureSpec.EXACTLY))
        val side = MeasureSpec.makeMeasureSpec(iconPx, MeasureSpec.EXACTLY)
        picture.measure(side, side)
        glyph.measure(side, side)
        if (labels == null) name.gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.START
        info.measure(MeasureSpec.makeMeasureSpec(max(ctx.px(60f), rest - endWidth), MeasureSpec.EXACTLY), free)
        setMeasuredDimension(width, resolveSize(fractionalHeight().roundToInt(), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = pageRtl(this)
        fun put(v: View, start: Int, width: Int) {
            val left = if (rtl) this.width - start - width else start
            v.layout(left, (height - v.measuredHeight) / 2, left + width, (height - v.measuredHeight) / 2 + v.measuredHeight)
        }
        val start = paddingLeft
        put(picture, start, iconPx)
        put(glyph, start, iconPx)
        put(info, start + iconPx + textGap, info.measuredWidth)
        // The end's own lines are right-aligned and left to right on every page.
        val endStart = start + iconPx + textGap + info.measuredWidth + endGap
        val end = if (rtl) this.width - endStart else endStart + endWidth
        temperature.layout(end - temperature.measuredWidth, 0, end, temperature.measuredHeight)
        extra.layout(end - extra.measuredWidth, 0, end, extra.measuredHeight)
        val iconRight = if (stacked) end else (end - extra.measuredWidth - space).roundToInt()
        extraIcon.layout(iconRight - extraIconPx, 0, iconRight, extraIconPx)
        snap()
    }

    override fun placeAt(exactTop: Float, top: Int) {
        exactAu = GeckoSnap.au(exactTop, ctx.dp) - top * GeckoSnap.perPx(ctx.dp)
        snap()
    }

    /** Puts every line's baseline, and the picture, on the px GeckoView draws them at from the row's unrounded top ([GeckoSnap]). */
    private fun snap() {
        val dp = ctx.dp
        val e = exactAu ?: 0
        val box = GeckoSnap.au(fractionalHeight(), dp)
        fun top(v: View, at: Int) = v.offsetTopAndBottom(at - v.top)
        for (v in listOf(picture, glyph)) top(v, GeckoSnap.centeredTop(e, box, iconPx, dp))
        if (labels != null) labels.snap(e - labels.top * GeckoSnap.perPx(dp), box)
        else name.baselineAt(GeckoSnap.centeredBaseline(e, box, GeckoSnap.lineAu(name.paint, dp), name.paint, dp))
        val lineAu = GeckoSnap.lineAu(temperature.paint, dp)
        fun baseline(v: TextView, au: Int) = top(v, GeckoSnap.snap(au, dp) - v.baseline)
        val first = e + (box - GeckoSnap.au(endHeight(), dp)) / 2
        baseline(temperature, first + GeckoSnap.baselineInLine(temperature.paint, lineAu, dp))
        val second = first + temperature.lineCount * lineAu
        val (above, below) = extraLine()
        val on = second + GeckoSnap.au(above, dp)
        baseline(extra, if (stacked) second + GeckoSnap.au(above + below, dp) + GeckoSnap.baselineInLine(extra.paint, lineAu, dp) else on)
        val x = Rect().also { extra.paint.getTextBounds("x", 0, 1, it) }.height() / 2f
        top(extraIcon, GeckoSnap.snap(on - GeckoSnap.au(x + extraIconPx / 2f, dp), dp))
    }

    /** The card's `#states > div > * { overflow: clip visible }`: what runs out of the row's sides doesn't show. */
    override fun dispatchDraw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(paddingLeft.toFloat(), -1e5f, (width - paddingRight).toFloat(), 1e5f)
        super.dispatchDraw(canvas)
        canvas.restore()
    }

    private companion object {
        /** How long a refused subscription isn't asked for again. */
        const val RETRY_MS = 30_000L
    }
}
