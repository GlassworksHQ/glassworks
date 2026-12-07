/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native `custom:bar-card` (Tier 2): one rounded horizontal bar per entity (`entity` or `entities`), its fill easing
 * to the state, colored by `severity` ranges or `color`, with the icon outside and the name and value inside by
 * default (`positions: { icon, name, value }` take `inside`, `outside` or `off`).
 */
class BarCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    /** One `severity` range: values in [from]..[to] draw in [color]. */
    data class Severity(val from: Double, val to: Double, val color: Int)

    /** One bar's settings, card-level values filled in. */
    data class BarSpec(
        val entity: String,
        val name: String?,
        val icon: String?,
        val color: Int?,
        val min: Double,
        val max: Double,
        val unit: String?,
        val severity: List<Severity>,
        val tapAction: JSONObject?,
        val holdAction: JSONObject?,
    )

    /** One rendered bar, for live updates (and tests). */
    internal class Row(val spec: BarSpec, val fill: BarFillView, val nameView: TextView, val valueView: TextView, val iconView: MdiIconView)

    val specs: List<BarSpec> = parseSpecs(config.raw)
    private val heightDp = configNumber(config.raw, "height", 36.0).toFloat().coerceIn(8f, 120f)
    private val positions = config.raw.optJSONObject("positions")
    private val iconPos = positions?.optString("icon", "")?.ifEmpty { null } ?: "outside"
    private val namePos = positions?.optString("name", "")?.ifEmpty { null } ?: "inside"
    private val valuePos = positions?.optString("value", "")?.ifEmpty { null } ?: "inside"
    private val decimals: Int? = config.raw.opt("decimal")?.let { (it as? Number)?.toInt() ?: it.toString().toIntOrNull() }
    internal val rows = ArrayList<Row>()

    init {
        val col = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(14f), ctx.px(12f), ctx.px(14f), ctx.px(12f))
        }
        config.title?.let { t ->
            col.addView(graphLabel(ctx, ctx.scaledSp(16f), ctx.theme.primaryTextColor, Inter.MEDIUM).apply { text = t },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(10f) })
        }
        specs.forEachIndexed { i, spec ->
            col.addView(buildRow(spec), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (i > 0) topMargin = ctx.px(8f)
            })
        }
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun buildRow(spec: BarSpec): View {
        val barColor = spec.color ?: ctx.theme.primaryColor
        val row = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setGuardedClickListener {
                ctx.performAction(ActionConfig.parse(spec.tapAction ?: config.raw.optJSONObject("tap_action")), spec.entity)
            }
            val hold = spec.holdAction ?: config.raw.optJSONObject("hold_action")
            bindHoldAction(ctx, ActionConfig.parse(hold, "more-info"), spec.entity)
        }
        val textSp = ctx.scaledSp(if (heightDp < 26f) 12f else 14f)
        val iconView = MdiIconView(ctx.context)
        val nameView = graphLabel(ctx, textSp, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val valueView = graphLabel(ctx, textSp, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
            maxLines = 1
            fontFeatureSettings = "tnum"
        }
        val fill = BarFillView(ctx.context, CardSurface.withAlpha(barColor, 0.22f), minOf(ctx.theme.cardBorderRadiusDp, heightDp / 2f) * ctx.dp)
        val iconSize = ctx.px(minOf(24f, heightDp * 0.66f).coerceAtLeast(14f))

        if (iconPos == "outside") row.addView(iconView, LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = ctx.px(10f) })
        if (namePos == "outside") row.addView(nameView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = ctx.px(10f) })
        val bar = FrameLayout(ctx.context)
        bar.addView(fill, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val inside = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(10f), 0, ctx.px(10f), 0)
        }
        if (iconPos == "inside") inside.addView(iconView, LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = ctx.px(8f) })
        if (namePos == "inside") inside.addView(nameView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        else inside.addView(View(ctx.context), LinearLayout.LayoutParams(0, 1, 1f))
        if (valuePos == "inside") inside.addView(valueView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(8f) })
        bar.addView(inside, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        row.addView(bar, LinearLayout.LayoutParams(0, ctx.px(heightDp), 1f))
        if (valuePos == "outside") row.addView(valueView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(10f) })

        val r = Row(spec, fill, nameView, valueView, iconView)
        rows += r
        observe(spec.entity) { s -> bindRow(r, s) }
        return row
    }

    private fun bindRow(row: Row, s: dev.glassworks.engine.vitro.data.EntityState?) {
        val spec = row.spec
        val v = s?.state?.toDoubleOrNull()
        val span = (spec.max - spec.min).takeIf { kotlin.math.abs(it) > 1e-9 } ?: 1.0
        val frac = if (v != null) ((v - spec.min) / span).toFloat().coerceIn(0f, 1f) else 0f
        val color = v?.let { severityColor(spec.severity, it) } ?: spec.color ?: ctx.theme.primaryColor
        row.fill.update(frac, color)
        row.nameView.text = spec.name ?: s?.friendlyName ?: spec.entity
        val unit = spec.unit ?: s?.unit.orEmpty()
        row.valueView.text = when {
            v != null -> formatNumber(v, decimals) + when {
                unit.isEmpty() -> ""
                unit == "%" -> "%"
                else -> " $unit"
            }
            s == null -> "–"
            else -> s.formattedState()
        }
        row.iconView.setIcon(MdiIcons.resolveIconName(spec.icon, s), color)
    }

    companion object {
        fun parseSeverity(arr: org.json.JSONArray?): List<Severity> {
            if (arr == null) return emptyList()
            val out = ArrayList<Severity>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val color = configColor(o.opt("color")) ?: continue
                out += Severity(
                    configNumber(o, "from", Double.NEGATIVE_INFINITY),
                    configNumber(o, "to", Double.POSITIVE_INFINITY),
                    color,
                )
            }
            return out
        }

        /** bar-card's rule: the first range holding [value] (both ends inclusive), or null. */
        fun severityColor(ranges: List<Severity>, value: Double): Int? = ranges.firstOrNull { value >= it.from && value <= it.to }?.color

        /** Every bar the card draws: `entities` (strings or objects) or the single `entity`, card values as defaults. */
        fun parseSpecs(raw: JSONObject): List<BarSpec> {
            val min = configNumber(raw, "min", 0.0)
            val max = configNumber(raw, "max", 100.0)
            val color = configColor(raw.opt("color"))
            val severity = parseSeverity(raw.optJSONArray("severity"))
            val unit = raw.optString("unit_of_measurement", "").ifEmpty { null }
            fun base(entity: String) = BarSpec(
                entity, raw.optString("name", "").ifEmpty { null }, raw.optString("icon", "").ifEmpty { null },
                color, min, max, unit, severity, null, null,
            )
            val arr = raw.optJSONArray("entities")
            if (arr == null || arr.length() == 0) {
                val e = raw.optString("entity", "").ifEmpty { return emptyList() }
                return listOf(base(e))
            }
            val out = ArrayList<BarSpec>(arr.length())
            for (i in 0 until arr.length()) {
                when (val item = arr.opt(i)) {
                    is String -> if (item.isNotBlank()) out += base(item).copy(name = null, icon = null)
                    is JSONObject -> {
                        val e = item.optString("entity", "").ifEmpty { continue }
                        out += BarSpec(
                            entity = e,
                            name = item.optString("name", "").ifEmpty { null },
                            icon = item.optString("icon", "").ifEmpty { null },
                            color = configColor(item.opt("color")) ?: color,
                            min = configNumber(item, "min", min),
                            max = configNumber(item, "max", max),
                            unit = item.optString("unit_of_measurement", "").ifEmpty { null } ?: unit,
                            severity = item.optJSONArray("severity")?.let(::parseSeverity) ?: severity,
                            tapAction = item.optJSONObject("tap_action"),
                            holdAction = item.optJSONObject("hold_action"),
                        )
                    }
                }
            }
            return out
        }
    }
}

