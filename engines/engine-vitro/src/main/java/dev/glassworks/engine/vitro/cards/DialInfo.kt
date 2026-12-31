/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.NumberText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.primaryMetrics
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.ui.Inter

/** Resolve CSS once on build or a template answer, never on each frame of a drag. */
internal class DialColors(ctx: VitroCardContext) {
    val ink = ctx.cardInk
    val primary = ctx.primaryInk
    val secondary = ctx.secondaryInk
    val track = ctx.livePaint("disabled-color")
    val clear = ctx.livePaint("clear-background-color")
}

/** What the dial shows now, as [DialInfo] reads it: a finger or a key moves the targets before HA hears about it. */
internal interface DialReadings {
    val ink: Int
    val target: Double?
    val low: Double?
    val high: Double?
    val step: Double

    /** The end of a range the − and + move. */
    val selected: ClimateHandle

    /** The state as HA shows it big when there's no target ("Off"). */
    val stateLabel: String
    val waterHeater: Boolean
    val humidifier: Boolean
    val climateHumidity: Boolean
    val rtl: Boolean
}

/**
 * The texts in the middle of a [ThermostatDialView] (`.info` of `ha-state-control-climate-temperature`, `-water_heater-` and
 * `-humidifier-`): the label, the big number (or two, or the state) and the small line under it. [showSecondary] off leaves the
 * small line out.
 */
