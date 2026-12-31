/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ErrorCardRow
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaErrorSeverity
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.errorCardContent
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.bindHaActions
import org.json.JSONArray
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * Native HA `gauge` card, as HA 2026's `hui-gauge-card` and `ha-gauge` draw it: 12 px padding, the gauge (at most
 * 250 px wide) over the name on a 28 px line. The gauge is a half ring of radius 40 and stroke 12 in a 100 x 55 box:
 * the track in `--primary-background-color`, the value arc in the severity color (`--info-color` without one), or,
 * with `needle: true`, the severity levels as arcs under a needle. The value is fitted into 55% of the gauge's width
 * and 40% of its height, its box ending 10% above the bottom. In place of the card, HA's `hui-warning` when the
 * entity is missing, unavailable, or its value isn't a number (`isNaN`: unknown, a word, a missing attribute).
 */
class GaugeCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val raw = config.raw
    private val minVal = raw.optDouble("min", 0.0).takeIf { !it.isNaN() } ?: 0.0
    private val maxVal = raw.optDouble("max", 100.0).takeIf { !it.isNaN() } ?: 100.0
    private val needle = raw.optBoolean("needle", false)
    private val info = ctx.theme.color("info-color")
    private val segments = parseSegments(raw.optJSONArray("segments"))
    private val severity = parseSeverity(raw.optJSONObject("severity"), ::severityColorOf)
    private val dial = GaugeCanvasView(
        ctx.context,
        track = ctx.theme.backgroundColor,
        textColor = ctx.primaryInk,
        needleStroke = ctx.theme.plainCardColor,
    )
    // hui-gauge-card's `.title`: `overflow: hidden; text-overflow: ellipsis; white-space: nowrap` (hui-gauge-card.ts:384-394).
    private val nameCss = ctx.pageCssPx(PageSize.M)

    /** Its line, `--ha-line-height-expanded` (2). */
    private val nameLine = 2f * nameCss
    private val nameView = graphLabel(ctx, nameCss, ctx.primaryInk, cut = true).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val col = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }
    private var warning: ErrorCardRow? = null
    private var warningTitle: String? = null
    /** Whether the card has a hold of its own, given back with the gauge after a warning. */
    private var holds = false

    init {
        // `ha-card { padding: var(--ha-space-3); justify-content: center }`.
        col.setPadding(ctx.px(12f), ctx.px(12f), ctx.px(12f), ctx.px(12f))
        col.addView(dial, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(nameView, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(nameLine)))
        addView(col, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        ctx.onColors(this) {
            nameView.setTextColor(ctx.primaryInk)
            dial.setInk(ctx.primaryInk)
        }
        dial.setLevels(if (needle) levels() else null, minVal, maxVal)

        val eid = config.entity
        if (eid != null) {
            isClickable = true
            bindHaActions(ctx, raw, eid, defaultTap = "more-info", defaultHold = "none")
            holds = isLongClickable
            // hui-gauge-card: hui-warning instead of the gauge while the entity doesn't exist.
            observe(eid) { s -> if (!showEntityNotFound(eid, s)) render(s) }
        }
    }

    /**
     * The card's exact height ([ExactHeight], #3467): [gaugeExactHeightPx] in the cell's exact width, or in its whole one
     * when the gauge is at its widest either way. With a warning in the gauge's place, the warning's; NaN with a padding of card_mod's.
     */
    override val exactHeightPx: Float
        get() {
            val border = 2 * drawnBorderPx
            warning?.let { return it.exactHeightPx }
            if (paddingTop + paddingBottom != border) return Float.NaN
            val nameCss = if (nameView.text.isEmpty()) 0f else nameLine
            val width = ExactOrigin.exactWidthOf(this)
                ?: (measuredWidth - 1f).takeIf { it - border >= (GAUGE_MAX_WIDTH + 2 * GAUGE_PADDING) * ctx.dp } ?: return Float.NaN
            return gaugeExactHeightPx(width, border, nameCss, ctx.dp)
        }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // A fixed grid height: the gauge also fits the height the name leaves (`100cqh * 100 / 55`).
        dial.maxHeightPx = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            val nameH = (nameView.layoutParams as? LinearLayout.LayoutParams)?.height ?: ctx.px(nameLine)
            (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom - ctx.px(12f) * 2 - nameH).coerceAtLeast(0)
        } else {
            Int.MAX_VALUE
        }
        // The warning covers the card's border too (its margins undo the card's padding): hui-error-card has none.
        (warning?.layoutParams as? MarginLayoutParams)?.let { lp ->
            if (lp.leftMargin != -paddingLeft || lp.topMargin != -paddingTop || lp.rightMargin != -paddingRight || lp.bottomMargin != -paddingBottom) {
                lp.setMargins(-paddingLeft, -paddingTop, -paddingRight, -paddingBottom)
            }
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * `ha-card.fixed-height`: in a section, with `rows` a number. The name is at the card's end then, and the gauge in the middle
     * of what's left over it, where any other gauge is centered together with its name.
     */
    private val fixedHeight = ctx.cardLayout == "grid" && raw.optJSONObject("grid_options")?.opt("rows") is Number

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        if (!fixedHeight) return
        val nameTop = col.height - col.paddingBottom - nameView.height
        nameView.offsetTopAndBottom(nameTop - nameView.top)
        dial.offsetTopAndBottom(col.paddingTop + Math.round((nameTop - col.paddingTop - dial.height) / 2f) - dial.top)
    }

    /**
     * HA's `hui-warning` in place of the gauge, titled [title] for an administrator (the icon alone for anyone
     * else), or the gauge again for null. The card shrinks to it, and it takes no action.
     */
    private fun showWarning(title: String?) {
        if (title == warningTitle) return
        warningTitle = title
        warning?.let { removeView(it) }
        warning = null
        col.visibility = if (title == null) VISIBLE else GONE
        isClickable = title == null && config.entity != null
        isLongClickable = isClickable && holds
        if (title == null) return
        val w = errorCardContent(ctx, HaErrorSeverity.WARNING, title, over = ctx.theme.cardBackgroundColor)
        addView(w, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(-paddingLeft, -paddingTop, -paddingRight, -paddingBottom) })
        warning = w
    }

    private fun render(s: EntityState?) {
        nameView.text = (config.name(s) ?: s?.displayName ?: config.entity)?.orNoLine()
        // `p.title` with an empty name (`name: ""`, `" "`) has no line box: 0 px, and the gauge takes the room.
        (nameView.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            val h = if (nameView.text.isEmpty()) 0 else ctx.px(nameLine)
            if (lp.height != h) { lp.height = h; nameView.requestLayout() }
        }
        val attribute = raw.text("attribute")
        val eid = config.entity.orEmpty()
        val rawValue = if (attribute != null) s?.attributes?.get(attribute) else s?.state
        // HA's isNaN(value): a missing attribute is undefined, so NaN too.
        val value = when {
            s == null -> null
            attribute != null && !s.attributes.containsKey(attribute) -> null
            else -> jsNumberOf(rawValue)
        }
        // hui-gauge-card's warnings, in its order.
        showWarning(when {
            s == null -> HaText.ui("ui.card.common.entity_not_found")
            s.state == "unavailable" -> HaText.ui("ui.panel.lovelace.warning.entity_unavailable", "entity" to eid)
            value != null -> null
            attribute != null -> HaText.ui("ui.panel.lovelace.warning.attribute_not_numeric", "entity" to eid, "attribute" to attribute)
            else -> HaText.ui("ui.panel.lovelace.warning.entity_non_numeric", "entity" to eid)
        })
        if (s == null || value == null || warningTitle != null) return
        val customUnit = raw.text("unit")
        // HA's parts: formatEntityAttributeValueToParts for an `attribute` (its domain's formatter and unit, a light's
        // brightness in percent), else formatEntityStateToParts; a null attribute is "Unknown".
        val parts: Pair<String, String> = when {
            attribute == null -> EntityCardView.stateValue(s) to "" // the bare number, for a custom unit
            rawValue == null -> HaText.ui("state.default.unknown") to ""
            else -> HaStateDisplay.attributeValueParts(s, attribute, rawValue, ctx.haConfig())
        }
        val text = when {
            // A custom unit can't keep a locale's position: the value alone (`valueFromParts`), then the unit (HA's
            // ha-gauge `label`): "%" after the language's blank (`blankBeforePercent`), anything else after a space.
            // ha-gauge's `valueText || formatNumber(value)`: an empty text shows the gauge's number ("0" for "").
            customUnit != null -> parts.first.trim().ifEmpty { HaFormat.formatNumber(value) } +
                if (customUnit == "%") HaFormat.blankBeforePercent(HaLocale.current) + "%" else " $customUnit"
            attribute != null -> parts.first.ifEmpty { HaFormat.formatNumber(value) }.let { v ->
                if (parts.second.isEmpty()) v else v + HaFormat.blankBeforeUnit(parts.second) + parts.second
            }
            // formattedState() handles blank numeric states with display_precision; non-numeric "" falls back to "0".
            else -> s.formattedState().ifEmpty { HaFormat.formatNumber(value) }
        }
        val segmentLabel = if (needle) segmentLabel(value) else null
        dial.update(value, segmentLabel ?: text, if (needle) info else severityOf(value), segmentLabel)
    }

    /** JavaScript's `Number(v)` as `isNaN` reads it: null for NaN (a word, unknown, an object), 0 for null. */
    private fun jsNumberOf(v: Any?): Double? = when (v) {
        null -> 0.0
        is Number -> v.toDouble().takeIf { !it.isNaN() }
        is Boolean -> if (v) 1.0 else 0.0
        is String -> HaFormat.jsNumber(v)?.takeIf { !it.isNaN() }
        else -> null
    }

    /** HA's `_computeSeverity`: the segment (or old severity threshold) the value is in, else `--info-color`. */
    internal fun severityOf(v: Double): Int {
        if (segments != null) return segments.lastOrNull { v >= it.from }?.color ?: info
        if (raw.opt("severity") !is JSONObject) return raw.truthyText("color")?.let(::cssColor) ?: info
        return severityColor(severity, v) ?: info
    }

    /** HA's `_severityLevels` for the needle: the segments, the severity thresholds, or one level in `color`. */
    internal fun levels(): List<GaugeLevel> {
        val out = when {
            segments != null -> segments.map { GaugeLevel(it.from, it.color, it.label) }
            raw.optJSONObject("severity") != null -> {
                val sev = raw.optJSONObject("severity")!!
                sev.keys().asSequence().mapNotNull { k ->
                    val level = sev.optDouble(k).takeIf { !it.isNaN() } ?: return@mapNotNull null
                    GaugeLevel(level, severityColorOf(k) ?: Color.TRANSPARENT, null) // a level with no `stroke`: the one before it goes on
                }.toList()
            }
            // HA 2026.12 starts the one level at `min`; before, at 0. Its new `color` isn't claimed (native-options.json
            // leaves it out, so HA's frontend draws a gauge that sets it).
            else -> listOf(GaugeLevel(if (HaRelease.has(HaChange.GAUGE_LEVEL_FROM_MIN, ctx.haConfig())) minVal else 0.0,
                raw.truthyText("color")?.let(::cssColor) ?: info, null))
        }.sortedBy { it.level }
        // ha-gauge: a first level that doesn't start at min gets one in `--info-color` before it.
        return if (out.isNotEmpty() && out[0].level != minVal) listOf(GaugeLevel(minVal, info, null)) + out else out
    }

    private fun segmentLabel(v: Double): String? =
        levels().lastOrNull { v >= it.level }?.label?.takeIf { it.isNotEmpty() }

    private fun severityColorOf(key: String): Int? = when (key) {
        "green" -> ctx.theme.color("success-color")
        "yellow" -> ctx.theme.color("warning-color")
        "red" -> ctx.theme.color("error-color")
        else -> null
    }

    /** HA 2026.12+: `computeCssColor` (theme color names + CSS colors); before 2026.12: raw CSS color (`var()` included). */
    private fun cssColor(c: String): Int? =
        if (HaRelease.has(HaChange.GAUGE_SEGMENT_THEME_COLOR, ctx.haConfig())) HaStateColor.cssColor(ctx, c)
        else HaStateColor.rawCssColor(ctx, c)


    private fun parseSegments(arr: JSONArray?): List<Segment>? {
        if (arr == null) return null
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val from = o.optDouble("from").takeIf { !it.isNaN() } ?: return@mapNotNull null
            Segment(from, o.text("color")?.let(::cssColor) ?: info, o.text("label"))
        }.sortedBy { it.from }
    }

    private class Segment(val from: Double, val color: Int, val label: String?)

    companion object {
        /** HA's gauge severity colors (`--success-color`, `--warning-color`, `--error-color`, `--info-color`). */
        const val SEVERITY_GREEN = 0xFF43A047.toInt()
        const val SEVERITY_YELLOW = 0xFFFFA600.toInt()
        const val SEVERITY_RED = 0xFFDB4437.toInt()
        const val INFO = 0xFF039BE5.toInt()

        /**
         * Reads `severity: { green, yellow, red }` into `(threshold, color)` pairs, highest threshold first. HA sorts them
         * as the card writes them and takes the last one reached, so of two equal thresholds the later one counts. A name
         * HA has no color for (`amber`) leaves none of them: `_computeSeverity` then gives the normal color.
         */
        fun parseSeverity(raw: JSONObject?, color: (String) -> Int? = ::defaultSeverityColor): List<Pair<Double, Int>> {
            if (raw == null || raw.keys().asSequence().any { color(it) == null }) return emptyList()
            return raw.keys().asSequence().toList().asReversed()
                .mapNotNull { key ->
                    if (raw.isNull(key)) return@mapNotNull null
                    val c = color(key) ?: return@mapNotNull null
                    raw.optDouble(key).takeIf { !it.isNaN() }?.let { it to c }
                }
                .sortedByDescending { it.first }
        }

        private fun defaultSeverityColor(key: String): Int? = when (key) {
            "green" -> SEVERITY_GREEN
            "yellow" -> SEVERITY_YELLOW
            "red" -> SEVERITY_RED
            else -> null
        }

        /** HA's rule: the color of the highest threshold at or below [value], or null below every threshold. */
        fun severityColor(thresholds: List<Pair<Double, Int>>, value: Double): Int? =
            thresholds.firstOrNull { value >= it.first }?.second
    }
}

