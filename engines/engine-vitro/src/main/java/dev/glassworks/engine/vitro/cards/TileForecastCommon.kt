/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Shared forecast feature helpers ported from HA frontend `card-features/common/forecast.ts`,
 * `common/temperature-palette.ts`, and `common/graph-labels.ts` (identical across HA 2026.10, 2026.11, and 2026.12).
 */
internal object TileForecastCommon {
    const val FORECAST_DAILY = 1
    const val FORECAST_HOURLY = 2
    const val FORECAST_TWICE_DAILY = 4

    const val DEFAULT_DAYS_TO_SHOW = 7
    const val DEFAULT_HOURS_TO_SHOW = 24
    const val MS_PER_HOUR = 3_600_000L
    const val ERROR_RETRY_MS = 30_000L
    const val LABEL_HEIGHT_CSS = 10f
    const val LABEL_SIZE_CSS = 9f
    const val LABEL_GAP_CSS = 2f

    fun supportsForecast(s: EntityState?): Boolean =
        s != null && s.domain == "weather" &&
            (s.supports(FORECAST_DAILY) || s.supports(FORECAST_TWICE_DAILY) || s.supports(FORECAST_HOURLY))

    fun supportedForecastTypes(s: EntityState): List<String> = buildList {
        if (s.supports(FORECAST_DAILY)) add("daily")
        if (s.supports(FORECAST_TWICE_DAILY)) add("twice_daily")
        if (s.supports(FORECAST_HOURLY)) add("hourly")
    }

    fun resolveForecastResolution(s: EntityState?, configured: String?): String? {
        if (s == null) return null
        val supported = supportedForecastTypes(s)
        if (configured != null && configured in supported) return configured
        return supported.firstOrNull()
    }

    fun parsePositiveInt(cfg: JSONObject, key: String, default: Int): Int {
        if (cfg.isNull(key)) return default
        val n = when (val v = cfg.opt(key)) {
            is Number -> v.toDouble()
            is String -> HaGraph.jsNumber(v)
            else -> Double.NaN
        }
        val floored = floor(n)
        return if (floored.isFinite() && floored >= 1.0) {
            floored.coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()
        } else {
            default
        }
    }

    fun parseNumber(v: Any?): Double? = when (v) {
        is Number -> v.toDouble().takeIf { it.isFinite() }
        is String -> HaGraph.jsNumber(v).takeIf { it.isFinite() }
        else -> null
    }

    // --- temperature-palette.ts ------------------------------------------------------------------------------------

    private const val PALETTE_MIN = -6
    private val PALETTE_RGB: Array<IntArray> = arrayOf(
        rgb(0x24, 0x9d, 0xf2), rgb(0x23, 0x9d, 0xec), rgb(0x23, 0x9f, 0xec), rgb(0x23, 0xa3, 0xeb),
        rgb(0x23, 0xa6, 0xeb), rgb(0x23, 0xa9, 0xe9), rgb(0x22, 0xab, 0xe6), rgb(0x22, 0xae, 0xe4),
        rgb(0x22, 0xb1, 0xe0), rgb(0x21, 0xb1, 0xdd), rgb(0x23, 0xb6, 0xda), rgb(0x28, 0xb8, 0xd6),
        rgb(0x2a, 0xbd, 0xd3), rgb(0x2f, 0xbf, 0xcf), rgb(0x34, 0xc4, 0xcc), rgb(0x36, 0xc6, 0xc9),
        rgb(0x43, 0xc9, 0xc0), rgb(0x59, 0xc9, 0xb3), rgb(0x6f, 0xc9, 0xa3), rgb(0x82, 0xc9, 0x92),
        rgb(0x98, 0xc9, 0x85), rgb(0xa8, 0xc9, 0x77), rgb(0xb9, 0xc7, 0x62), rgb(0xc7, 0xc7, 0x4d),
        rgb(0xd1, 0xbe, 0x31), rgb(0xdb, 0xb9, 0x21), rgb(0xe6, 0xba, 0x22), rgb(0xec, 0xc1, 0x23),
        rgb(0xec, 0xba, 0x23), rgb(0xee, 0xb4, 0x24), rgb(0xec, 0xaa, 0x23), rgb(0xec, 0xa0, 0x23),
        rgb(0xec, 0x97, 0x23), rgb(0xec, 0x8f, 0x23), rgb(0xec, 0x85, 0x23), rgb(0xec, 0x7c, 0x23),
        rgb(0xee, 0x7f, 0x24), rgb(0xe6, 0x71, 0x22), rgb(0xdf, 0x63, 0x21), rgb(0xdf, 0x5b, 0x21),
        rgb(0xdd, 0x54, 0x21), rgb(0xdb, 0x4c, 0x21), rgb(0xdb, 0x41, 0x21), rgb(0xdb, 0x37, 0x21),
        rgb(0xd6, 0x2f, 0x20), rgb(0xcc, 0x30, 0x1f), rgb(0xc2, 0x2a, 0x1d), rgb(0xca, 0x2d, 0x1e),
        rgb(0xc8, 0x2c, 0x1d),
    )
    private val PALETTE_MAX = PALETTE_MIN + PALETTE_RGB.size - 1

