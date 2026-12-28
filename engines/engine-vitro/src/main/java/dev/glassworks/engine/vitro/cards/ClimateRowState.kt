/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.SpannableString
import android.text.Spanned
import android.view.Gravity
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import org.json.JSONObject

/**
 * The end of a climate's, water heater's or humidifier's row (ha-climate-state.ts, ha-humidifier-state.ts, frontend
 * 20261125.5): "**Heating (Heat) - Eco** 21 °C" over "Currently: 19.5 °C", on lines that never wrap.
 */
internal object ClimateRowState {
    /** The two lines: [state] in bold and the [target] after it, and what it's at [now]; null for a line HA leaves out. */
    class Lines(val state: String, val target: String, val now: String?)

    fun of(s: EntityState, humidifier: Boolean, config: JSONObject): Lines {
        if (s.isUnavailable) return Lines("", HaText.ui("state.default.${s.state}"), null)
        fun shown(key: String): String? = s.attributes[key]?.let { HaStateDisplay.attributeValue(s, key, it, config) }
        fun truthy(key: String): String? = (s.attributes[key] as? String)?.ifEmpty { null }
        fun range(low: String, high: String): String? = shown(low)?.let { l -> shown(high)?.let { h -> "$l-$h" } }
        val action = if (humidifier) "action" else "hvac_action"
        val own = HaStateDisplay.formatEntityState(s)
        val state = if (truthy(action) != null && s.state != "off") "${shown(action)} ($own)" else own
        val mode = if (humidifier) "mode" else "preset_mode"
        val also = truthy(mode)?.takeIf { humidifier || it != "none" }?.let { " - " + shown(mode) }.orEmpty()
        val target = if (humidifier) shown("humidity")
            else range("target_temp_low", "target_temp_high") ?: shown("temperature") ?: range("target_humidity_low", "target_humidity_high") ?: shown("humidity")
        val at = if (humidifier) shown("current_humidity") else listOfNotNull(shown("current_temperature"), shown("current_humidity")).joinToString("/ ").ifEmpty { null }
        return Lines(state + also, target.orEmpty(), at)
    }

    fun build(ctx: VitroCardContext, humidifier: Boolean): EntityRowControls.Control {
        val body = ctx.pageSize(PageSize.M)
        val linePx = 1.6f * ctx.pageCssPx(PageSize.M) * ctx.dp
        fun line(color: Int): TextView = textView(ctx, body, color, Inter.REGULAR).apply {
            // `text-align: right`, on a right-to-left page too.
            gravity = Gravity.RIGHT
            maxLines = 1
            val natural = paint.getFontMetricsInt(null)
            if (linePx > natural) setLineSpacing(linePx - natural, 1f)
        }
        val target = line(ctx.cardInk)
        val current = line(ctx.secondaryInk)
        ctx.onColors(target) { target.setTextColor(ctx.cardInk) }
        ctx.onColors(current) { current.setTextColor(ctx.secondaryInk) }
        val bold = VitroFonts.typeface(ctx.context, ctx.pageWeight(PageWeight.BOLD), ctx.scaledSp(body))
        // `.unit { direction: ltr }`.
        fun unit(text: String) = if (pageRtl(target)) "\u2066$text\u2069" else text
        return EntityRowControls.Control(EventEndBox(ctx, target, current, wraps = false), update = { s ->
            val lines = s?.let { of(it, humidifier, ctx.haConfig()) }
            val words = when {
                lines == null -> "…"
                lines.state.isEmpty() -> unit(lines.target)
                // `.unit` is there without a target too, empty, and the space before it stays: "Off" ends a space in. One that
                // Android doesn't leave out at a line's end.
                lines.target.isEmpty() -> lines.state + "\u00A0"
                else -> lines.state + " " + unit(lines.target)
            }
            // hui-generic-entity-row puts a climate's in its `.value { direction: ltr }`, so on a right-to-left page its
            // target still follows its state from the left. A humidifier, one of DOMAINS_INPUT_ROW, has no such wrapper.
            val ltr = !humidifier && pageRtl(target)
            val text = if (ltr) "\u2066$words\u2069" else words
            if (target.text.toString() != text) {
                target.text = SpannableString(text).apply {
                    val start = if (ltr) 1 else 0
                    val end = lines?.state.orEmpty().length
                    if (end > 0) setSpan(MdTypefaceSpan(bold), start, start + end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            val now = lines?.now
            current.visibility = if (now == null) View.GONE else View.VISIBLE
            if (now != null) {
                val word = if (humidifier) HaText.ui("ui.card.humidifier.currently") else HaText.ui("ui.card.climate.currently")
                current.setTextIfChanged("$word: ${unit(now)}")
            }
        })
    }
}
