/* SPDX-License-Identifier: MIT
 *
 * Ported from weather-card (bramkragten/weather-card, tag v1.5.0, Copyright (c) 2019 Bram Kragten).
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.styleVars
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.engine.vitro.ui.windowWidthDp
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.model.text

/**
 * bramkragten's `custom:weather-card` (v1.5.0): the current conditions (its animated icon, `name`, the temperature) and
 * the details (humidity, wind, pressure, visibility, sunrise and sunset from `sun.sun`), laid out as its stylesheet
 * does. Its forecast reads the entity's `forecast` attribute, which Home Assistant no longer sets, so it shows none
 * there and none here. The icons are the card's own SVGs, from its `icons:` folder or its CDN, as the browser loads
 * them; until one arrives (or if it can't be read) the spot stays empty, as a missing background image does.
 */
class LegacyWeatherCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val raw = config.raw
    private val entityId = raw.optString("entity")
    private val body = Body()
    private var current: EntityState? = null
    private var sun: EntityState? = null
    private var iconLoad: (() -> Unit)? = null

    init {
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        isClickable = true
        // The warning in its place has no click of its own.
        setGuardedClickListener { if (current != null) ctx.openMoreInfo(entityId) }
        applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
        observe("sun.sun") { s -> sun = s; body.update() }
        observe(entityId) { s -> current = s; body.update() }
    }

    private fun stopIcon() {
        iconLoad?.invoke()
        iconLoad = null
        body.onDetached()
    }

    override fun onCardFailed() {
        stopIcon()
        super.onCardFailed()
    }

    override fun onDetachedFromWindow() {
        stopIcon()
        super.onDetachedFromWindow()
    }

    override fun clearDefaultInnerPadding() = Unit

    private fun unit(measure: String): String {
        val units = ctx.haConfig().optJSONObject("unit_system") ?: JSONObject()
        val length = units.optString("length", "km")
        return when (measure) {
            "air_pressure" -> if (length == "km") "hPa" else "inHg"
            "length" -> length
            else -> units.optString(measure, "")
        }
    }

    private fun iconUrl(condition: String, night: Boolean): String? {
        val name = (if (night) NIGHT[condition] ?: DAY[condition] else DAY[condition]) ?: return null
        val base = raw.optString("icons", "").ifEmpty { "https://cdn.jsdelivr.net/gh/bramkragten/weather-card/dist/icons/" }
        return "$base$name.svg"
    }

    /** The card's content, laid out in CSS px from its stylesheet (`em` is 14 px). */
    private inner class Body : ViewGroup(ctx.context) {
        private val icon = SvgView()
        private val title = text(42f, 300)
        private val temp = text(56f, 300)
        private val tempc = text(21f, 300)
        private val rows = ArrayList<Pair<MdiIconView, TextView>>()
        private var iconUrl: String? = null

        /** `.not-found`: 8 px of yellow around the text, in the card's padding. */
        private val missing = cssBlockText(ctx, 14f, ctx.theme.primaryTextColor).apply {
            text = "Entity not available: $entityId"
            setBackgroundColor(android.graphics.Color.YELLOW)
            setPadding(px(8f), px(8f), px(8f), px(8f))
            lineBox(ctx, this, 14f, 1.6f, cumulative = true)
        }

        /** `@media (max-width: 460px)`: the screen's width, not the card's. */
        private val narrow = ctx.windowWidthDp() <= 460

        init {
            clipChildren = true
            if (narrow) for ((v, em) in listOf(title to 2.2f, temp to 3f, tempc to 1f)) size(v, 14f * em)
            addView(icon); addView(title); addView(temp); addView(tempc); addView(missing)
            repeat(6) {
                val i = MdiIconView(ctx.context)
                val t = text(14f, 300).apply { maxLines = 1 }
                addView(i); addView(t)
                rows += i to t
            }
        }

        private fun text(px: Float, weight: Int) = TextView(ctx.context).apply {
            includeFontPadding = false
            setTextColor(ctx.theme.primaryTextColor)
            size(this, px, weight)
            maxLines = 1
        }

        private fun size(v: TextView, px: Float, weight: Int = 300) {
            v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(px))
            v.cssTypeface = VitroFonts.typeface(ctx.context, weight, ctx.scaledSp(px))
        }

        private val showCurrent get() = raw.opt("current") != false
        private val showDetails get() = raw.opt("details") != false

        fun onDetached() {
            if (icon.svg == null) iconUrl = null
        }

        fun update() {
            val s = current
            val show = s != null
            icon.visibility = if (show && showCurrent) VISIBLE else GONE
            title.visibility = if (show && showCurrent && raw.text("name") != null) VISIBLE else GONE
            temp.visibility = if (show && showCurrent) VISIBLE else GONE
            tempc.visibility = temp.visibility
            missing.visibility = if (show) GONE else VISIBLE
            rows.forEach { (i, t) -> i.visibility = GONE; t.visibility = GONE }
            if (s == null) return
            title.text = raw.text("name").orEmpty()
            val t = s.attributes["temperature"]
            temp.text = if (unit("temperature") == "°F" && t is Number) t.toDouble().roundToInt().toString() else shown(t)
            tempc.text = unit("temperature")
            val night = sun?.state == "below_horizon"
            iconUrl(s.state.lowercase(Locale.ROOT), night).let { url ->
                if (url != iconUrl) {
                    iconUrl = url
                    icon.svg = null
                    iconLoad?.invoke()
                    iconLoad = url?.let { u ->
                        ctx.whileShown.eachTime {
                            if (iconUrl == u && icon.svg == null) ctx.loadSvg(u) { svg -> if (iconUrl == u) icon.svg = svg }
                        }
                    }
                }
            }
            if (showDetails) {
                val a = s.attributes
                val items = ArrayList<Pair<String, CharSequence>>()
                items += "mdi:water-percent" to withUnit(shown(a["humidity"]), " % ")
                val bearing = (a["wind_bearing"] as? Number)?.toDouble()
                val dir = bearing?.let { DIRECTIONS.getOrNull(((it + 11.25) / 22.5).toInt()) }.orEmpty()
                items += "mdi:weather-windy" to withUnit(" $dir ${shown(a["wind_speed"])}", " ${unit("length")}/h ")
                items += "mdi:gauge" to withUnit("${shown(a["pressure"])} ", " ${unit("air_pressure")} ")
                items += "mdi:weather-fog" to withUnit(" ${shown(a["visibility"])}", " ${unit("length")} ")
                sun?.let { sn ->
                    parseTime(sn.attributes["next_rising"])?.let { items += "mdi:weather-sunset-up" to " ${browserTimeText(it)}" }
                    parseTime(sn.attributes["next_setting"])?.let { items += "mdi:weather-sunset-down" to " ${browserTimeText(it)}" }
                }
                items.forEachIndexed { k, (iconName, txt) ->
                    val (iv, tv) = rows[k]
                    iv.visibility = VISIBLE
                    tv.visibility = VISIBLE
                    iv.setIcon(iconName, iconColor)
                    tv.text = styled(txt)
                }
            }
            requestLayout()
        }

        /** A value in the card's template: Lit leaves the place of a missing one empty (lit-html's `_$setValue`). */
        private fun shown(v: Any?): String = if (v == null || v == JSONObject.NULL) "" else jsString(v)

        /** The value, then its unit at 0.8em (`.unit`). */
        private fun withUnit(value: String, unit: String): CharSequence = "$value\u0000$unit"

        /** The text as the browser collapses its white space, its `.unit` part at 0.8em. */
        private fun styled(marked: CharSequence): CharSequence {
            val s = marked.toString()
            val cut = s.indexOf('\u0000')
            if (cut < 0) return s.replace(Regex("""\s+"""), " ").trim()
            val value = s.substring(0, cut).replace(Regex("""\s+"""), " ").trim()
            val unit = s.substring(cut + 1).replace(Regex("""\s+"""), " ").trim()
            val text = if (unit.isEmpty() || value.isEmpty()) value + unit else "$value $unit"
            return android.text.SpannableString(text).apply {
                if (unit.isNotEmpty()) setSpan(android.text.style.RelativeSizeSpan(0.8f), text.length - unit.length, text.length, 0)
            }
        }

        private fun parseTime(v: Any?): Long? = (v as? String)?.let { s ->
            dev.glassworks.engine.vitro.data.EntityStore.parseIsoEpochSeconds(s)?.let { (it * 1000).toLong() }
        }

        /** `.variations ha-icon`'s `var(--paper-item-icon-color)`, the text's color without one. */
        private val iconColor = ctx.styleVars().let { declared ->
            declared["paper-item-icon-color"]?.let { ButtonCardCss.color(it, declared) } ?: ctx.theme.primaryTextColor
        }

        private fun px(cssPx: Float) = (cssPx * ctx.dp).roundToInt()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            for (i in 0 until childCount) getChildAt(i).let { c -> if (c.visibility != GONE) c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
            missing.measure(MeasureSpec.makeMeasureSpec((w - px(28f)).coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            icon.measure(MeasureSpec.makeMeasureSpec(px(140f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(140f), MeasureSpec.EXACTLY))
            val liW = ((w - px(56f)) / 2).coerceAtLeast(0)
            for ((iv, tv) in rows) {
                iv.measure(MeasureSpec.makeMeasureSpec(px(24f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(24f), MeasureSpec.EXACTLY))
                if (tv.visibility != GONE) tv.measure(MeasureSpec.makeMeasureSpec((liW - px(29f)).coerceAtLeast(0), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            }
            var h = px(PAD_V * 2)
            if (current != null) {
                if (showCurrent) h += px(CURRENT_H + CURRENT_MARGIN)
                if (showDetails) h += px(24f) * ((rows.count { it.second.visibility != GONE } + 1) / 2)
            } else {
                h += missing.measuredHeight
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            // The padding box (left 0) and content box (1em in, 1.3em down) of ha-card, in this view's coordinates.
            val contentTop = px(PAD_V)
            missing.layout(px(14f), contentTop, px(14f) + missing.measuredWidth, contentTop + missing.measuredHeight)
            val currentTop = contentTop + px(16.8f)
            if (showCurrent) {
                // `.icon.bigger`: 10em square at left 0, `margin-top: -4em` (out of the top; the card clips it).
                icon.layout(0, currentTop - px(56f), px(140f), currentTop - px(56f) + px(140f))
                // The texts take HA's page line-height (1.6), so half its leading sits above each glyph line.
                fun lead(t: TextView) = ((1.6f * t.textSize - (t.paint.fontMetrics.descent - t.paint.fontMetrics.ascent)) / 2f).roundToInt()
                val ty = currentTop + lead(title)
                // `left: 3em` of its own 42 px, or `4em` of 30.8 px on a narrow screen.
                val tx = px(if (narrow) 123.2f else 126f)
                title.layout(tx, ty, tx + title.measuredWidth, ty + title.measuredHeight)
                // `right: 1em` in each text's own em: 56 px and 21 px (+ `margin-right: 7px`), or 42 and 14 px on a
                // narrow screen; `°C` 14 px higher.
                val tr = w - px(if (narrow) 42f else 56f)
                val y8 = currentTop + lead(temp)
                temp.layout(tr - temp.measuredWidth, y8, tr, y8 + temp.measuredHeight)
                val cr = w - px(if (narrow) 14f else 21f) - px(7f)
                val yc = currentTop - px(14f) + lead(tempc)
                tempc.layout(cr - tempc.measuredWidth, yc, cr, yc + tempc.measuredHeight)
            }
            var y = contentTop + if (showCurrent) px(CURRENT_H + CURRENT_MARGIN) else 0
            // ul.variations sits in the content box (1em in) with its own 1em padding; two 50% items a row.
            val liW = (w - px(56f)) / 2
            rows.forEachIndexed { k, (iv, tv) ->
                if (tv.visibility == GONE) return@forEachIndexed
                val left = k % 2 == 0
                val x0 = px(28f) + if (left) 0 else liW
                val rowTop = y + (k / 2) * px(24f)
                val ty = rowTop + (px(24f) - tv.measuredHeight) / 2
                if (left) {
                    iv.layout(x0, rowTop, x0 + px(24f), rowTop + px(24f))
                    // The icon's 5 px margin, then the space the template leaves before the value.
                    val tx = x0 + px(29f) + tv.paint.measureText(" ").roundToInt()
                    tv.layout(tx, ty, tx + tv.measuredWidth, ty + tv.measuredHeight)
                } else {
                    val right = x0 + liW
                    iv.layout(right - px(24f), rowTop, right, rowTop + px(24f))
                    val te = right - px(32f)
                    tv.layout(te - tv.measuredWidth, ty, te, ty + tv.measuredHeight)
                }
            }
        }
    }

    /** One SVG drawn to fit its box (`background-size: contain`, centered). */
    private inner class SvgView : View(ctx.context) {
        var svg: MdSvg? = null
            set(v) { field = v; invalidate() }

        override fun onDraw(canvas: Canvas) {
            val s = svg ?: return
            s.draw(canvas, width.toFloat(), height.toFloat(), context)
        }
    }

    // ha-card { padding: 1.3em 1em } and the current block's padding (1.2em top and bottom) and 3.5em margin.
    private companion object {
        const val PAD_V = 18.2f
        const val CURRENT_H = 33.6f
        const val CURRENT_MARGIN = 49f
        val DAY = mapOf(
            "clear" to "day", "clear-night" to "night", "cloudy" to "cloudy", "fog" to "cloudy", "hail" to "rainy-7",
            "lightning" to "thunder", "lightning-rainy" to "thunder", "partlycloudy" to "cloudy-day-3", "pouring" to "rainy-6",
            "rainy" to "rainy-5", "snowy" to "snowy-6", "snowy-rainy" to "rainy-7", "sunny" to "day", "windy" to "cloudy",
            "windy-variant" to "cloudy-day-3", "exceptional" to "!!",
        )
        val NIGHT = DAY + mapOf("clear" to "night", "sunny" to "night", "partlycloudy" to "cloudy-night-3", "windy-variant" to "cloudy-night-3")
        val DIRECTIONS = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW", "N")
    }
}

/**
 * JavaScript's `toLocaleTimeString()` without a language: the browser's own, and its clock (`6:42:00 AM`, `06:42:00`).
 * Home Assistant's times write the hour with two digits on a 24-hour clock; these languages' own form doesn't.
 */
internal fun browserTimeText(ms: Long): String {
    val tag = HaLocale.browserTag(HaLocale.deviceLocale())
    val intl = HaIntl.of(tag)
    val text = intl.dateFormat(if (intl.amPm) "timeSeconds.h12" else "timeSeconds.h23")?.format(ms, java.util.TimeZone.getDefault()).orEmpty()
    val language = tag.substringBefore('-').lowercase(Locale.ROOT)
    if (language == "bg") return "$text ч."
    return if (!intl.amPm && language in ONE_DIGIT_HOURS && text.isNotEmpty() && Character.digit(text[0], 10) == 0) text.substring(1) else text
}

private val ONE_DIGIT_HOURS = setOf("ca", "cs", "es", "fa", "fi", "he", "hu", "hy", "ja", "sk")

internal object LegacyWeatherCardSpec : CardSpec(
    type = "custom:weather-card",
    build = { LegacyWeatherCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
    optionCheck = {
        // The forecast comes from the entity's `forecast` attribute, which HA no longer sets: Vitro draws what HA draws.
        if (raw.optString("entity").isEmpty()) reasons += "weather-card needs an `entity` (HA shows an error)"
    },
)