    private fun rgb(r: Int, g: Int, b: Int) = intArrayOf(r, g, b)

    fun paletteColor(tempC: Double, alpha: Int = 255): Int {
        val clamped = tempC.coerceIn(PALETTE_MIN.toDouble(), PALETTE_MAX.toDouble())
        val idx = clamped - PALETTE_MIN
        val i0 = floor(idx).toInt()
        val i1 = min(i0 + 1, PALETTE_RGB.size - 1)
        val frac = idx - i0
        val a = PALETTE_RGB[i0]
        val b = PALETTE_RGB[i1]
        val r = (a[0] + (b[0] - a[0]) * frac).roundToInt().coerceIn(0, 255)
        val g = (a[1] + (b[1] - a[1]) * frac).roundToInt().coerceIn(0, 255)
        val bl = (a[2] + (b[2] - a[2]) * frac).roundToInt().coerceIn(0, 255)
        return Color.argb(alpha, r, g, bl)
    }

    fun absoluteGradient(minC: Double, maxC: Double, nStops: Int = 5, alpha: Int = 255): Pair<IntArray, FloatArray> =
        buildStops(minC, maxC, nStops, alpha) { it }

    fun relativeGradient(minC: Double, maxC: Double, nStops: Int = 3, alpha: Int = 255): Pair<IntArray, FloatArray> {
        val mid = (minC + maxC) / 2.0
        val compression = (-0.15 + 0.025 * mid).coerceIn(0.05, 1.0)
        return buildStops(minC, maxC, nStops, alpha) { t -> mid + compression * (t - mid) }
    }

    private fun buildStops(
        minC: Double,
        maxC: Double,
        nStops: Int,
        alpha: Int,
        effective: (Double) -> Double,
    ): Pair<IntArray, FloatArray> {
        val colors = IntArray(nStops)
        val positions = FloatArray(nStops)
        for (i in 0 until nStops) {
            val offset = i.toDouble() / (nStops - 1)
            val temp = maxC + offset * (minC - maxC)
            colors[i] = paletteColor(effective(temp), alpha)
            positions[i] = offset.toFloat()
        }
        return colors to positions
    }

    // --- graph-labels.ts -------------------------------------------------------------------------------------------

    fun narrowWeekdayLabel(ms: Long): String {
        val locale = HaLocale.current
        val tz = HaLocale.timeZone(locale)
        return HaIntl.of(locale.language).dateFormat("weekdayNarrow")?.format(ms, tz)
            ?: HaFormat.formatDateWeekdayShort(ms, locale).take(1)
    }

    fun dayLabels(entries: List<ForecastDay>, step: Int): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < entries.size) {
            val ms = WeatherForecastHelpers.parseIsoMs(entries[i].datetime)
            out += if (ms != null) narrowWeekdayLabel(ms) else ""
            i += step
        }
        return out
    }

    fun hourLabels(hoursToShow: Int, nowMs: Long): List<String> {
        val limit = hoursToShow.toLong().coerceAtLeast(1L)
        val maxTime = floor((nowMs + limit * MS_PER_HOUR).toDouble() / MS_PER_HOUR).toLong() * MS_PER_HOUR
        val step = max(1L, (limit / 4.0).roundToLong())
        val out = ArrayList<String>()
        var h = 0L
        while (h <= limit) {
            val t = nowMs + h * MS_PER_HOUR
            if (t > maxTime) break
            out += HaFormat.formatHour(t)
            h += step
        }
        return out
    }

    fun hourSlotLabels(hoursToShow: Int, nowMs: Long): List<Pair<Int, String>> {
        val limit = hoursToShow.toLong().coerceAtLeast(1L)
        val startTime = ceil(nowMs.toDouble() / MS_PER_HOUR).toLong() * MS_PER_HOUR
        val step = max(1L, (limit / 4.0).roundToLong())
        val out = ArrayList<Pair<Int, String>>()
        var i = 0L
        while (i < limit) {
            out += i.toInt() to HaFormat.formatHour(startTime + i * MS_PER_HOUR)
            i += step
        }
        return out
    }

    fun makeLabelView(ctx: VitroCardContext, text: String): TextView =
        cssText(ctx, ctx.fixedTextSize(LABEL_SIZE_CSS), ctx.secondaryInk, 400).apply {
            ctx.onColors(this) { setTextColor(ctx.secondaryInk) }
            this.text = text
            maxLines = 1
            gravity = Gravity.CENTER
            (this as? GeckoCutText)?.centreExactly = true
            lineBox(ctx, this, ctx.fixedTextSize(LABEL_SIZE_CSS), 1f, gecko = true)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
}