/** `ha-gauge { max-width: 250px }` and the card's `padding: var(--ha-space-3)`, CSS px. */
private const val GAUGE_MAX_WIDTH = 250f
private const val GAUGE_PADDING = 12f

/**
 * A gauge card's height as GeckoView lays it out, device px, [widthPx] wide with [borderPx] of border top and bottom:
 * the 100 x 55 SVG in whole app units (1/60 CSS px), and under its baseline half the leading and the descent of the
 * page's 14 px Roboto on a 1.6 line, its ascent and descent rounded to whole device px. That is 9.8 px at 1.5x, so
 * 296.05 px for a gauge 250 CSS px wide with its [nameCss] line, and 192.65 in a 150 px cell.
 */
internal fun gaugeExactHeightPx(widthPx: Float, borderPx: Int, nameCss: Float, dp: Float): Float {
    val gauge = minOf((widthPx - borderPx) / dp - 2 * GAUGE_PADDING, GAUGE_MAX_WIDTH).coerceAtLeast(0f)
    return gaugeLineHeightPx(gauge, dp) + (2 * GAUGE_PADDING + nameCss) * dp + borderPx
}

internal fun gaugeLineHeightPx(availableCss: Float, dp: Float): Float {
    val gauge = minOf(availableCss, GAUGE_MAX_WIDTH)
    val svg = kotlin.math.floor(gauge * 0.55 * 60 + 1e-3) / 60
    // GeckoView rounds FreeType's ascent and descent outward (ceil - 1/64, matching CssLineBoxSpan.normalLine):
    // at 1.5x (20, 6) gives the same 9.8 px as round (19, 5), while at 1x (13, 4) gives 6.7 px instead of 6.2 (#4908).
    val ascent = kotlin.math.ceil(ROBOTO_ASCENT * 14 * dp - 1f / 64f).toInt()
    val descent = kotlin.math.ceil(ROBOTO_DESCENT * 14 * dp - 1f / 64f).toInt()
    val underSvg = (1.6f * 14 * dp - ascent - descent) / 2 + descent
    return (svg * dp).toFloat() + underSvg
}

