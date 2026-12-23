/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaDuration
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.applyElegantRuns
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.haWarningColor
import dev.glassworks.engine.vitro.ui.needsElegantFace
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import org.json.JSONObject
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A picture-elements `state-badge` (frontend 20261125.5, #3331): `hui-state-badge-element` renders
 * `ha-state-label-badge show-name`, which is an `ha-label-badge` with the entity's name under it. The CSS sizes are
 * those of the card's 14 px font.
 *
 * - **The badge** (`.label-badge`, font 1.5em = 21 px): a 2.5em (52.5 px) circle in a 0.1em (2.1 px) ring of
 *   `--ha-label-badge-color`, filled with `--label-badge-background-color` (or the entity's picture, covering it).
 *   The ring is `--label-badge-red`, or `--label-badge-blue` for a binary sensor.
 * - **Inside it**, on a 52.5 px line (its `.value`, 90 %: 18.9 px, in `--label-badge-text-color`):
 *   - the entity's picture; else
 *   - its state icon (24 px, `vertical-align: middle`) for alarm panels, binary sensors, device trackers, people,
 *     scenes, the sun, timers and the moon sensor; else
 *   - its value: the state's value part, or "—" while unavailable or unknown. A value longer than 4 characters is
 *     `--ha-font-size-xs` (10 px).
 * - **The label**: a pill 1em (10.5 px) under the badge, `font-size: .5em`, medium, upper case unless the entity has
 *   a unit. Its text is:
 *   - the state's unit;
 *   - `state_badge.*`'s short words for unavailable, unknown, an alarm panel's states and home or away;
 *   - a zone's name;
 *   - a timer's time left.
 * - **The name**: under the badge, 1em (12.6 px) down, `.9em` (12.6 px), 5em (63 px) wide, lines wrapping, centred.
 *   It's the config's `name` (`null`: none), else HA's default entity name.
 *
 * While the entity doesn't exist HA draws `hui-warning-element`: a 24 px `mdi:alert-outline` in `--warning-color`.
 */
@SuppressLint("ViewConstructor")
internal class PictureStateBadge(private val ctx: VitroCardContext, private val raw: JSONObject) : View(ctx.context), DrawnTextSource {
    private val dp = ctx.dp
    private var state: EntityState? = null
    private var missing = false
    private var value: String? = null
    private var icon: String? = null
    private var label: String? = null
    private var upper = true
    private var pictureUrl: String? = null
    private var picture: Bitmap? = null
    private var titleLayout: StaticLayout? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val valuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, VALUE_FONT)
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, LABEL_FONT)
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TITLE_FONT * dp
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, TITLE_FONT)
        isElegantTextHeight = false
        color = ctx.theme.primaryTextColor
    }
    private val clip = Path()

    /** A timer's time left, once a second while it runs (`_startInterval`). */
    private val tick = Runnable { state?.let { bind(it, missing) } }

    /**
     * The direction its texts run in: `ha-label-badge.has-unit_of_measurement { direction: ltr }`, else the page's (a
     * right-to-left page's badge reads right to left).
     */
    internal val rtl: Boolean get() = upper && pageRtl(this)

    /** [text] as a paragraph of [rtl]'s direction: a leading mark sets it for the canvas's first-strong rule. */
    private fun directed(text: String): String = (if (rtl) "\u200F" else "\u200E") + text

    /** What it shows, for tests: the value, the icon, the label (as drawn: upper case unless a unit) and the name. */
    internal val shown: List<String?>
        get() = listOf(value, icon, label?.let { if (upper) it.uppercase(Locale.ROOT) else it }, state?.let { title(it) })

    /** The name's lines as drawn, for tests. */
    internal val nameLines: List<String>
        get() = title()?.let { t -> (0 until t.lineCount).map { t.text.subSequence(t.getLineStart(it), t.getLineEnd(it)).toString().trim() } }.orEmpty()

    /** The name's layout as drawn, for tests: where each character lands. */
    internal val nameLayout: Layout? get() = title()

    /** Every paint this badge draws text with, for tests. */
    internal val textPaints: List<TextPaint> get() = listOf(titlePaint, valuePaint, labelPaint)

    /** Bottom of the drawn badge including a label pill hanging below [height] when the badge has no name (#3331). */
    internal val visualBottomPx: Float
        get() = if (!missing && label != null) maxOf(height.toFloat(), (RING + INNER + LABEL_FONT) * dp) else height.toFloat()

    /**
     * What the badge draws as text, where [onDraw] draws it, for the parity dump: the name's lines, cut where CSS cuts
     * them ("Temperat…"). The value and the label are read by their ink (#3414's device run: HA's cut name had nothing
     * to match while the badge drew its name on its canvas, out of the dump's reach).
     */
    override fun drawnTexts(): List<EntityRowView.DrawnText> {
        val t = title() ?: return emptyList()
        val left = ((width - t.width) / 2f).roundToInt()
        val top = (OUTER * dp + TITLE_GAP * dp + titleLine()[1] - t.getLineBaseline(0)).roundToInt()
        return listOf(EntityRowView.DrawnText(t.text, t, left, top, t.paint, t.width, height - top))
    }

    /** Shows [s] (null: not known yet), or HA's warning while the entity is [gone]. */
    fun bind(s: EntityState?, gone: Boolean) {
        removeCallbacks(tick)
        state = s
        missing = gone
        if (s != null && !gone) compute(s)
        titleLayout = null
        if (s?.domain == "timer" && s.state == "active" && !gone) postDelayed(tick, 1_000L)
        requestLayout()
        invalidate()
    }

    private fun compute(s: EntityState) {
        val domain = s.domain
        val platform = HaDisplay.registry[s.entityId]?.platform
        val noValue = domain in ICON_DOMAINS || (domain == "sensor" && platform == "moon")
        val showIcon = s.state != "unavailable" && noValue
        val image = (s.attributes["entity_picture_local"] ?: s.attributes["entity_picture"])?.toString()?.takeIf { it.isNotEmpty() }
        icon = if (image == null && showIcon) MdiIcons.resolveIconName(null, s) else null
        value = when {
            image != null || showIcon || noValue -> null
            s.state == "unavailable" || s.state == "unknown" -> "—"
            else -> parts(s).first
        }
        label = labelOf(s, domain)
        // `has-unit_of_measurement`: the label keeps its case.
        upper = !s.attributes.containsKey("unit_of_measurement")
        if (image != pictureUrl) {
            pictureUrl = image
            picture = null
            if (image != null) ctx.loadImage(image, this) { bmp -> if (pictureUrl == image) { picture = bmp; invalidate() } }
        }
    }

    /** `_computeLabel`. */
    private fun labelOf(s: EntityState, domain: String): String? = when {
        s.state == "unavailable" -> HaText.ui("state_badge.default.unavailable")
        s.state == "unknown" -> HaText.ui("state_badge.default.unknown")
        domain == "alarm_control_panel" -> alarmLabel(s.state)
        (domain == "person" || domain == "device_tracker") && s.state == "home" -> HaText.ui("state_badge.person.home")
        (domain == "person" || domain == "device_tracker") && s.state == "not_home" -> HaText.ui("state_badge.person.not_home")
        domain == "person" || domain == "device_tracker" -> s.state
        domain == "timer" -> HaStateDisplay.secondsToDuration(HaStateDisplay.timerRemaining(s, ctx.now()) ?: 0.0)
        else -> parts(s).second
    }?.takeIf { it.isNotEmpty() }

    /** `state_badge.alarm_control_panel.*` for the states HA has short words for; another state is its unit part (none). */
    private fun alarmLabel(state: String): String? = when (state) {
        "armed_home", "armed_away", "armed_night", "armed_vacation", "armed_custom_bypass" -> HaText.ui("state_badge.alarm_control_panel.armed")
        "disarmed" -> HaText.ui("state_badge.alarm_control_panel.disarmed")
        "pending" -> HaText.ui("state_badge.alarm_control_panel.pending")
        "arming" -> HaText.ui("state_badge.alarm_control_panel.arming")
        "disarming" -> HaText.ui("state_badge.alarm_control_panel.disarming")
        "triggered" -> HaText.ui("state_badge.alarm_control_panel.triggered")
        else -> null
    }

    /**
     * `formatEntityStateToParts` as (`valueFromParts`, `unitFromParts`). On HA's numeric path (a unit, a state class, a
     * number domain or a numeric sensor class) it's the number as HA formats it, or the state as it is when it isn't
     * one ("standby" with a unit of W: "standby" and "W"), and its unit. A duration is its formatted time alone, and
     * money is its amount and currency symbol, apart (`style: currency`). Off that path it's the state, no unit.
     */
    private fun parts(s: EntityState): Pair<String, String?> {
        if (!s.numericDisplay) return s.plainState() to null
        if (s.deviceClass == "duration") s.unit?.let { u -> HaDuration.format(s.state, u, HaDisplay.displayPrecision(s.entityId)) }?.let { return it to null }
        if (s.deviceClass == "monetary") money(s)?.let { return it }
        return EntityCardView.stateValue(s) to s.unit
    }

    /**
     * A monetary state's amount and currency symbol as HA's `formatNumberToParts` gives them (`style: currency`, at least
     * 2 decimals, at most 2 whatever the locale's own currency has, the display precision when it has one), in the user's
     * number format (`numberFormatToLocale`): "12.50" and "$" for 12.5 USD, "12,50" and "$" with `decimal_comma`. The
     * value is every part but the currency, trimmed (`valueFromParts`); Infinity has no value part (MONETARY_TYPE_MAP
     * drops "infinity"). Intl takes the code in any case ("usd"). A state that isn't a number is one literal part: the
     * state, no unit ("n/a"). Null when the unit isn't a currency code, where HA's Intl throws and it falls back to the
     * plain number and unit.
     */
    private fun money(s: EntityState): Pair<String, String?>? {
        val locale = HaLocale.current
        val number = HaFormat.jsNumber(s.state) ?: return s.state to null
        return runCatching {
            // `none`: en-US without grouping.
            val none = locale.numberFormat == "none"
            val tag = if (none) "en-US" else HaFormat.numberLocale(locale) ?: HaFormat.systemTag()
            val format = java.text.NumberFormat.getCurrencyInstance(Locale.forLanguageTag(tag))
            format.currency = java.util.Currency.getInstance(s.unit?.uppercase(Locale.ROOT))
            if (none) format.isGroupingUsed = false
            // Intl rounds half away from zero.
            format.roundingMode = java.math.RoundingMode.HALF_UP
            val precision = HaDisplay.displayPrecision(s.entityId)
            format.minimumFractionDigits = precision ?: 2
            format.maximumFractionDigits = precision ?: 2
            val amount: Any = HaFormat.jsTrim(s.state).toBigDecimalOrNull() ?: number
            val parts = format.formatToCharacterIterator(amount)
            val value = StringBuilder()
            val symbol = StringBuilder()
            var c = parts.first()
            while (c != java.text.CharacterIterator.DONE) {
                if (java.text.NumberFormat.Field.CURRENCY in parts.attributes.keys) symbol.append(c) else value.append(c)
                c = parts.next()
            }
            val infinity = (format as? java.text.DecimalFormat)?.decimalFormatSymbols?.infinity
            val shown = if (number.isInfinite() && infinity != null) value.toString().replace(infinity, "") else value.toString()
            HaFormat.jsTrim(shown) to symbol.toString()
        }.getOrNull()
    }

    /**
     * The name under the badge: `name` (`null`: none), else `hass.formatEntityName(stateObj)`: the registry's name links
     * (`next_name_part`: the device only when the entity is linked to it or has no name of its own), else the state's
     * name. That's [EntityState.displayName], which TalkBack reads too.
     */
    private fun title(s: EntityState): String {
        if (raw.has("name")) return raw.text("name").orEmpty()
        return s.displayName
    }

    /** The name's `line-height: normal` as GeckoView lays it out: its height and its baseline's distance from its top. */
    private fun titleLine(): FloatArray {
        val m = titlePaint.fontMetrics
        return CssLineBoxSpan.normalLine(-m.ascent, m.descent, titlePaint.textSize, titlePaint.typeface)
    }

    private fun title(): StaticLayout? {
        val s = state ?: return null
        if (missing) return null
        titleLayout?.let { return it }
        val cssWidth = TITLE_WIDTH * dp
        val w = kotlin.math.ceil(cssWidth).toInt()
        val text = cssLines(title(s).takeIf { it.isNotEmpty() } ?: return null, cssWidth)
        // Shaped and ordered as one paragraph in the badge's direction (mixed scripts keep their order, #3414 review),
        // each line the normal line box's height: the font's own height plus the rest as spacing.
        titlePaint.textAlign = Paint.Align.LEFT
        val m = titlePaint.fontMetricsInt
        val extra = titleLine()[0] - (m.descent - m.ascent)
        val shaped: CharSequence = if (text.needsElegantFace()) SpannableString(text).apply { applyElegantRuns() } else text
        return StaticLayout.Builder.obtain(shaped, 0, shaped.length, titlePaint, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setLineSpacing(extra, 1f)
            .setTextDirection(if (rtl) android.text.TextDirectionHeuristics.RTL else android.text.TextDirectionHeuristics.LTR)
            .build().also { titleLayout = it }
    }

    /**
     * [text] broken as CSS breaks it at `.title`'s width: only where a line may break (between words, never inside one,
     * `overflow-wrap: normal`), each line as full as it fits. A word wider than the line stays whole on its own line,
     * which `overflow: hidden; text-overflow: ellipsis` cuts ("Temperat…" at 12.6 px in 63 px). The lines are joined
     * with newlines, so the layout breaks them nowhere else.
     */
    private fun cssLines(text: String, width: Float): String {
        val paint = if (text.needsElegantFace()) TextPaint(titlePaint).apply { isElegantTextHeight = true } else titlePaint
        val breaks = java.text.BreakIterator.getLineInstance(Locale.forLanguageTag(HaLocale.current.language))
        breaks.setText(text)
        val lines = ArrayList<String>()
        var line = ""
        var start = breaks.first()
        var end = breaks.next()
        while (end != java.text.BreakIterator.DONE) {
            val piece = text.substring(start, end)
            val next = line + piece
            if (line.isEmpty() || paint.measureText(next.trimEnd()) <= width) {
                line = next
            } else {
                lines += line.trimEnd()
                line = piece
            }
            start = end
            end = breaks.next()
        }
        if (line.isNotEmpty()) lines += line.trimEnd()
        return lines.joinToString("\n") { l ->
            if (paint.measureText(l) <= width) l else TextUtils.ellipsize(l, paint, width, TextUtils.TruncateAt.END).toString()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (missing) {
            val side = (WARNING * dp).toInt()
            return setMeasuredDimension(side, side)
        }
        val t = title()
        val w = if (t != null) maxOf(OUTER, TITLE_WIDTH) else OUTER
        val h = OUTER * dp + (if (t != null) TITLE_GAP * dp + t.lineCount * titleLine()[0] else 0f)
        setMeasuredDimension(kotlin.math.ceil(w * dp).toInt(), kotlin.math.ceil(h).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (missing) {
            drawIcon(canvas, "mdi:alert-outline", width / 2f, height / 2f, haWarningColor(ctx))
            return
        }
        val s = state ?: return
        val cx = width / 2f
        val outer = OUTER * dp
        val inner = INNER * dp
        val cy = outer / 2f
        val ring = if (s.domain == "binary_sensor") ctx.theme.color("label-badge-blue") else ctx.theme.color("label-badge-red")
        val text = ctx.theme.color("label-badge-text-color")
        // The ring, then the badge's fill (or its picture, covering it) inside it.
        fill.color = ring
        canvas.drawCircle(cx, cy, outer / 2f, fill)
        fill.color = ctx.theme.color("label-badge-background-color")
        canvas.drawCircle(cx, cy, inner / 2f, fill)
        picture?.let { bmp ->
            canvas.save()
            clip.reset()
            clip.addCircle(cx, cy, inner / 2f, Path.Direction.CW)
            canvas.clipPath(clip)
            val scale = maxOf(inner / bmp.width, inner / bmp.height)
            val bw = bmp.width * scale
            val bh = bmp.height * scale
            canvas.drawBitmap(bmp, null, RectF(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f), fill)
            canvas.restore()
        }
        // `.value`'s 52.5 px line at 18.9 px: its baseline from the half-leading, where the icon centres on the x-height.
        val baseline = (RING + (INNER - (ASCENT + DESCENT) * VALUE_FONT) / 2f + ASCENT * VALUE_FONT) * dp
        icon?.let { drawIcon(canvas, it, cx, baseline - XHEIGHT * VALUE_FONT / 2f * dp, text) }
        value?.let { v ->
            val size = if (v.length > 4) BIG_VALUE_FONT else VALUE_FONT
            valuePaint.textSize = size * dp
            valuePaint.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, size)
            valuePaint.color = text
            canvas.drawText(directed(TextUtils.ellipsize(v, valuePaint, inner, TextUtils.TruncateAt.END).toString()), cx, baseline, valuePaint)
        }
        label?.let { drawLabel(canvas, it, cx, ring) }
        // The name's lines where StaticLayout breaks them, each on its own normal line box, centred.
        // The name's layout, its first baseline moved from the font's ascent to the normal line box's (its spacing falls
        // under each line, where CSS splits it around the text).
        title()?.let { t ->
            val above = titleLine()[1]
            canvas.save()
            canvas.translate((width - t.width) / 2f, outer + TITLE_GAP * dp + above - t.getLineBaseline(0))
            t.draw(canvas)
            canvas.restore()
        }
    }

    /** `.label span`: an inline-block pill whose bottom is the label's, 1em (10.5 px) under the badge's inside. */
    private fun drawLabel(canvas: Canvas, raw: String, cx: Float, color: Int) {
        val big = raw.length > 5
        val size = if (big) LABEL_FONT * 0.9f else LABEL_FONT
        // `padding: 9% 16% 8%` (`.big`: `10% 12% 7%`) of the label's 56.7 px width.
        val top = OUTER * (if (big) 0.10f else 0.09f)
        val side = OUTER * (if (big) 0.12f else 0.16f)
        val bottom = OUTER * (if (big) 0.07f else 0.08f)
        labelPaint.textSize = size * dp
        labelPaint.cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, size)
        val words = if (upper) raw.uppercase(Locale.ROOT) else raw
        val shown = TextUtils.ellipsize(words, labelPaint, (OUTER - 2 * side) * dp, TextUtils.TruncateAt.END).toString()
        val w = min(labelPaint.measureText(shown) + 2 * side * dp, OUTER * dp)
        val h = (LABEL_FONT + top + bottom) * dp
        val bottomY = (RING + INNER + LABEL_FONT) * dp
        val box = RectF(cx - w / 2f, bottomY - h, cx + w / 2f, bottomY)
        fill.color = color
        val radius = min(RADIUS * dp, h / 2f)
        canvas.drawRoundRect(box, radius, radius, fill)
        // Its line is 1em of the label's 10.5 px: the text's baseline from its own half-leading.
        val textBaseline = box.top + (top + (LABEL_FONT - (ASCENT + DESCENT) * size) / 2f + ASCENT * size) * dp
        canvas.drawText(directed(shown), cx, textBaseline, labelPaint)
    }

    private fun drawIcon(canvas: Canvas, name: String, cx: Float, cy: Float, color: Int) {
        val side = ICON * dp
        fill.color = color
        canvas.drawPath(MdiIcons.placed(MdiIcons.pathFor(name), side / 24f, cx - side / 2f, cy - side / 2f), fill)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        state?.let { bind(it, missing) }
    }

    private companion object {
        /** HA's own state badges show an icon for these domains, never a value. */
        val ICON_DOMAINS = setOf("alarm_control_panel", "binary_sensor", "device_tracker", "person", "scene", "sun", "timer")

        // CSS px at the card's 14 px font.
        const val INNER = 52.5f
        const val RING = 2.1f
        const val OUTER = INNER + 2 * RING
        const val VALUE_FONT = 18.9f
        const val BIG_VALUE_FONT = 10f
        const val LABEL_FONT = 10.5f
        const val RADIUS = 12f
        const val TITLE_FONT = 12.6f
        const val TITLE_WIDTH = 63f
        const val TITLE_GAP = 12.6f
        const val ICON = 24f
        const val WARNING = 24f

        // Roboto's metrics (hhea 1900 / 500 of 2048, x-height 1082), as GeckoView lays its lines out with them.
        const val ASCENT = 0.92773438f
        const val DESCENT = 0.24414062f
        const val XHEIGHT = 0.52832031f
    }
}