/**
 * Label row for forecast tile features (`common/graph-labels.ts`):
 * - [Mode.EQUAL]: `.day-labels` (`display: flex; .day-label { flex: 1; text-align: center }`).
 * - [Mode.SPACE_BETWEEN]: `.hour-labels` (`display: flex; justify-content: space-between`).
 * - [Mode.GRID_SLOTS]: `.hour-slot-labels` (`display: grid; grid-template-columns: repeat(N, 1fr)`).
 */
internal class ForecastLabelsRow(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    enum class Mode { EQUAL, SPACE_BETWEEN, GRID_SLOTS }

    private var mode = Mode.EQUAL
    private var totalSlots = 1
    private val slotIndices = ArrayList<Int>()
    private var renderedKey: Any? = null

    init {
        clipChildren = false
        clipToPadding = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setEqual(labels: List<String>) {
        val key = Mode.EQUAL to labels
        if (key == renderedKey) return
        renderedKey = key
        mode = Mode.EQUAL
        slotIndices.clear()
        removeAllViews()
        for (label in labels) addView(TileForecastCommon.makeLabelView(ctx, label))
        requestLayout()
    }

    fun setSpaceBetween(labels: List<String>) {
        val key = Mode.SPACE_BETWEEN to labels
        if (key == renderedKey) return
        renderedKey = key
        mode = Mode.SPACE_BETWEEN
        slotIndices.clear()
        removeAllViews()
        for (label in labels) addView(TileForecastCommon.makeLabelView(ctx, label))
        requestLayout()
    }

    fun setGridSlots(total: Int, slots: List<Pair<Int, String>>) {
        val key = Triple(Mode.GRID_SLOTS, total, slots)
        if (key == renderedKey) return
        renderedKey = key
        mode = Mode.GRID_SLOTS
        totalSlots = max(1, total)
        slotIndices.clear()
        removeAllViews()
        for ((idx, label) in slots) {
            slotIndices += idx
            addView(TileForecastCommon.makeLabelView(ctx, label))
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = ctx.px(TileForecastCommon.LABEL_HEIGHT_CSS)
        val unspecW = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val atMostH = MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            when (mode) {
                Mode.EQUAL -> {
                    val slotW = if (childCount > 0) (w.toFloat() / childCount).roundToInt() else w
                    child.measure(MeasureSpec.makeMeasureSpec(slotW, MeasureSpec.EXACTLY), atMostH)
                }
                else -> child.measure(unspecW, atMostH)
            }
        }
        setMeasuredDimension(w, h)
    }

    /** Where the row starts in its view and how wide it is, px, as the page has them; the view's own box until [setTrack]. */
    private var start = 0f
    private var track = Float.NaN

    /** The row's exact box: it starts [origin] px into the view and is [width] px wide. The bars' columns are shares of the same box. */
    fun setTrack(origin: Float, width: Float) {
        if (origin == start && width == track) return
        start = origin
        track = width
        placeLabels()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // Another width than the box was given for: the view's own until the next one comes.
        if (abs(track - width) >= 2f) { start = 0f; track = Float.NaN }
        placeLabels()
    }

    private fun placeLabels() {
        val n = childCount
        if (n == 0) return
        val w = if (track.isNaN()) width.toFloat() else track
        when (mode) {
            Mode.EQUAL -> for (i in 0 until n) place(getChildAt(i), i * w / n, w / n, w)
            Mode.SPACE_BETWEEN -> {
                // The labels' own widths: each rounded up, they left less between them and drifted by it.
                val widths = FloatArray(n) { textWidth(getChildAt(it)) }
                val gap = if (n > 1) (w - widths.sum()) / (n - 1) else 0f
                var x = 0f
                for (i in 0 until n) {
                    place(getChildAt(i), x, widths[i], w)
                    x += widths[i] + gap
                }
            }
            Mode.GRID_SLOTS -> {
                val slot = w / totalSlots
                // CSS Grid `1fr` track with `text-align: center; white-space: nowrap`: centers when narrower than
                // the track, pins to the track start when wider so text never overflows left.
                for (i in 0 until n) getChildAt(i).let { place(it, slotIndices[i] * slot, max(slot, textWidth(it)), w) }
            }
        }
    }

    private fun textWidth(label: View) = CssFlex.width(label as TextView)

    /** Centers [label] on a box [wide] px wide that starts [at] px into the row, [row] px wide, counted from the right in a right-to-left page. */
    private fun place(label: View, at: Float, wide: Float, row: Float) {
        val left = start + (if (pageRtl(this)) row - at - wide else at) + (wide - label.measuredWidth) / 2f
        val x = left.roundToInt()
        // Its 9 px line in the middle of the row's 10, which end where the row does, the baseline rounded once.
        val line = ctx.fixedTextSize(TileForecastCommon.LABEL_SIZE_CSS) * ctx.dp * ctx.theme.fontScale
        val fm = (label as TextView).paint.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, label.textSize, line)
        val y = (height - TileForecastCommon.LABEL_HEIGHT_CSS * ctx.dp / 2 - line / 2 + above).roundToInt() - label.baseline
        label.layout(x, y, x + label.measuredWidth, y + label.measuredHeight)
        label.translationX = left - x
    }
}