/** Roboto's `hhea` ascender and descender, em. */
private const val ROBOTO_ASCENT = 1900f / 2048
private const val ROBOTO_DESCENT = 500f / 2048

/** One of `ha-gauge`'s levels: from [level] to the end of the arc, in [color]; [label] replaces the value there. */
internal class GaugeLevel(val level: Double, val color: Int, val label: String?)

/**
 * `ha-gauge`: the 100 x 55 SVG box (radius 40, stroke 12, centered at 50, 50), as wide as the card allows up to 250
 * px, plus the 6.4 px the inline SVG's line box adds under it; the value text fitted over it.
 */
internal class GaugeCanvasView(
    context: Context,
    private var track: Int,
    textColor: Int,
    needleStroke: Int,
) : View(context) {
    internal var needleStroke: Int = needleStroke
        private set
    private val dp = resources.displayMetrics.density
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val needleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = textColor }
    private val needleLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = needleStroke
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, 16f)
        textAlign = Paint.Align.CENTER
    }
    fun setInk(color: Int) {
        if (textPaint.color == color) return
        textPaint.color = color
        needleFill.color = color
        invalidate()
    }

    /** Updates track, text/needle fill, and needle stroke colors in place when CSS variables change. */
    fun setChrome(track: Int, ink: Int, needleStroke: Int) {
        if (this.track == track && textPaint.color == ink && this.needleStroke == needleStroke) return
        this.track = track
        this.needleStroke = needleStroke
        textPaint.color = ink
        needleFill.color = ink
        needleLine.color = needleStroke
        invalidate()
    }

    /** Updates the active value arc color without restarting the sweep animation. */
    fun setArcColor(arcColor: Int) {
        if (color == arcColor) return
        color = arcColor
        invalidate()
    }

    // ha-gauge fits the SVG text's getBBox at 16 CSS px. Gecko rounds the font ascender and descender
    // out to device pixels before fitting the box to the dial.
    private val valueSize = 16f * 60 / GeckoSnap.perPx(dp)
    private val valueDescent = kotlin.math.ceil(ROBOTO_DESCENT * valueSize)
    private val valueHeight = kotlin.math.ceil(ROBOTO_ASCENT * valueSize) + valueDescent
    private val oval = RectF()

    /**
     * The needle: "M -34,-3 L -40,-1 A 1,1 0 0 0 -40,1 L -34,3 A 2,2 0 0 0 -34,-3 Z" (that last radius too small for its
     * chord, so SVG draws it at 3), in the gauge's own units: one path, turned and scaled as it's drawn.
     */
    private val needlePath = Path().apply {
        moveTo(-34f, -3f)
        lineTo(-40f, -1f)
        arcTo(RectF(-41f, -1f, -39f, 1f), 270f, -180f)
        lineTo(-34f, 3f)
        arcTo(RectF(-37f, -3f, -31f, 3f), 90f, -180f)
        close()
    }

    /** The value text's width at 16 px ([measuredText]): measured as the text changes, not each frame of the sweep. */
    private var measuredText: String? = null
    private var measured16 = 0f
    private var levels: List<GaugeLevel>? = null
    private var min = 0.0
    private var max = 100.0
    private var value = 0.0
    private var color = 0
    private var angle = 0f
    private var targetAngle = -1f
    private var animator: ValueAnimator? = null
    private var text = "–"

    /** The fixed height a grid row leaves the gauge, or none. */
    var maxHeightPx = Int.MAX_VALUE
        set(v) { if (field != v) { field = v; requestLayout() } }

    fun setLevels(levels: List<GaugeLevel>?, min: Double, max: Double) {
        this.levels = levels
        this.min = min
        this.max = max
        invalidate()
    }

    /** The value, its text, the arc's color, and the level label shown instead of the value (if any). */
    fun update(v: Double, label: String, arcColor: Int, segmentLabel: String?) {
        text = label
        // The value as HA's page has it as text: for TalkBack and the parity harness.
        if (contentDescription?.toString() != label) contentDescription = label
        value = v
        color = arcColor
        val to = angleOf(v)
        if (to == targetAngle) {
            invalidate()
            return
        }
        targetAngle = to
        animator?.cancel()
        val from = angle
        // `transition: stroke-dashoffset 1s ease` (the needle: `all 1s ease`).
        animator = HaMotion.run(this, SWEEP_MS) { t ->
            angle = HaMotion.lerp(from, to, t)
            invalidate()
        }
        invalidate()
    }

    /** `getAngle`: the value's place on the half ring, 0 to 180 degrees from the left. */
    private fun angleOf(v: Double): Float {
        if (max <= min) return 0f
        return (((v.coerceIn(min, max) - min) / (max - min)) * 180.0).toFloat()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        if (targetAngle >= 0f) angle = targetAngle
        super.onDetachedFromWindow()
    }

    private fun gaugeWidth(available: Int): Float {
        var w = minOf(available.toFloat(), MAX_WIDTH * dp)
        if (maxHeightPx != Int.MAX_VALUE) w = minOf(w, maxHeightPx * 100f / 55f)
        return w.coerceAtLeast(0f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val gw = gaugeWidth(w)
        setMeasuredDimension(w, (gw * 0.55f + LINE_GAP * dp).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        val gw = gaugeWidth(width)
        if (gw <= 0f) return
        val u = gw / 100f
        val left = (width - gw) / 2f
        val cx = left + 50f * u
        val cy = 50f * u
        val r = 40f * u
        oval.set(cx - r, cy - r, cx + r, cy + r)
        arcPaint.strokeWidth = 12f * u
        arcPaint.color = track
        canvas.drawArc(oval, 180f, 180f, false, arcPaint)
        val lv = levels
        if (lv == null) {
            arcPaint.color = color
            if (angle > 0f) canvas.drawArc(oval, 180f, angle, false, arcPaint)
        } else {
            // Each level from its start to the end of the ring, the later ones over the earlier; the last one again
            // over its final half degree, as ha-gauge does.
            for ((i, level) in lv.withIndex()) {
                val start = angleOf(level.level)
                arcPaint.color = level.color
                canvas.drawArc(oval, 180f + start, 180f - start, false, arcPaint)
                if (i == lv.size - 1) canvas.drawArc(oval, 180f + 179.5f, 0.5f, false, arcPaint)
            }
            // The needle ([needlePath]), turned by the value's angle.
            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(u, u)
            canvas.rotate(angle)
            canvas.drawPath(needlePath, needleFill)
            needleLine.strokeWidth = 1f
            canvas.drawPath(needlePath, needleLine)
            canvas.restore()
        }
        // The value: HA measures it at 16 px (getBBox, no space around it) and scales that box to 40% of the gauge's
        // height or, if that's less, to half its width: the box starts at `left: 50%` before its transform, so what's
        // right of the middle is all it's given, under its own `max-width: 55%`. Its bottom is at 90%.
        val h = height.toFloat()
        if (text.isBlank()) return
        if (text != measuredText) {
            // Preserve fractional advances before fitting a long amount to the available width.
            textPaint.textSize = EM
            measured16 = textPaint.measureText(text) * valueSize / EM
            measuredText = text
        }
        val w16 = measured16
        if (w16 <= 0f) return
        val byWidth = 0.5f * gw / w16
        val k1 = minOf(byWidth, 0.4f * h / valueHeight)
        // ha-gauge starts with `_segment_label = ""` (ha-gauge.ts:47). With `levels` set, `_getSegmentLabel()`
        // returns `undefined` (or a segment label) when a level matches, so `updated()` runs `_rescaleSvg()` a
        // second time while the first `viewBox` (scale k1) is already applied.
        val rescaledTwice = levels?.lastOrNull { value >= it.level }?.let { it.label != "" } == true
        val scale: Float
        val descent: Float
        if (rescaledTwice && k1 > 0f) {
            val s1 = valueSize * k1
            val d1 = kotlin.math.ceil(ROBOTO_DESCENT * s1)
            val h1 = kotlin.math.ceil(ROBOTO_ASCENT * s1) + d1
            val k2 = minOf(byWidth, k1 * (0.4f * h / h1))
            scale = k2
            descent = d1 * (k2 / k1)
        } else {
            scale = k1
            descent = valueDescent * k1
        }
        textPaint.textSize = valueSize * scale
        canvas.drawText(text, width / 2f, 0.9f * h - descent, textPaint)
    }

    private companion object {
        const val EM = 2048f
        const val SWEEP_MS = 1_000L
        const val MAX_WIDTH = 250f
        /** The inline SVG's line box: ha-gauge is 143.9 px tall for a 137.5 px SVG. */
        const val LINE_GAP = 6.4f
    }
}

internal object GaugeCardSpec : CardSpec(
    type = "gauge",
    build = { GaugeCardView(ctx, card) },
    masonry = MasonrySize.Static { 4 },
    // hui-gauge-card's getGridOptions, from HA 2026.11 on. A 2026.10 has none and squeezes the gauge into one row; Vitro
    // doesn't (docs/vitro-differences.md).
    gridMinimums = { HaGridSize(null, 2) },
    fullHeight = true,
    configError = { entityCard() },
)
