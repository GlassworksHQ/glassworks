/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HoldsStill
import dev.glassworks.engine.vitro.ui.SlowTicker
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars
import dev.glassworks.engine.vitro.ui.withNoSurfaceCss
import org.json.JSONObject
import java.util.Date
import java.util.GregorianCalendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * HA's `clock` card (`clock_style: analog`), built from `hui-clock-card` and `hui-clock-card-analog` (frontend
 * 20261125.5): `clock_size` (`small` 100 px, `medium` 160 px, `large` 220 px), `border`, `ticks` (`hour` default,
 * `quarter`, `minute`, `none`), `face_style` (`markers` default, `numbers`, `numbers_upright`, `roman`,
 * `roman_upright`), `show_seconds`, `seconds_motion` (`continuous` default via [SlowTicker] while someone is looking,
 * stepping once per second when [Attention.away] or system animations are off; `tick` always once per second),
 * `time_zone`, `date_format`, `no_background`, `title`, and `--ha-clock-card-analog-face-*` theme/`card_mod` variables
 * (plus `--primary-text-color`, `--divider-color`, `--ha-color-border-danger-normal` / `--error-color`, and
 * `.time-wrapper` / `.time-title` cascade rules; `hui-clock-card-analog$` shadow-DOM selectors are a known gap).
 *
 * The static dial ([AnalogDialView]) sits on a hardware layer while seconds move or a long date scrolls, behind
 * separate hand overlay views in HA's z-order (hour z1, second z2, center-dot + minute z3), each hand pre-rendered
 * with its blurred shadow into a tiny cached bitmap ([AnalogClockParts.kt]).
 */
class AnalogClockCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), HoldsStill {
    private val raw = config.raw
    private val size = raw.text("clock_size").takeIf { it == "medium" || it == "large" }
    private val rawSizeKey = raw.text("clock_size").orEmpty()
    private val noBackground = raw.optBoolean("no_background", false)
    private val showSeconds = raw.optBoolean("show_seconds", false)
    private val stepSeconds = raw.text("seconds_motion") == "tick"
    private val smoothSeconds = showSeconds && !stepSeconds
    private val locale: FrontendLocale = HaLocale.current.let { l ->
        raw.truthyText("time_format")?.let { l.copy(timeFormat = it) } ?: l
    }
    private val use12h = HaFormat.useAmPm(locale)
    private val spokenTimeFmt = run {
        val key = when {
            showSeconds && use12h -> "timeSeconds.h12"
            showSeconds -> "timeSeconds.h23"
            use12h -> "time.h12"
            else -> "time.h23"
        }
        HaIntl.of(locale.language).dateFormat(key) ?: HaIntl.of("en").dateFormat(key)!!
    }
    private val dateFormat: ClockDate? = ClockDate.of(
        raw.opt("date_format"),
        HaRelease.has(HaChange.CLOCK_DATE_PRESETS, ctx.haConfig()),
    )
    private val titleText: String = if (raw.has("title")) raw.nullishText("title").orEmpty() else ""

