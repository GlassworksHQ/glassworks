/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * Native `custom:modern-circular-gauge` (Tier 2): a round-capped Canvas ring (`gauge_type` `standard` = 270°,
 * `half` = 180°, `full` = 360°) whose arc eases to the state over 240 ms, colored by `segments`, with the value,
 * unit, an optional `secondary` line and the name in its middle.
 */
class ModernCircularGaugeCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    /** One `segments` entry: from [from] up, the arc is [color]. */
    data class Segment(val from: Double, val color: Int)

    val gaugeType: String = config.raw.optString("gauge_type", "standard").lowercase(Locale.ROOT).let {
        if (it in setOf("standard", "half", "full")) it else "standard"
    }
    val minVal: Double = configNumber(config.raw, "min", 0.0)
    val maxVal: Double = configNumber(config.raw, "max", 100.0)
    val segments: List<Segment> = parseSegments(config.raw.optJSONArray("segments"))
    private val smooth = config.raw.optBoolean("smooth_segments", false)
    private val startFromZero = config.raw.optBoolean("start_from_zero", false)
    private val showState = config.raw.optBoolean("show_state", true)
    private val showName = config.raw.optBoolean("show_name", true)
    private val showIcon = config.raw.optBoolean("show_icon", true)
    private val decimals: Int? = config.raw.opt("decimals")?.let { (it as? Number)?.toInt() ?: it.toString().toIntOrNull() }

    /** `secondary` as an entity id plus its own unit and show flag, or null. */
    private val secondaryEntity: String?
    private val secondaryUnit: String?
    private val secondaryShowState: Boolean

    internal val ring = GaugeRingView(
        ctx.context,
        trackColor = ctx.theme.dividerColor,
        textColor = ctx.theme.primaryTextColor,
        secondaryColor = ctx.theme.secondaryTextColor,
        sweep = sweepFor(gaugeType),
        fontScale = ctx.theme.fontScale,
    )
    // modern-circular-gauge's `.name`: `white-space: nowrap; overflow: hidden; text-overflow: ellipsis`
    // (v0.15.0 src/card/modern-circular-gauge.ts:1594-1600).
    internal val nameView = graphLabel(ctx, ctx.scaledSp(14f), ctx.theme.primaryTextColor, Inter.MEDIUM, cut = true).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    init {
        val sec = config.raw.opt("secondary")
        when (sec) {
            is JSONObject -> {
                secondaryEntity = sec.optString("entity", "").ifEmpty { null }
                secondaryUnit = sec.optString("unit", "").ifEmpty { null }
                secondaryShowState = sec.optBoolean("show_state", true)
            }
            is String -> {
                secondaryEntity = sec.takeIf { '.' in it && !isTemplate(it) }
                secondaryUnit = null
                secondaryShowState = true
            }
            else -> {
                secondaryEntity = config.raw.optString("secondary_entity", "").ifEmpty { null }
                secondaryUnit = null
                secondaryShowState = true
            }
        }

        val col = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.px(12f), ctx.px(14f), ctx.px(12f), ctx.px(12f))
        }
        val ringHeight = if (gaugeType == "half") 92f else 136f
        col.addView(ring, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(ringHeight)))
        if (showName) col.addView(nameView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(6f) })
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val eid = config.entity
        if (eid != null) {
            isClickable = true
            enablePressFeedback()
            setOnClickListener { ctx.performAction(ActionConfig.parse(config.raw.optJSONObject("tap_action")), eid) }
            bindHoldAction(holdFor(config.raw, eid), eid)
            bindDoubleTapAction(ActionConfig.doubleTap(config.raw), eid)
            observe(eid) { s -> bindPrimary(eid, s) }
        }
        secondaryEntity?.let { sid ->
            observe(sid) { s ->
                if (!secondaryShowState || s == null) {
                    ring.setSecondary(null)
                } else {
                    val num = s.state.toDoubleOrNull()
                    val unit = secondaryUnit ?: s.unit.orEmpty()
                    val suffix = if (unit.isEmpty()) "" else " $unit"
                    ring.setSecondary(if (num != null) formatNumber(num, decimals) + suffix else s.formattedState())
                }
            }
        }
    }

    private fun bindPrimary(eid: String, s: dev.glassworks.engine.vitro.data.EntityState?) {
        val v = s?.state?.toDoubleOrNull()
        val span = (maxVal - minVal).takeIf { kotlin.math.abs(it) > 1e-9 } ?: 1.0
        fun frac(x: Double) = ((x - minVal) / span).toFloat().coerceIn(0f, 1f)
        val to = if (v != null) frac(v) else 0f
        val from = if (startFromZero) frac(0.0) else 0f
        val color = v?.let { segmentColor(segments, it, smooth) } ?: ctx.theme.primaryColor
        val unit = config.raw.optString("unit", "").ifEmpty { s?.unit.orEmpty() }
        val valueText = when {
            !showState -> ""
            v != null -> formatNumber(v, decimals)
            s == null -> "–"
            else -> s.formattedState()
        }
        val icon = if (showIcon && (config.icon != null || s != null)) MdiIcons.resolveIconName(config.icon, s) else null
        ring.update(from, to, color, valueText, if (v != null && showState) unit else "", icon)
        nameView.text = config.name(s) ?: s?.friendlyName ?: eid
    }

    companion object {
        fun sweepFor(type: String): Float = when (type) {
            "full" -> 360f
            "half" -> 180f
            else -> 270f
        }

        fun parseSegments(arr: org.json.JSONArray?): List<Segment> {
            if (arr == null) return emptyList()
            val out = ArrayList<Segment>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val from = configNumber(o, "from", Double.NaN).takeIf { !it.isNaN() } ?: continue
                val color = configColor(o.opt("color")) ?: continue
                out += Segment(from, color)
            }
            return out.sortedBy { it.from }
        }

        /**
         * The arc color at [value]: the last segment at or below it, or, with [smooth], a blend between the two
         * segments around it. Below every segment the first one's color holds; no segments gives null.
         */
        fun segmentColor(segments: List<Segment>, value: Double, smooth: Boolean = false): Int? {
            if (segments.isEmpty()) return null
            val idx = segments.indexOfLast { value >= it.from }
            if (idx < 0) return segments.first().color
            val cur = segments[idx]
            if (!smooth || idx == segments.lastIndex) return cur.color
            val next = segments[idx + 1]
            val t = ((value - cur.from) / (next.from - cur.from).coerceAtLeast(1e-9)).toFloat().coerceIn(0f, 1f)
            return HaMotion.lerpColor(cur.color, next.color, t)
        }
    }
}