/** A bar-card bar: a rounded translucent track and a fill that eases to its fraction over 240 ms. */
internal class BarFillView(context: Context, private val trackColor: Int, private val radiusPx: Float) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val clip = Path()
    private var fraction = 0f
    private var animator: ValueAnimator? = null

    var targetFraction = -1f
        private set
    var fillColor: Int = 0
        private set

    fun update(frac: Float, color: Int) {
        fillColor = color
        val to = frac.coerceIn(0f, 1f)
        if (to == targetFraction) {
            invalidate()
            return
        }
        targetFraction = to
        animator?.cancel()
        val from = fraction
        animator = HaMotion.run(this, FILL_MS) { t ->
            fraction = HaMotion.lerp(from, to, t)
            invalidate()
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        if (targetFraction >= 0f) fraction = targetFraction
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = radiusPx.coerceAtMost(h / 2f)
        rect.set(0f, 0f, w, h)
        paint.color = trackColor
        canvas.drawRoundRect(rect, r, r, paint)
        if (fraction <= 0f) return
        clip.reset()
        clip.addRoundRect(rect, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        paint.color = fillColor
        rect.set(0f, 0f, w * fraction, h)
        canvas.drawRect(rect, paint)
        canvas.restore()
    }

    private companion object {
        const val FILL_MS = 240L
    }
}

internal object BarCardSpec : CardSpec(
    type = "custom:bar-card",
    build = { BarCardView(ctx, card) },
)