internal class DialInfo(
    private val ctx: VitroCardContext,
    unit: String,
    private val showSecondary: Boolean,
    private val dial: DialReadings,
) {
    private val dp = ctx.dp
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** The dial's size and its box's top in the view, unsnapped: where HA's `.info` sits. */
    private var boxSize = 0f
    private var boxTop = 0f

    /** The middle of the box across, unsnapped: what the texts center on. */
    private var infoCx = 0f

    /** [ThermostatDialView.numberTopOffset]. */
    var numberTopOffset = 0f

    /** Where the two range targets were drawn, for a press on them: empty while the dial shows none. */
    val lowRect = RectF()
    val highRect = RectF()

    /** The dial's box: [size] px, its top at [top], its middle at [cx]. */
    fun place(size: Float, top: Float, cx: Float) {
        boxSize = size
        boxTop = top
        infoCx = cx
    }

    var unit = unit
        set(value) {
            if (field == value) return
            field = value
            curMemo.reset()
            offCurMemo.reset()
            stepChanged()
        }

    /** The step changed: the numbers' decimals follow it. */
    fun stepChanged() {
        lowWhole.reset(); lowDec.reset(); highWhole.reset(); highDec.reset()
        smallTarget.reset(); smallLow.reset(); smallHigh.reset()
    }

    private fun textPaint(size: Float, weight: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = cssText(size)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, size)
    }
    /** `.info`'s `--ha-font-size-l`, and `.label`'s `--ha-font-weight-medium`, for its two small lines. */
    private val infoCss = ctx.pageCssPx(PageSize.L)
    private val infoWeight = ctx.pageWeight(PageWeight.MEDIUM)

    // The info texts: sized for the dial's size class in [sizeTexts].
    private val labelPaint = textPaint(infoCss, infoWeight).apply { textAlign = Paint.Align.CENTER }
    private val bigPaint = textPaint(57f, Inter.REGULAR)
    private val unitPaint = textPaint(57f * 0.33f, Inter.REGULAR)
    private val decPaint = textPaint(57f * 0.42f, Inter.REGULAR)
    private val curPaint = textPaint(infoCss, infoWeight)
    private val offPaint = textPaint(36f, Inter.REGULAR).apply { textAlign = Paint.Align.CENTER }
    private var sizedFor: DialSize? = null

    /**
     * A paint's texts as wide as GeckoView lays them out: `measureText` rounds up to a whole px, which put the big number
     * up to a px left of HA's (#2235). Each is measured once per size.
     */
    private inner class Widths(private val paint: Paint) {
        private val known = HashMap<String, FloatArray>()
        fun of(text: String): Float {
            known[text]?.let { (size, width) -> if (size == paint.textSize) return width }
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            val width = GeckoTextCut.advances(text, paint, au).sum() / au.toFloat()
            known[text] = floatArrayOf(paint.textSize, width)
            return width
        }

        /** How far right a line is drawn: Android puts half the letter spacing before a letter, GeckoView all of it after. */
        val start: Float get() = -paint.letterSpacing * paint.textSize / 2f
    }
    private val labelWidths = Widths(labelPaint)
    private val bigWidths = Widths(bigPaint)
    private val unitWidths = Widths(unitPaint)
    private val decWidths = Widths(decPaint)

    private fun cssText(size: Float) = size * dp

    // What onDraw reuses instead of building: formatted texts (rebuilt only when their value changes), the font
    // metrics and the glyph beside the small line.
    private val offCurMemo = NumberText()
    private val curMemo = NumberText()
    private var splitValue = Double.NaN
    private var splitStep = Double.NaN
    private var splitWhole = ""
    private var splitDec = ""
    private val shrinkOut = FloatArray(2)
    private val lowWhole = NumberText()
    private val lowDec = NumberText()
    private val highWhole = NumberText()
    private val highDec = NumberText()
    private val fmBuf = Paint.FontMetrics()
    private val metricsPaint = Paint()
    private val primaryMetricsCache = java.util.IdentityHashMap<Paint, FloatArray>(6)

    /** Cached primary-face (ascent, descent) per paint and textSize to avoid 5 Paint copies + JNI calls per onDraw. */
    private fun cachedPrimaryMetrics(p: Paint): FloatArray {
        val sz = p.textSize
        val cached = primaryMetricsCache[p]
        if (cached != null && cached[0] == sz) return cached
        p.primaryMetrics(fmBuf, metricsPaint)
        val entry = cached ?: FloatArray(3).also { primaryMetricsCache[p] = it }
        entry[0] = sz
        entry[1] = -fmBuf.ascent
        entry[2] = fmBuf.descent
        return entry
    }
    private val thermometer: Path by lazy { MdiIcons.pathFor(if (dial.humidifier) "mdi:water-percent" else "mdi:thermometer") }
    private val iconMatrix = Matrix()
    private val iconPath = Path()
    private var iconSrc: Path? = null
    private var iconSizePx = 0f
    private var iconLeftPx = Float.NaN
    private var iconTopPx = Float.NaN

    private val thermostat: Path by lazy { MdiIcons.pathFor("mdi:thermostat") }
    private val curWhole = NumberText()
    private val curDec = NumberText()
    private val smallTarget = NumberText()
    private val smallLow = NumberText()
    private val smallHigh = NumberText()
    private val unpressed = RectF()

    // The texts the dial draws, built once per value (onDraw and the description share them).
    fun offCurText(cur: Double) =
        offCurMemo.of(cur) { v -> HaFormat.formatNumberWithUnit(v, unit) }
    fun curText(cur: Double) = curMemo.of(cur) { v ->
        // HA's `_renderCurrent(current, "normal")`: the attribute as formatEntityAttributeValue formats it (plain
        // formatNumber, up to two decimals), a water heater's after "Currently".
        if (dial.humidifier) HaFormat.formatNumberWithUnit(v, unit)
        else if (dial.waterHeater) HaText.ui("ui.card.water_heater.currently") + " " + HaFormat.formatNumberWithUnit(v, unit)
        else HaFormat.formatNumberWithUnit(v, unit)
    }

    /** A target as the dial prints it, `21.5 °C` (a humidifier's `45%`). */
    fun targetText(v: Double): String {
        val (whole, dec) = shownParts(v)
        return if (dial.humidifier) "$whole$dec$unit" else "$whole$dec $unit"
    }

    /** The reading as the big number (`_renderCurrent(current, "big")`): one decimal at most, `21.5 °C` or `45.5%`. */
    fun bigCurrentText(v: Double): String =
        currentParts(v).let { (whole, dec) -> if (dial.humidifier) "$whole$dec$unit" else "$whole$dec $unit" }

    private fun currentParts(v: Double): Pair<String, String> {
        val text = HaFormat.formatNumber(v, options = HaFormat.NumberOptions(maximumFractionDigits = 1))
        val at = text.lastIndexOf(HaFormat.decimalMark())
        return if (at < 0) text to "" else text.substring(0, at) to text.substring(at)
    }

    /** One target on the small line: as the big one reads, or a humidity as it is (`_renderCurrent(target, "normal")`). */
    fun smallTargetText(v: Double): String = if (dial.humidifier) HaFormat.formatNumberWithUnit(v, unit) else targetText(v)

    /** One end of a range on the small line: no unit (`hideUnit`). */
    fun smallEndText(v: Double): String = shownParts(v).let { (whole, dec) -> whole + dec }

    /** The step the big number is formatted to: a humidifier's target is whole percents (`maximumFractionDigits: 0`). */
    private val shownStep: Double get() = if (dial.humidifier) 1.0 else dial.step

    /**
     * The big number's parts: a humidifier's target rounded to a whole percent (HA's `maximumFractionDigits: 0`), a
     * 45.5 % target reads 46 % while the control keeps 45.5; a temperature at the step's decimals ([splitTemp]).
     */
    private fun shownParts(v: Double): Pair<String, String> =
        if (dial.humidifier) HaDisplay.formatFixed(v, 0) to "" else ThermostatDialView.splitTemp(v, dial.step)

    /** HA's size class (`createStateControlCircularSliderController`), from the dial's width in CSS px. */
    private val sizeClass: DialSize get() = DialSize.of(boxSize / dp)


    /**
     * What the info's middle line holds: the target, the two ends of a range, the state (`.primary-state`), or, with
     * `show_current_as_primary`, the reading.
     */
    enum class Primary { SINGLE, RANGE, STATE, CURRENT }

    /** What the small line holds: the reading, or, with `show_current_as_primary`, the target, a range's ends or nothing. */
    enum class Small { CURRENT, TARGET, RANGE, NONE }

    /** Sets the texts' sizes for the dial's size class (`state-control-circular-slider-style`), once per class. */
    private fun sizeTexts() {
        val sc = sizeClass
        if (sizedFor == sc) return
        sizedFor = sc
        val big = when (sc) { DialSize.LG -> 57f; DialSize.MD -> 44f; else -> ctx.pageCssPx(PageSize.XXXXL) }
        val info = if (sc == DialSize.SM) ctx.pageCssPx(PageSize.M) else infoCss
        bigPaint.textSize = cssText(big)
        decPaint.textSize = cssText(big * 0.42f)
        unitPaint.textSize = cssText(big * 0.33f)
        // ha-big-number's letter-spacing, -0.25 px; the info's, 0.1 px.
        for (pp in listOf(bigPaint, decPaint, unitPaint)) pp.setCssLetterSpacing(-0.25f / (pp.textSize / dp))
        labelPaint.textSize = cssText(info)
        curPaint.textSize = cssText(info)
        labelPaint.setCssLetterSpacing(0.1f / info)
        curPaint.setCssLetterSpacing(0.1f / info)
        lowWhole.reset(); lowDec.reset(); highWhole.reset(); highDec.reset()
    }

    /** The baseline of [p]'s text in a CSS line box of [lineH] px at [top]: Blink's half-leading. */
    private fun lineBaseline(top: Float, lineH: Float, p: Paint): Float {
        val m = cachedPrimaryMetrics(p)
        return top + (lineH - (m[1] + m[2])) / 2f + m[1]
    }

    /**
     * [lineBaseline] as GeckoView puts it in a line of [lineH] px at [top]: the face's ascent and descent rounded up and
     * the leading split over them ([CssLineBoxSpan.geckoAbove]), so 16 px Roboto on its 38.4 px line is 27.7 px down,
     * where Blink's split gives 27.4 and the glyphs land a device px higher in a text drawn at whole px (the label and
     * the current temperature, #1314), and the big number's whole part and decimals: a device px high on the device run
     * with Blink's split (#2235), and its unit (a device px high in More Info's dial, #2235). The state keeps [lineBaseline].
     */
    private fun geckoLineBaseline(top: Float, lineH: Float, p: Paint): Float {
        val m = cachedPrimaryMetrics(p)
        return top + CssLineBoxSpan.geckoAbove(m[1], m[2], p.textSize, lineH)
    }

    /**
     * [geckoLineBaseline] on the device px GeckoView draws it on: the baseline in app units (60 a CSS px, so float
     * noise can't cross a half px), snapped to the nearest device px with a half going down the page. The big number's
     * whole part and decimals land on a half px at the large dial: ".0" at 300.5 device px, which Blink's split put at
     * 300.3 and a float sum at 300.49985, both a px above HA's (#2235).
     */
    private fun geckoSnappedBaseline(top: Float, lineH: Float, p: Paint): Float = geckoSnapBaseline(geckoLineBaseline(top, lineH, p), dp)

    /**
     * HA's `.info`: the label, the target (or the two ends of a range) and the current temperature, each a block, the
     * size class's gap between them, centered on the dial (`.container.md .info { margin-top: 12px }` and the slider's
     * `margin-bottom: -16px` below the large size). The label and the current-temperature line keep their
     * `min-height: 1.5em` when empty, where a line of text is `--ha-line-height-normal` (1.6) tall. The smallest dial has
     * neither line, only the big value (`.container.xs .label { display: none }`).
     *
     * A column taller than the info is shrunk first, as a flex column is: the `.label` lines (`overflow: hidden`, so
     * nothing but their `min-height: 1.5em` holds them) give up to 0.1 em each, in proportion to their heights, and
     * only what's left overflows, centered. The small dial off at w150 is 105 CSS px of column in 104.67: HA's
     * current-temperature line gave the 0.33 px and the column started at the info's top, a quarter device px below
     * where centering the overflow put it (#1314).
     */
    fun draw(
        canvas: Canvas, label: String, labelColor: Int, primary: Primary?, cur: Double?, curColor: Int,
        small: Small = Small.CURRENT, drawStatic: Boolean = true, drawDynamic: Boolean = true,
    ) {
        sizeTexts()
        if (drawDynamic) {
            lowRect.setEmpty()
            highRect.setEmpty()
        }
        val sc = sizeClass
        val size = boxSize
        val infoLine = 1.6f * labelPaint.textSize
        val emptyLine = 1.5f * labelPaint.textSize
        val numberH = numberHeight()
        val stateLine = 1.6f * offPaint.textSize
        val gap = dp * when (sc) { DialSize.LG -> 8f; DialSize.MD -> 6f; DialSize.SM -> 2f; DialSize.XS -> 8f }
        val regionTop = boxTop + if (sc == DialSize.LG) 0f else 12f * dp
        val regionBottom = boxTop + if (sc == DialSize.LG) size else size - 16f * dp
        val showLines = sc != DialSize.XS
        // A humidity of 0 % is a reading HA shows; a temperature of exactly 0 isn't (`currentTemperature &&`).
        val curShown = showLines && showSecondary && when (small) {
            Small.CURRENT -> cur != null && (cur != 0.0 || dial.humidifier)
            Small.TARGET -> dial.target != null
            Small.RANGE -> dial.low != null && dial.high != null
            Small.NONE -> false
        }
        val primaryH = when (primary) { Primary.STATE -> stateLine; null -> 0f; else -> numberH }
        // A water heater's line without a reading, and that of a climate's humidity, has a no-break space in it: a line of text
        // (`<p class="label">&nbsp;</p>`), so "Unavailable" over it sits higher than over an empty one (#4455).
        // A humidifier's own More Info leaves the paragraph empty instead (ha-state-control-humidifier-humidity:219).
        val blankLine = dial.waterHeater || dial.climateHumidity
        val curBase = if (curShown || blankLine) infoLine else emptyLine
        val labelBase = if (label.isEmpty()) emptyLine else infoLine
        val gaps = if (!showLines) 0f else if (primary != null) 2f * gap else gap
        GeckoInfoColumn.shrinkInto(
            if (showLines) labelBase else 0f, if (showLines) curBase else 0f, emptyLine, regionBottom - regionTop - primaryH - gaps, shrinkOut,
        )
        val labelH = shrinkOut[0]
        val curH = shrinkOut[1]
        val total = labelH + primaryH + curH + gaps
        var y = (regionTop + regionBottom) / 2f - total / 2f
        if (showLines) {
            if (drawStatic && label.isNotEmpty()) {
                labelPaint.color = labelColor
                val lw = labelWidths.of(label)
                labelPaint.textAlign = Paint.Align.LEFT
                inLabelBox(canvas, lw, y, infoLine) { left -> canvas.drawText(label, left, geckoLineBaseline(y, infoLine, labelPaint), labelPaint) }
                labelPaint.textAlign = Paint.Align.CENTER
            }
            y += labelH + gap
        }
        when (primary) {
            Primary.SINGLE -> {
                val t = dial.target
                if (drawDynamic && t != null) {
                    if (t != splitValue || shownStep != splitStep) {
                        val parts = shownParts(t)
                        splitValue = t
                        splitStep = shownStep
                        splitWhole = parts.first
                        splitDec = parts.second
                    }
                    val w = numberWidth(splitWhole, splitDec)
                    drawNumber(canvas, splitWhole, splitDec, infoCx - w / 2f, y, 1f, unpressed, w)
                }
                y += numberH + gap
            }
            Primary.RANGE -> {
                val lo = dial.low
                val hi = dial.high
                if (drawDynamic && lo != null && hi != null) {
                    val between = dp * when (sc) { DialSize.LG -> 24f; DialSize.MD -> 16f; else -> 8f }
                    val lw = lowWhole.of(lo) { ThermostatDialView.splitTemp(it, dial.step).first }
                    val ld = lowDec.of(lo) { ThermostatDialView.splitTemp(it, dial.step).second }
                    val hw = highWhole.of(hi) { ThermostatDialView.splitTemp(it, dial.step).first }
                    val hd = highDec.of(hi) { ThermostatDialView.splitTemp(it, dial.step).second }
                    if (sc == DialSize.XS) {
                        drawInsideRing(canvas, lw, ld, hw, hd, between, y + numberH / 2f)
                        return
                    }
                    val lowW = numberWidth(lw, ld)
                    val highW = numberWidth(hw, hd)
                    val x0 = infoCx - (lowW + between + highW) / 2f
                    drawNumber(canvas, lw, ld, x0, y, if (dial.selected == ClimateHandle.LOW) 1f else UNSELECTED_ALPHA, lowRect, lowW)
                    drawNumber(canvas, hw, hd, x0 + lowW + between, y, if (dial.selected == ClimateHandle.HIGH) 1f else UNSELECTED_ALPHA, highRect, highW)
                }
                y += numberH + gap
            }
            Primary.CURRENT -> {
                if (drawStatic && cur != null) {
                    val whole = curWhole.of(cur) { currentParts(it).first }
                    val dec = curDec.of(cur) { currentParts(it).second }
                    val w = numberWidth(whole, dec)
                    drawNumber(canvas, whole, dec, infoCx - w / 2f, y, 1f, unpressed, w)
                }
                y += numberH + gap
            }
            Primary.STATE -> {
                if (drawStatic) {
                    offPaint.color = dial.ink
                    canvas.drawText(dial.stateLabel, infoCx, lineBaseline(y, stateLine, offPaint), offPaint)
                }
                y += stateLine + gap
            }
            null -> Unit
        }
        if (!curShown) return
        when (small) {
            Small.CURRENT -> if (drawStatic) drawSmallRow(canvas, curText(cur!!), if (dial.waterHeater) null else thermometer, curColor, y, infoLine)
            Small.TARGET -> if (drawDynamic) drawSmallRow(canvas, smallTarget.of(dial.target!!, ::smallTargetText), thermostat, curColor, y, infoLine)
            Small.RANGE -> if (drawDynamic) drawRangeRow(canvas, curColor, y, infoLine)
            Small.NONE -> Unit
        }
    }

    /**
     * A range's two numbers on the smallest dial, a card two rows high. HA draws them at one size over the ring, and cuts what
     * passes its card's box 8 px beside the dial, so "20.0" loses half its 2. Here they're as small as it takes to be whole and
     * inside the ring, around [middle], and each takes a press on its half of the inside. The smallest dial has no line under
     * them.
     */
    private fun drawInsideRing(canvas: Canvas, lw: String, ld: String, hw: String, hd: String, between: Float, middle: Float) {
        val whole = numberWidth(lw, ld) + between + numberWidth(hw, hd)
        // The ring's inner edge, 145 less half of 24 of the dial's 320, and 2 px clear of it.
        val inner = boxSize * 133f / 320f - 2f * dp
        val off = kotlin.math.abs(middle - (boxTop + boxSize / 2f))
        fun room(halfHeight: Float) = 2f * kotlin.math.sqrt(maxOf(0f, inner * inner - (off + halfHeight) * (off + halfHeight)))
        val numberH = numberHeight()
        var scale = 1f
        // The smaller they are, the wider the ring is at their corners.
        repeat(4) { scale = minOf(1f, room(scale * numberH / 2f) / whole) }
        val (big, dec, small) = Triple(bigPaint.textSize, decPaint.textSize, unitPaint.textSize)
        bigPaint.textSize = big * scale
        decPaint.textSize = dec * scale
        unitPaint.textSize = small * scale
        val gap = between * scale
        val lowW = numberWidth(lw, ld)
        val x0 = infoCx - (lowW + gap + numberWidth(hw, hd)) / 2f
        val top = middle - numberHeight() / 2f
        drawNumber(canvas, lw, ld, x0, top, if (dial.selected == ClimateHandle.LOW) 1f else UNSELECTED_ALPHA, lowRect)
        drawNumber(canvas, hw, hd, x0 + lowW + gap, top, if (dial.selected == ClimateHandle.HIGH) 1f else UNSELECTED_ALPHA, highRect)
        val split = x0 + lowW + gap / 2f
        lowRect.set(infoCx - inner, middle - inner, split, middle + inner)
        highRect.set(split, middle - inner, infoCx + inner, middle + inner)
        bigPaint.textSize = big
        decPaint.textSize = dec
        unitPaint.textSize = small
    }

    // The current line's widths as GeckoView lays them out ([measureCurRow]), for the text and size they were taken at.
    private var curMeasured: String? = null
    private var curMeasuredSize = 0f
    private var curTextW = 0f
    private var curSpaceW = 0f

    /**
     * The current line's text and space widths in GeckoView's app units ([GeckoTextCut.advances]), once per text and
     * size. Android's `measureText` gave the S1's 16 px line a 7 px space and an 80 px "17.5 °C" where GeckoView has
     * 6.09 and 79.47: the line came out 1.4 px wider than HA's, so the thermometer sat 0.7 px left of it (#1314).
     */
    private fun measureCurRow(text: String) {
        if (text == curMeasured && curPaint.textSize == curMeasuredSize) return
        val au = GeckoTextCut.appUnitsPerDevPx(dp)
        curTextW = GeckoTextCut.advances(text, curPaint, au).sum() / au.toFloat()
        curSpaceW = GeckoTextCut.advances(" ", curPaint, au).sum() / au.toFloat()
        curMeasured = text
        curMeasuredSize = curPaint.textSize
    }

    /**
     * The small line (`.label.secondary`): [icon] (the reading's thermometer or the target's thermostat) at the info's icon
     * size (16 px, 14 px when small), the space the markup leaves, then [curText], centered, in [color]. The widths are GeckoView's
     * ([measureCurRow]) and the icon sits where GeckoView draws it ([GeckoMiddleIcon]). The climate's line is left to
     * right in any page (`.secondary { direction: ltr }`); the humidifier's follows the page, its icon on the right.
     */
    private fun drawSmallRow(canvas: Canvas, curText: String, icon: Path?, color: Int, top: Float, lineH: Float) {
        curPaint.color = color
        curPaint.textAlign = Paint.Align.LEFT
        val iconSize = if (icon == null) 0f else iconSize()
        measureCurRow(curText)
        val space = if (icon == null) 0f else curSpaceW
        val textW = curTextW
        val baseline = geckoLineBaseline(top, lineH, curPaint)
        val iconLast = dial.humidifier && dial.rtl
        inLabelBox(canvas, iconSize + space + textW, top, lineH) { left ->
            if (icon != null) drawIcon(canvas, icon, if (iconLast) left + textW + space else left, baseline, lineH, color)
            canvas.drawText(curText, if (iconLast) left else left + iconSize + space, baseline, curPaint)
        }
    }

    // The two ends' line as GeckoView lays it out ([measureRange]): a space, the dot, and each end with the space after it.
    private val rangeWidths = FloatArray(4)
    private var rangeLow: String? = null
    private var rangeHigh: String? = null
    private var rangeSize = 0f

    /** The widths of the two ends' line in GeckoView's app units, once per texts and size, as [measureCurRow]'s. */
    private fun measureRange(low: String, high: String) {
        if (low == rangeLow && high == rangeHigh && curPaint.textSize == rangeSize) return
        val au = GeckoTextCut.appUnitsPerDevPx(dp)
        fun width(text: String) = GeckoTextCut.advances(text, curPaint, au).sum() / au.toFloat()
        rangeWidths[0] = width(" ")
        rangeWidths[1] = width(DOT)
        val spacing = curPaint.letterSpacing
        curPaint.letterSpacing = 0f
        // `blankBeforeUnit("")`: a no-break space stands after each end though no unit follows.
        rangeWidths[2] = width(low + BLANK)
        rangeWidths[3] = width(high + BLANK)
        curPaint.letterSpacing = spacing
        rangeLow = low
        rangeHigh = high
        rangeSize = curPaint.textSize
    }

    private fun iconSize(): Float = if (sizeClass == DialSize.SM) 14f * dp else 16f * dp

    private fun drawIcon(canvas: Canvas, icon: Path, left: Float, baseline: Float, lineH: Float, color: Int) {
        val size = iconSize()
        val snappedLeft = GeckoMiddleIcon.snap(left)
        val snappedTop = GeckoMiddleIcon.snap(GeckoMiddleIcon.top(baseline, curPaint.textSize, size, lineH))
        if (icon !== iconSrc || size != iconSizePx || snappedLeft != iconLeftPx || snappedTop != iconTopPx) {
            iconPath.set(icon)
            iconMatrix.setScale(size / 24f, size / 24f)
            iconMatrix.postTranslate(snappedLeft, snappedTop)
            iconPath.transform(iconMatrix)
            iconSrc = icon
            iconSizePx = size
            iconLeftPx = snappedLeft
            iconTopPx = snappedTop
        }
        fill.color = color
        canvas.drawPath(iconPath, fill)
    }

    /**
     * A range's ends on the small line: the thermostat icon (none on the small dial, `.container.sm .target-icon`), the low
     * end, a dot and the high end, a space between each, left to right in any page. Each end is a button in HA: the one not
     * selected at 70 %, with no letter spacing (a browser's own style for a button) and a space at its end. A press takes [TOUCH_DP] around its
     * line and as far as the dot, as a number alone is only 19 px tall.
     */
    private fun drawRangeRow(canvas: Canvas, color: Int, top: Float, lineH: Float) {
        val low = smallLow.of(dial.low ?: return, ::smallEndText)
        val high = smallHigh.of(dial.high ?: return, ::smallEndText)
        curPaint.color = color
        curPaint.textAlign = Paint.Align.LEFT
        val spacing = curPaint.letterSpacing
        measureRange(low, high)
        val spaceW = rangeWidths[0]
        val dotW = rangeWidths[1]
        val lowW = rangeWidths[2]
        val highW = rangeWidths[3]
        val iconW = if (sizeClass == DialSize.SM) 0f else iconSize() + spaceW
        val baseline = geckoLineBaseline(top, lineH, curPaint)
        inLabelBox(canvas, iconW + lowW + spaceW + dotW + spaceW + highW, top, lineH) { left ->
            if (iconW > 0f) drawIcon(canvas, thermostat, left, baseline, lineH, color)
            val lowX = left + iconW
            val dotX = lowX + lowW + spaceW
            val highX = dotX + dotW + spaceW
            canvas.drawText(DOT, dotX, baseline, curPaint)
            curPaint.letterSpacing = 0f
            curPaint.color = inkOpacity(color, if (dial.selected == ClimateHandle.LOW) 1f else UNSELECTED_ALPHA)
            canvas.drawText(low, lowX, baseline, curPaint)
            curPaint.color = inkOpacity(color, if (dial.selected == ClimateHandle.HIGH) 1f else UNSELECTED_ALPHA)
            canvas.drawText(high, highX, baseline, curPaint)
            curPaint.letterSpacing = spacing
            val reach = TOUCH_DP * dp / 2f
            val middle = dotX + dotW / 2f
            val y = top + lineH / 2f
            lowRect.set(minOf(lowX - 8f * dp, middle - 2f * reach), y - reach, middle, y + reach)
            highRect.set(middle, y - reach, maxOf(highX + highW + 8f * dp, middle + 2f * reach), y + reach)
        }
    }

    /**
     * Draws a line of [contentW] px in HA's `.label` box: 60 % of the info's width, centered, `white-space: nowrap;
     * overflow: hidden`. A line that fits is centered in it ([draw] gets its left); one that doesn't starts at the
     * box's start, as an overflowing line does, and is cut at its end (a water heater's "Currently 48 °C" on a small
     * dial).
     */
    private inline fun inLabelBox(canvas: Canvas, contentW: Float, top: Float, lineH: Float, draw: (Float) -> Unit) {
        val box = 0.6f * boxSize
        if (contentW <= box) {
            draw(infoCx - contentW / 2f)
            return
        }
        val save = canvas.save()
        canvas.clipRect(infoCx - box / 2f, top, infoCx + box / 2f, top + lineH)
        draw(infoCx - box / 2f)
        canvas.restoreToCount(save)
    }

    /** One ha-big-number's height at the dial's size ([GeckoBigNumber]). */
    private fun numberHeight(): Float =
        GeckoBigNumber.height(bigPaint.textSize, decPaint.textSize, unitPaint.textSize, dial.humidifier, dp)

    /** One ha-big-number's width: the whole part, then the wider of the unit and the decimals, side by side. */
    private fun numberWidth(whole: String, dec: String): Float {
        val decW = if (dec.isEmpty()) 0f else decWidths.of(dec)
        // unit-position="bottom" (the humidifier): the decimals and the unit side by side, 2 px apart.
        return if (dial.humidifier) bigWidths.of(whole) + decW + 2f * dp + unitWidths.of(unit)
        else bigWidths.of(whole) + maxOf(unitWidths.of(unit), decW)
    }

    /**
     * Draws one ha-big-number with its box's top at [top] and its left at [x], and records the box a press on it
     * selects into [hit]: the whole part on a 1.12 line, and beside it, bottom-aligned with 4 px of padding, the
     * decimals (0.42 em on a 1.33 line) under the unit (0.33 em on a 1.2 line), both at the bottom of a box
     * [numberHeight] tall.
     */
    private fun drawNumber(
        canvas: Canvas, whole: String, dec: String, x: Float, rowTop: Float, alpha: Float, hit: RectF,
        width: Float = numberWidth(whole, dec),
    ) {
        val top = rowTop + numberTopOffset
        val color = inkOpacity(dial.ink, alpha)
        bigPaint.color = color
        unitPaint.color = color
        decPaint.color = color
        bigPaint.textAlign = Paint.Align.LEFT
        unitPaint.textAlign = Paint.Align.LEFT
        decPaint.textAlign = Paint.Align.LEFT
        val boxH = numberHeight()
        val bigLine = 1.12f * bigPaint.textSize
        val wholeTop = top + boxH - bigLine
        val wholeW = bigWidths.of(whole)
        val decW = if (dec.isEmpty()) 0f else decWidths.of(dec)
        canvas.drawText(whole, x + bigWidths.start, geckoSnappedBaseline(wholeTop, bigLine, bigPaint), bigPaint)
        val sideX = x + wholeW
        val decLine = 1.33f * decPaint.textSize
        val decTop = top + boxH - 4f * dp - decLine
        val unitLine = 1.2f * unitPaint.textSize
        val decY: Float
        val unitY: Float
        val unitX: Float
        if (dial.humidifier) {
            // `.addon.bottom`: a baseline-aligned row; the empty decimals' box has its baseline at its bottom, and
            // the unit has 4 px under it, so the shared baseline sits the unit's descent and 4 px above the row's end. The
            // decimals are on it too (#4455).
            val baseline = geckoSnappedBaseline(top + boxH - 8f * dp - unitLine, unitLine, unitPaint)
            decY = baseline
            unitY = baseline
            unitX = sideX + decW + 2f * dp
        } else {
            decY = geckoSnappedBaseline(decTop, decLine, decPaint)
            // The unit's line ends where the decimals' starts; GeckoView puts its baseline as it does theirs. Blink's
            // split and an unsnapped float drew it a device px high in More Info's dial (#2235).
            unitY = geckoSnappedBaseline(decTop - unitLine, unitLine, unitPaint)
            unitX = sideX
        }
        if (dec.isNotEmpty()) canvas.drawText(dec, sideX + decWidths.start, decY, decPaint)
        canvas.drawText(unit, unitX + unitWidths.start, unitY, unitPaint)
        hit.set(x - 4f * dp, top, x + width + 4f * dp, top + boxH)
    }

    companion object {
        /** `.target-button`: the target not selected at 70 % opacity. */
        private const val UNSELECTED_ALPHA = 0.7f

        /** Android's smallest touch target. */
        private const val TOUCH_DP = 48f
        private const val DOT = "\u00B7"
        private const val BLANK = "\u00A0"

        @Volatile private var fastLocale: FrontendLocale? = null
        @Volatile private var fastAscii = false
        @Volatile private var fastMark = "."

        /** Allocation-light [ThermostatDialView.splitTemp] for standard 0..999 temperatures on ASCII-digit locales. */
        fun fastSplitTemp(v: Double, step: Double): Pair<String, String> {
            val loc = HaLocale.current
            if (loc != fastLocale) {
                fastMark = HaFormat.decimalMark(loc)
                fastAscii = HaFormat.formatNumber(0, loc, HaFormat.NumberOptions(0, 0)) == "0"
                fastLocale = loc
            }
            // HaFormat preserves the sign of negative zero.
            if (fastAscii && v > 0.0 && v < 1000.0) {
                val sd = ClimateTargets.decimalsOf(step)
                if (sd == 0 && v == Math.rint(v)) return Math.round(v).toInt().toString() to ""
                if (sd == 1) {
                    val t = v * 10.0
                    val rt = Math.rint(t)
                    if (kotlin.math.abs(t - rt) < 1e-6) {
                        val n = rt.toInt()
                        return (n / 10).toString() to (fastMark + (n % 10))
                    }
                }
            }
            val digits = ClimateTargets.decimalsOf(step)
            if (digits == 0) return HaDisplay.formatFixed(v, 0) to ""
            val text = HaDisplay.formatFixed(v, digits)
            val mark = HaFormat.decimalMark(loc)
            val at = text.lastIndexOf(mark)
            return if (at < 0) text to "" else text.substring(0, at) to text.substring(at)
        }
    }
}

/**
 * A baseline at [px] device px on the device px GeckoView draws it on, at [density]: in whole app units, as many a
 * device px as Gecko's grid has ([GeckoTextCut.appUnitsPerDevPx]: 60 a CSS px over the density, rounded), then the
 * nearest device px, a half going down the page ([ThermostatDialView]'s big number, #2235).
 */
internal fun geckoSnapBaseline(px: Float, density: Float): Float {
    val au = GeckoTextCut.appUnitsPerDevPx(density)
    return kotlin.math.floor(GeckoTextCut.toAppUnits(px, au).toDouble() / au + 0.5).toFloat()
}