/**
 * Shared container for `temperature-forecast` and `precipitation-forecast` tile features: handles
 * `weather/subscribe_forecast`, resubscription when `resolvedForecastType` changes, `reset()` when the entity
 * disappears, loading state, `.info` empty/error messages, and `.bars` + [ForecastLabelsRow] layout.
 */
internal abstract class ForecastFeatureView(
    protected val ctx: VitroCardContext,
    config: JSONObject,
    protected val entityId: String,
    private val failedToLoadKey: String,
    private val noForecastKey: String,
) : LinearLayout(ctx.context) {
    protected val configuredType: String? = config.text("forecast_type")
    protected val daysToShow: Int = TileForecastCommon.parsePositiveInt(config, "days_to_show", TileForecastCommon.DEFAULT_DAYS_TO_SHOW)
    protected val hoursToShow: Int = TileForecastCommon.parsePositiveInt(config, "hours_to_show", TileForecastCommon.DEFAULT_HOURS_TO_SHOW)
    protected val showLabels: Boolean = config.opt("show_labels") != false
    private val colorName = config.text("color")
    protected val customColor: Int? get() = HaStateColor.cssColor(ctx, colorName)

    protected var stateObj: EntityState? = null
        private set
    protected var forecast: List<ForecastDay>? = null
        private set
    protected var subscribedType: String? = null
        private set
    private var error: String? = null
    private var lastErrorAtMs: Long = Long.MIN_VALUE
    private var wasUnavailable: Boolean = false
    private var unsubscribe: (() -> Unit)? = null
    private var subToken = 0

    protected val barsHost = FrameLayout(ctx.context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    protected val labelsRow = ForecastLabelsRow(ctx).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val infoView = textView(ctx, ctx.pageSize(PageSize.S), ctx.secondaryInk, Inter.REGULAR).apply {
        ctx.onColors(this) { setTextColor(ctx.secondaryInk) }
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        // `pointer-events: none !important`: taps fall through to the tile.
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ctx.onColors(barsHost) { barsHost.getChildAt(0)?.invalidate() }
        addView(infoView, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(
            barsHost,
            LayoutParams(MATCH_PARENT, 0, 1f).apply {
                if (showLabels) bottomMargin = ctx.px(TileForecastCommon.LABEL_GAP_CSS)
            },
        )
        labelsRow.visibility = GONE
        addView(labelsRow, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** The feature's exact box in its row: it starts [origin] px into this view and is [track] px wide. */
    fun setTrack(origin: Double, track: Double) = labelsRow.setTrack(origin.toFloat(), track.toFloat())

    private fun canRetryAfterError(): Boolean =
        error == null || lastErrorAtMs == Long.MIN_VALUE || abs(ctx.now() - lastErrorAtMs) >= TileForecastCommon.ERROR_RETRY_MS

    fun bind(s: EntityState?) {
        val prevUnavailable = wasUnavailable
        wasUnavailable = s?.state == "unavailable"
        stateObj = s
        val supported = TileForecastCommon.supportsForecast(s)
        visibility = if (supported) VISIBLE else INVISIBLE
        if (!supported) {
            unsubscribeForecast()
            error = null
            lastErrorAtMs = Long.MIN_VALUE
            updateContent()
            return
        }
        if (prevUnavailable && !wasUnavailable && error != null) {
            error = null
            lastErrorAtMs = Long.MIN_VALUE
        }
        val resolved = TileForecastCommon.resolveForecastResolution(s, configuredType)
        if (resolved != subscribedType && (unsubscribe != null || (canRetryAfterError() && isAttachedToWindow))) {
            unsubscribeForecast()
            if (isAttachedToWindow) subscribeForecast()
        } else if (unsubscribe == null && isAttachedToWindow && canRetryAfterError()) {
            subscribeForecast()
        }
        updateContent()
    }

    fun reset() {
        unsubscribeForecast()
        forecast = null
        error = null
        lastErrorAtMs = Long.MIN_VALUE
        wasUnavailable = false
        updateContent()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (TileForecastCommon.supportsForecast(stateObj) && unsubscribe == null) {
            subscribeForecast()
        }
        updateContent()
    }

    override fun onDetachedFromWindow() {
        unsubscribeForecast()
        super.onDetachedFromWindow()
    }

    private fun unsubscribeForecast() {
        subToken++
        val u = unsubscribe
        unsubscribe = null
        subscribedType = null
        u?.invoke()
    }

    private fun subscribeForecast() {
        if (unsubscribe != null) return
        val resolved = TileForecastCommon.resolveForecastResolution(stateObj, configuredType) ?: return
        val token = ++subToken
        forecast = null
        error = null
        lastErrorAtMs = Long.MIN_VALUE
        subscribedType = resolved
        val msg = JSONObject()
            .put("type", "weather/subscribe_forecast")
            .put("entity_id", entityId)
            .put("forecast_type", resolved)
        unsubscribe = ctx.whileShown.subscribeWs(
            msg,
            { ev ->
                ctx.main.post {
                    if (token != subToken) return@post
                    forecast = ForecastDay.parseList(ev.optJSONArray("forecast"))
                    error = null
                    lastErrorAtMs = Long.MIN_VALUE
                    updateContent()
                }
            },
            { err ->
                ctx.main.post {
                    if (token != subToken) return@post
                    unsubscribe = null
                    subscribedType = null
                    error = err?.text("message") ?: err?.text("code").orEmpty()
                    lastErrorAtMs = ctx.now()
                    updateContent()
                }
            },
        )
    }

    protected fun updateContent() {
        val err = error
        if (err != null) {
            infoView.text = HaText.ui(failedToLoadKey, "error" to err)
            infoView.visibility = VISIBLE
            barsHost.visibility = GONE
            labelsRow.visibility = GONE
            return
        }
        val items = forecast
        if (items == null) {
            infoView.visibility = GONE
            barsHost.visibility = GONE
            labelsRow.visibility = GONE
            return
        }
        val hasContent = renderForecast(items)
        if (!hasContent) {
            infoView.text = HaText.ui(noForecastKey)
            infoView.visibility = VISIBLE
            barsHost.visibility = GONE
            labelsRow.visibility = GONE
        } else {
            infoView.visibility = GONE
            barsHost.visibility = VISIBLE
            labelsRow.visibility = if (showLabels) VISIBLE else GONE
        }
    }

    /** Populates the chart and labels for [items]; returns false to display the "no forecast" message. */
    protected abstract fun renderForecast(items: List<ForecastDay>): Boolean

    /** Tests: error message shown in place of the forecast, if any. */
    internal val errorForTests: String? get() = error

    /** Tests: currently subscribed forecast type (`daily`, `twice_daily`, `hourly`, or null). */
    internal val subscribedTypeForTests: String? get() = subscribedType

    /** Tests: text shown in the info view when error/no_forecast is displayed. */
    internal val infoTextForTests: String? get() = if (infoView.visibility == VISIBLE) infoView.text.toString() else null
}