/** The ring of [ModernCircularGaugeCardView]: track, round-capped active arc and centered labels. */
internal class GaugeRingView(
    context: Context,
    private val trackColor: Int,
    textColor: Int,
    secondaryColor: Int,
    val sweep: Float,
    private val fontScale: Float,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        cssTypeface = VitroFonts.typeface(context, Inter.MEDIUM, 32f)
        textAlign = Paint.Align.LEFT
        fontFeatureSettings = "tnum"
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = secondaryColor
        cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, 14f)
        textAlign = Paint.Align.LEFT
    }
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = secondaryColor
        cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, 12f)
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }
    private val iconColor = secondaryColor
    private val oval = RectF()
    private var startFrac = 0f
    private var fraction = 0f
    private var animator: ValueAnimator? = null
    private var icon: String? = null
    private var iconDrawable: MdiIconDrawable? = null

    /** The arc's end as 0..1 of the sweep, once any animation settles. */
    var targetFraction = -1f
        private set
    var activeColor: Int = 0
        private set
    var valueText: String = "–"
        private set
    var unitText: String = ""
        private set
    var secondaryText: String? = null
        private set

    fun update(from: Float, to: Float, color: Int, value: String, unit: String, iconName: String?) {
        startFrac = from.coerceIn(0f, 1f)
        activeColor = color
        valueText = value
        unitText = unit
        if (iconName != icon) {
            icon = iconName
            iconDrawable = null
        }
        val target = to.coerceIn(0f, 1f)
        if (target == targetFraction) {
            invalidate()
            return
        }
        targetFraction = target
        animator?.cancel()
        val start = fraction
        animator = HaMotion.run(this, SWEEP_MS) { t ->
            fraction = HaMotion.lerp(start, target, t)
            invalidate()
        }
        invalidate()
    }

    fun setSecondary(text: String?) {
        secondaryText = text
        invalidate()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        if (targetFraction >= 0f) fraction = targetFraction
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val half = sweep <= 180f
        // A half ring sits on the bottom edge; the others are centered (a 270° arc drops a little for balance).
        val maxR = if (half) minOf(width / 2f, height.toFloat()) else minOf(width, height) / 2f
        val stroke = (maxR * 0.13f).coerceIn(6f * dp, 16f * dp)
        val r = (maxR - stroke / 2f - 2f * dp).coerceAtLeast(12f * dp)
        val cx = width / 2f
        val cy = when {
            half -> height - stroke / 2f - 2f * dp
            sweep < 360f -> height / 2f + r * 0.08f
            else -> height / 2f
        }
        oval.set(cx - r, cy - r, cx + r, cy + r)
        val startAngle = when {
            sweep >= 360f -> 270f
            half -> 180f
            else -> 135f
        }
        arcPaint.strokeWidth = stroke
        arcPaint.color = trackColor
        canvas.drawArc(oval, startAngle, sweep, false, arcPaint)
        val lo = minOf(startFrac, fraction)
        val hi = maxOf(startFrac, fraction)
        if (hi - lo > 0.0005f) {
            arcPaint.color = activeColor
            canvas.drawArc(oval, startAngle + sweep * lo, sweep * (hi - lo), false, arcPaint)
        }

        val inner = (r - stroke) * if (half) 1.6f else 1.5f
        val baseValue = (r * if (half) 0.5f else 0.42f).coerceAtMost(40f * dp * fontScale)
        valuePaint.textSize = baseValue
        unitPaint.textSize = baseValue * 0.42f
        var vw = valuePaint.measureText(valueText)
        var uw = if (unitText.isEmpty()) 0f else unitPaint.measureText(unitText) + 3f * dp
        if (vw + uw > inner && vw + uw > 0f) {
            val k = inner / (vw + uw)
            valuePaint.textSize *= k
            unitPaint.textSize *= k
            vw *= k
            uw *= k
        }
        val baseline = if (half) cy - 4f * dp else cy + valuePaint.textSize * 0.34f
        val x0 = cx - (vw + uw) / 2f
        canvas.drawText(valueText, x0, baseline, valuePaint)
        if (unitText.isNotEmpty()) {
            canvas.drawText(unitText, x0 + vw + 3f * dp, baseline - valuePaint.textSize * 0.38f, unitPaint)
        }
        secondaryText?.takeIf { it.isNotEmpty() }?.let { sec ->
            secondaryPaint.textSize = (baseValue * 0.36f).coerceAtLeast(10f * dp)
            val y = if (half) baseline - valuePaint.textSize - 2f * dp else baseline + secondaryPaint.textSize + 6f * dp
            canvas.drawText(sec, cx, y, secondaryPaint)
        }
        icon?.let { name ->
            if (half) return@let
            val size = (r * 0.3f).toInt().coerceIn((14f * dp).toInt(), (28f * dp).toInt())
            val d = iconDrawable ?: MdiIconDrawable(name, iconColor, size).also { iconDrawable = it }
            val top = (baseline - valuePaint.textSize - size - 4f * dp).toInt()
            d.setBounds((cx - size / 2f).toInt(), top, (cx + size / 2f).toInt(), top + size)
            d.draw(canvas)
        }
    }

    private companion object {
        const val SWEEP_MS = 240L
    }
}

internal object ModernCircularGaugeCardSpec : CardSpec(
    type = "custom:modern-circular-gauge",
    build = { ModernCircularGaugeCardView(ctx, card) },
)