    private val wrapper = AnalogWrapper(ctx.context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private lateinit var dial: AnalogDialView
    private var dateBox: AnalogDateBox? = null
    private lateinit var hourHand: HandView
    private var secondHand: SecondHandView? = null
    private lateinit var minuteHand: HandView

    private val cal = GregorianCalendar()
    private var appliedZone: String? = null
    private var dateZone: TimeZone = HaLocale.timeZone(locale)
    private var running = false
    private var held = false
    private var cardCss: String? = null
    private var cardModApplied = false
    private var appliedCardVars: Map<String, String> = emptyMap()
    internal var buildCount = 0
        private set
    private var lastDateMinute = Long.MIN_VALUE
    private var lastDateStr = ""
    private var lastSpoken = ""

    /** Updates hour/minute hands, date text and TalkBack description without running on 15 fps frames. */
    private val slowTick = object : Runnable {
        override fun run() {
            if (!running || !isShown || paused || held) return
            refreshSlow(VitroClock.now(), force = false)
            scheduleSlowTick()
        }
    }

    /** Steps the second hand once per second when `seconds_motion: tick`, [Attention.away], or animations are off. */
    private val secondStepTick = object : Runnable {
        override fun run() {
            if (!running || !isShown || paused || held) return
            secondHand?.stepNow()
        }
    }

    // hui-clock-card.ts:141: `.no-background` beats plain `ha-card`, yields to `ha-card.no-background` and `!important`.
    override fun withOwnCss(style: String?): String? = if (noBackground) withNoSurfaceCss(style) else style

    init {
        contentSpills = true
        if (noBackground) {
            dropSurface()
            elevation = 0f
        }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(wrapper, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        cardCss = withOwnCss(ThemeResolver.cardStyle(raw, ctx.theme.vars)?.takeIf { "{{" !in it && "{%" !in it }) // as [activeCardCss] is
        build()
    }

    override fun clearDefaultInnerPadding() = Unit

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        cardModApplied = true
        if (activeCardCss != cardCss || mod.customProperties != appliedCardVars) {
            cardCss = activeCardCss
            build()
        }
    }

    private fun build() {
        buildCount++
        secondHand?.stopMotion()
        wrapper.removeAllViews()
        val baseVars = ctx.styleVars()
        val modVars = if (cardModApplied) activeCardMod.customProperties
            else cardCss?.let { ThemeResolver.parseCardMod(it, baseVars).customProperties }.orEmpty()
        appliedCardVars = modVars
        val vars = if (modVars.isEmpty()) baseVars else baseVars + modVars
        fun resolvedVar(name: String): String? = vars[name]?.let { ThemeResolver.resolveValue(it, vars, 0) }
        val sizeClass = size?.let { " size-$it" } ?: ""
        val card = MdNode("ha-card", if (noBackground) mapOf("class" to "no-background") else emptyMap())
        val timeWrapper = card.add(MdNode("div", mapOf("class" to "time-wrapper$sizeClass")))
        val titleNode = if (raw.has("title")) timeWrapper.add(MdNode("div", mapOf("class" to "time-title"))) else null
        val cardSheet = MdSheet.parse(cardCss)
        MdCascade.apply(card, MarkdownRenderer(ctx).defaultRootStyle(), listOf(ClockCardView.HOST to 1, cardSheet to 2, ClockCardView.CARD_STYLES to 3), vars)

        val dp = ctx.dp
        val ws = timeWrapper.style!!
        wrapper.setPadding(
            (ws.padding[3] * dp).roundToInt(),
            (ws.padding[0] * dp).roundToInt(),
            (ws.padding[1] * dp).roundToInt(),
            (ws.padding[2] * dp).roundToInt(),
        )
        wrapper.heightInset = ((if (size != null) 32f else 12f) * dp).roundToInt()
        wrapper.justify = flexGravity(ws.justifyContent ?: "center", horizontal = false)
        wrapper.align = flexGravity(ws.alignItems ?: "center", horizontal = true)
        wrapper.gap = ((if (size != null) 12f else 6f) * dp).roundToInt()
        clipChildren = false

        titleNode?.let { t ->
            if (titleText.isEmpty()) {
                wrapper.addView(View(ctx.context))
            } else {
                val tv = MarkdownRenderer.cssLine(ctx.context, dp, titleText, t.style!!)
                tv.gravity = wrapper.align
                tv.maxLines = 1
                tv.ellipsize = TextUtils.TruncateAt.END
                tv.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                wrapper.addView(tv)
            }
        }

        val clockSizeDp = when (size) {
            "medium" -> 160f
            "large" -> 220f
            else -> 100f
        }
        val faceStyle = raw.text("face_style").orEmpty()
        val ticksMode = raw.text("ticks") ?: "hour"
        val border = raw.optBoolean("border", false)
        val primaryTextColor = resolvedVar("primary-text-color")?.let(ThemeResolver::parseColor) ?: ctx.theme.primaryTextColor
        val dividerColor = resolvedVar("divider-color")?.let(ThemeResolver::parseColor) ?: ctx.theme.dividerColor
        val dangerColor = resolvedVar("ha-color-border-danger-normal")?.let(ThemeResolver::parseColor)
            ?: resolvedVar("error-color")?.let(ThemeResolver::parseColor)
            ?: 0xFFDB4437.toInt()
        val faceBg = resolvedVar("ha-clock-card-analog-face-background")?.let { rawBg ->
            CssBackground.parse(rawBg) ?: CssColors.parse(rawBg)?.let { CssBackground(emptyList(), it) }
        }
        val facePadDp = resolvedVar("ha-clock-card-analog-face-padding")?.let { ThemeResolver.parseDimensionDp(it, 0f) } ?: 0f
        val clockSizePx = clockSizeDp * dp
        val padPx = facePadDp * dp
        val outerPx = (clockSizePx + 2f * padPx).roundToInt()
        val faceRadiusPx = resolvedVar("ha-clock-card-analog-face-border-radius")?.trim()?.let { rawRad ->
            if (rawRad.endsWith("%")) {
                val pct = rawRad.dropLast(1).trim().toFloatOrNull()?.coerceAtLeast(0f) ?: 0f
                outerPx * (pct / 100f)
            } else {
                ThemeResolver.parseDimensionDp(rawRad, 0f) * dp
            }
        } ?: 0f
        val borderPx = if (border) CardSurface.borderPx(2f, dp) else 0

        val clockBox = FrameLayout(ctx.context).apply {
            clipChildren = false
            clipToPadding = false
        }

        // Child 0: static dial (face background, border, ticks, numerals).
        dial = AnalogDialView(
            ctx.context,
            AnalogDialSpec(
                dp = dp,
                numerals = AnalogNumerals(ctx.theme.fontScale, ctx.pageWeight(PageWeight.MEDIUM), ctx.pageSize(PageSize.L)),
                clockSizePx = clockSizePx,
                padPx = padPx,
                borderPx = borderPx,
                sizeKey = rawSizeKey,
                ticksMode = ticksMode,
                faceStyle = faceStyle,
                primaryTextColor = primaryTextColor,
                dividerColor = dividerColor,
                faceBackground = faceBg,
                faceRadiusPx = faceRadiusPx,
            ),
        )
        clockBox.addView(dial, FrameLayout.LayoutParams(outerPx, outerPx))

        // Child 1: date box (z-index: auto, above ticks and below hands).
        dateBox = dateFormat?.let { df ->
            val smallLong = df.isLong && size == null
            val dateFontCss = when {
                size == "large" -> 20f
                size == "medium" -> ctx.pageSize(PageSize.L)
                smallLong -> 10f
                else -> 12f
            }
            AnalogDateBox(
                ctx.context,
                AnalogDateSpec(
                    dp = dp,
                    fontScale = ctx.theme.fontScale,
                    weight = ctx.pageWeight(PageWeight.MEDIUM),
                    lineCount = df.lineCount,
                    fontSizeCss = dateFontCss,
                    lineHeightFactor = if (smallLong) 1f else 1.2f,
                    widthFraction = if (smallLong) 0.45f else 1f,
                    topFraction = if (smallLong) 0.66f else 0.68f,
                    padPx = padPx,
                    borderPx = borderPx,
                    clockSizePx = clockSizePx,
                    textColor = primaryTextColor,
                ),
            ).also {
                it.alpha = 0.8f
                it.setWaiting(paused)
                it.onScrollingChanged = { syncDialLayer() }
                clockBox.addView(it, FrameLayout.LayoutParams(outerPx, outerPx))
            }
        }

        // Child 2 (z-index 1): hour hand (4px x 25%, shadow 0 0 8px #0003).
        hourHand = HandView(
            ctx.context,
            AnalogHandSpec(
                handWidthPx = 4f * dp,
                handHeightPx = clockSizePx * 0.25f,
                cornerRadiusPx = 2f * dp,
                handColor = primaryTextColor,
                handOpacity = 1f,
                shadowBlurPx = 4f * dp,
            ),
        )
        clockBox.addView(hourHand, FrameLayout.LayoutParams(outerPx, outerPx))

        // Child 3 (z-index 2): second hand (2px x 42%, danger color, opacity 0.8, shadow 0 0 4px #0003).
        secondHand = if (showSeconds) {
            SecondHandView(
                context = ctx.context,
                spec = AnalogHandSpec(
                    handWidthPx = 2f * dp,
                    handHeightPx = clockSizePx * 0.42f,
                    cornerRadiusPx = 2f * dp,
                    handColor = dangerColor,
                    handOpacity = 0.8f,
                    shadowBlurPx = 2f * dp,
                ),
                isSmooth = smoothSeconds,
                isActive = { running && isShown && !paused && !held },
                scheduleStep = { delayMs ->
                    ctx.main.removeCallbacks(secondStepTick)
                    ctx.main.postDelayed(secondStepTick, delayMs)
                },
                cancelStep = { ctx.main.removeCallbacks(secondStepTick) },
                computeSecondDeg = { stepped -> currentSecondDeg(VitroClock.now(), stepped) },
                nowMs = { VitroClock.now() },
            ).also { clockBox.addView(it, FrameLayout.LayoutParams(outerPx, outerPx)) }
        } else null

        // Child 4 (z-index 3): center dot (8px, DOM before minute) + minute hand (3px x 35%, opacity 0.9, shadow 0 0 6px #0003).
        minuteHand = HandView(
            ctx.context,
            AnalogHandSpec(
                handWidthPx = 3f * dp,
                handHeightPx = clockSizePx * 0.35f,
                cornerRadiusPx = 2f * dp,
                handColor = primaryTextColor,
                handOpacity = 0.9f,
                shadowBlurPx = 3f * dp,
                centerDotPx = 8f * dp,
                centerDotColor = primaryTextColor,
            ),
        )
        clockBox.addView(minuteHand, FrameLayout.LayoutParams(outerPx, outerPx))

        wrapper.addView(clockBox, ViewGroup.LayoutParams(outerPx, outerPx))
        appliedZone = null
        lastDateMinute = Long.MIN_VALUE
        lastDateStr = ""
        lastSpoken = ""
        refreshAll(VitroClock.now())
        syncDialLayer()
    }

    private fun flexGravity(v: String, horizontal: Boolean): Int = when (v) {
        in ClockCardView.START_KEYWORDS -> if (horizontal) Gravity.START else Gravity.TOP
        in ClockCardView.END_KEYWORDS -> if (horizontal) Gravity.END else Gravity.BOTTOM
        "center" -> if (horizontal) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        else -> if (horizontal) Gravity.START else Gravity.TOP
    }

    private fun applyZone() {
        val configured = raw.truthyText("time_zone")?.trim().orEmpty()
        val server = runCatching { ctx.haConfig().optString("time_zone", "") }.getOrDefault("").trim()
        val tzId = when (configured) {
            "" -> if (locale.timeZone == "server") server else ""
            "server" -> server
            "local" -> ""
            else -> configured
        }
        val local = if (tzId.isEmpty()) HaLocale.deviceTimeZone() else null
        val key = local?.let { "local:" + it.id } ?: tzId
        if (key == appliedZone) return
        appliedZone = key
        dateZone = local ?: TimeZone.getTimeZone(tzId)
        lastDateMinute = Long.MIN_VALUE
    }

    private fun currentSecondDeg(nowMs: Long, stepped: Boolean): Float {
        cal.timeZone = dateZone
        cal.timeInMillis = nowMs
        val s = cal.get(GregorianCalendar.SECOND)
        val ms = cal.get(GregorianCalendar.MILLISECOND)
        return if (stepped) s * 6f else ((s + ms / 1000f) / 60f) * 360f
    }

    private fun refreshAll(nowMs: Long) {
        refreshSlow(nowMs, force = true)
        secondHand?.let { sh ->
            val stepped = stepSeconds || Attention.away() || !AnimatorScale.animating(ctx.context)
            sh.setAngle(currentSecondDeg(nowMs, stepped))
        }
    }

    private fun refreshSlow(nowMs: Long, force: Boolean) {
        applyZone()
        cal.timeZone = dateZone
        cal.timeInMillis = nowMs
        val h = cal.get(GregorianCalendar.HOUR)
        val m = cal.get(GregorianCalendar.MINUTE)
        val s = cal.get(GregorianCalendar.SECOND)
        val ms = cal.get(GregorianCalendar.MILLISECOND)
        val secExact = s + ms / 1000f
        val newHour = ((h * 3600f + m * 60f + secExact) / 43200f) * 360f
        val newMin = ((m * 60f + secExact) / 3600f) * 360f
        if (force || abs(newHour - hourHand.angleDeg) >= 0.05f) hourHand.setAngle(newHour)
        if (force || abs(newMin - minuteHand.angleDeg) >= 0.05f) minuteHand.setAngle(newMin)

        dateFormat?.let { df ->
            val minute = nowMs / 60_000L
            if (force || minute != lastDateMinute) {
                lastDateMinute = minute
                val text = df.format(Date(nowMs), locale.language, dateZone)
                if (text != lastDateStr) {
                    lastDateStr = text
                    dateBox?.setLines(text.split('\n'))
                }
            }
        }
        updateSpoken(nowMs)
    }

    private fun updateSpoken(nowMs: Long) {
        val parts = ArrayList<String>(3)
        if (titleText.isNotEmpty()) parts += titleText
        parts += spokenTimeFmt.format(nowMs, dateZone)
        if (lastDateStr.isNotEmpty()) parts += lastDateStr.replace('\n', ' ')
        val desc = parts.joinToString(", ")
        if (desc != lastSpoken) {
            lastSpoken = desc
            contentDescription = desc
        }
    }

    private fun scheduleSlowTick() {
        ctx.main.removeCallbacks(slowTick)
        if (!running || !isShown || paused || held) return
        ctx.main.postDelayed(slowTick, SLOW_TICK_MS)
    }

    private fun syncDialLayer() {
        val wantLayer = (showSeconds || dateBox?.isScrolling == true) && running && !paused && !held && isShown
        val target = if (wantLayer) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
        if (dial.layerType != target) dial.setLayerType(target, null)
    }

    override fun holdStill() {
        held = true
        ctx.main.removeCallbacks(slowTick)
        ctx.main.removeCallbacks(secondStepTick)
        secondHand?.holdStill()
        hourHand.setAngle(0f)
        minuteHand.setAngle(0f)
        dateBox?.holdStill()
        syncDialLayer()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Attention.here()
        running = true
        if (!held) {
            refreshAll(VitroClock.now())
            scheduleSlowTick()
            secondHand?.startMotion()
        }
        syncDialLayer()
    }

    override fun onDetachedFromWindow() {
        running = false
        ctx.main.removeCallbacks(slowTick)
        ctx.main.removeCallbacks(secondStepTick)
        secondHand?.stopMotion()
        dial.setLayerType(LAYER_TYPE_NONE, null)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!running) return
        ctx.main.removeCallbacks(slowTick)
        ctx.main.removeCallbacks(secondStepTick)
        if (isShown && !paused && !held) {
            refreshAll(VitroClock.now())
            scheduleSlowTick()
            secondHand?.startMotion()
        } else {
            secondHand?.stopMotion()
        }
        syncDialLayer()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && running && !paused && !held) {
            Attention.here()
            refreshAll(VitroClock.now())
            scheduleSlowTick()
            secondHand?.startMotion()
            syncDialLayer()
        }
    }

    override fun onPausedChanged(paused: Boolean) {
        dateBox?.setWaiting(paused)
        if (!running) return
        ctx.main.removeCallbacks(slowTick)
        ctx.main.removeCallbacks(secondStepTick)
        if (paused) {
            secondHand?.stopMotion()
            syncDialLayer()
            return
        }
        if (!waitedOutOfSight) Attention.here()
        if (isShown && !held) {
            refreshAll(VitroClock.now())
            scheduleSlowTick()
            secondHand?.startMotion()
        }
        syncDialLayer()
    }

    /** Resolved hand angles (hour, minute, second) in degrees at last render, for tests. */
    internal val renderedAngles: Triple<Float, Float, Float>
        get() = Triple(hourHand.angleDeg, minuteHand.angleDeg, secondHand?.angleDeg ?: 0f)

    /** Rendered date text inside the dial, for tests. */
    internal val renderedDate: String get() = lastDateStr

    /** Whether the static dial is isolated on a hardware layer (tests). */
    internal val dialLayered: Boolean get() = dial.layerType == LAYER_TYPE_HARDWARE

    /** Whether the second hand is currently running on the 15 fps [SlowTicker] (tests). */
    internal val smoothSecondRunning: Boolean get() = secondHand?.runningSmooth == true

    /** Whether the second hand is stepping once per second (tests). */
    internal val steppedSecondRunning: Boolean get() = secondHand?.runningStepped == true

    /** Re-renders at [now] (tests and parity). */
    internal fun renderAt(now: Date) {
        lastDateMinute = Long.MIN_VALUE
        refreshAll(now.time)
    }

    /** `.time-wrapper`: flex column placing title and clock box inside `height: calc(100% - inset)`. */
    private class AnalogWrapper(context: Context) : ViewGroup(context) {
        var justify = Gravity.CENTER_VERTICAL
        var align = Gravity.CENTER_HORIZONTAL
        var gap = 0
        var heightInset = 0

        init {
            clipChildren = false
            clipToPadding = false
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val inner = (w - paddingLeft - paddingRight).coerceAtLeast(0)
            var total = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val specW = if (c is FrameLayout) MeasureSpec.makeMeasureSpec(c.layoutParams.width, MeasureSpec.EXACTLY)
                    else MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY)
                val specH = if (c is FrameLayout) MeasureSpec.makeMeasureSpec(c.layoutParams.height, MeasureSpec.EXACTLY)
                    else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                c.measure(specW, specH)
                total += c.measuredHeight + if (i > 0) gap else 0
            }
            val own = total + paddingTop + paddingBottom
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                MeasureSpec.getSize(heightMeasureSpec)
            } else own
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val inner = (w - paddingLeft - paddingRight).coerceAtLeast(0)
            var total = 0
            for (i in 0 until childCount) total += getChildAt(i).measuredHeight + if (i > 0) gap else 0
            val space = (b - t) - heightInset - total
            var y = paddingTop + when (justify) {
                Gravity.TOP -> 0
                Gravity.BOTTOM -> space
                else -> space / 2
            }
            val absAlign = Gravity.getAbsoluteGravity(align, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val cw = c.measuredWidth
                val x = when (absAlign) {
                    Gravity.LEFT -> paddingLeft
                    Gravity.RIGHT -> w - paddingRight - cw
                    else -> if (c is FrameLayout) ((w - cw) / 2f).roundToInt() else paddingLeft + (inner - cw) / 2
                }
                c.layout(x, y, x + cw, y + c.measuredHeight)
                y += c.measuredHeight + gap
            }
        }
    }

    private companion object {
        const val SLOW_TICK_MS = 5_000L
    }
}

internal fun analogClockMoves(raw: JSONObject): Boolean =
    raw.text("clock_style") == "analog" &&
        (raw.optBoolean("show_seconds", false) || ClockDate.of(raw.opt("date_format"))?.isLong == true)
