/* SPDX-License-Identifier: MIT
 *
 * Ported from button-card: custom-cards/button-card, tag v7.1.1. Copyright (c) 2018, Alexandre Garcia.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; Home Assistant's words, names and numbers come from Vitro's own. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10

/** What a button-card writes: its name, its label and the entity's state (`_buildName`, `_buildLabel`, `computeStateDisplay`). */
internal object ButtonCardText {
    /** Whether [raw]'s `show_*` option is on: a blank one replaces button-card's [default] and is off (`_applyConfig`). */
    fun shows(raw: JSONObject, key: String, default: Boolean): Boolean = if (raw.has(key)) truthy(raw.opt(key)) else default

    /**
     * `_buildName`: [configured] (the matching state's `name`, else the card's), or when that's nothing the name Home
     * Assistant ([haConfig]) gives the entity ([HaChange.DEFAULT_NAME_FROM_REGISTRY]).
     */
    fun name(configured: Any?, s: EntityState?, haConfig: JSONObject?): String? = when {
        !truthy(configured) -> s?.let {
            val own = if (HaRelease.has(HaChange.DEFAULT_NAME_FROM_REGISTRY, haConfig)) HaDisplay.deviceEntityName(it.entityId) else null
            (own ?: friendlyName(it))?.let(ButtonCardCompat::decodeText)
        }
        HaEntityName.isStructured(configured) -> structured(configured!!, s)
        else -> literal(configured)
    }

    /** `_formatEntityName`: the name picker's parts. Text alone needs no entity; anything else reads its registries. */
    private fun structured(name: Any, s: EntityState?): String? {
        val parts = if (name is JSONArray) List(name.length()) { name.opt(it) } else listOf(name)
        val textOnly = parts.isNotEmpty() && parts.all { (it as? JSONObject)?.opt("type") == "text" }
        if (s == null && !textOnly) return null
        // An empty list names nothing: Home Assistant joins no parts.
        return HaEntityName.format(name, s?.entityId, s?.let { friendlyName(it) })?.let(::literal)?.ifEmpty { null }
    }

    private fun friendlyName(s: EntityState): String? =
        ((s.attributes["friendly_name"] as? String) ?: s.entityId.substringAfter('.').replace('_', ' ')).ifEmpty { null }

    /** `_buildLabel`: any value but an object, which JavaScript would write as `[object Object]`. */
    fun label(configured: Any?): String? = configured?.takeIf { truthy(it) && it !is JSONObject }?.let(::literal)

    private fun literal(v: Any?): String = ButtonCardCompat.decodeText(ButtonCardJs.literal(jsString(v)))

    fun truthy(v: Any?): Boolean = when (v) {
        null, JSONObject.NULL -> false
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty()
        else -> true
    }

    /** `computeStateDisplay` as button-card has it: [cfg]'s `units`, `show_units` and `numeric_precision`. Null writes nothing. */
    fun state(s: EntityState, cfg: JSONObject): String? {
        if (s.state == "unknown" || s.state == "unavailable") return HaText.ui("state.default.${s.state}")
        if (s.unit != null || truthy(s.attributes["state_class"])) return numeric(s, cfg)
        return when {
            s.domain in DATES || (s.domain == "sensor" && s.deviceClass == "timestamp") -> s.plainState()
            s.domain in NUMBERS -> number(s, cfg)
            s.domain == "update" -> update(s)
            // Its own list of what's a date or a number is older than Home Assistant's: the rest is a word.
            else -> HaDisplay.stateLabel(s) ?: if (s.isTimestampState || s.numericDisplay) s.state else s.plainState()
        }
    }

    private fun numeric(s: EntityState, cfg: JSONObject): String {
        if (s.deviceClass == "duration") MS_PER[s.unit]?.let { return duration(parseFloat(s.state) * it) }
        if (s.deviceClass == "monetary") money(s, cfg)?.let { return it }
        val unit = if (!shows(cfg, "show_units", true)) null else cfg.opt("units")?.takeIf(::truthy)?.let(::jsString) ?: s.unit
        return number(s, cfg) + when (unit) {
            null -> ""
            "%" -> blankBeforePercent() + "%"
            else -> " $unit"
        }
    }

    /** `formatNumber` with `style: "currency"`: at least two decimals, unless the precision says. Null for a unit that isn't a currency. */
    private fun money(s: EntityState, cfg: JSONObject): String? {
        val value = HaFormat.jsNumber(s.state)?.takeIf { it.isFinite() } ?: return s.state
        val locale = numbers() ?: return s.state
        val options = options(s, cfg)
        val min = options?.minimumFractionDigits ?: 2
        val max = options?.maximumFractionDigits ?: 2
        // `Intl` refuses the pair, and button-card falls back to a number.
        if (min > max) return null
        val code = cfg.opt("units")?.takeIf(::truthy)?.let(::jsString) ?: s.unit ?: return null
        // Its sign, symbol and their places; the digits are the card's.
        val currency = HaFormat.formatCurrency(value, code, locale) ?: return null
        return currency.replace(DIGITS, Regex.escapeReplacement(HaFormat.formatNumber(abs(value), locale, HaFormat.NumberOptions(min, max))))
    }

    /** From the first digit to the last. */
    private val DIGITS = Regex("""\p{Nd}(?:.*\p{Nd})?""")

    /**
     * The user's number format as button-card knows them (`numberFormatToLocale`), or null for `none`, which leaves a
     * state's text as it is. `quote_decimal` came later: it's the language's.
     */
    private fun numbers(): FrontendLocale? = HaLocale.current.let {
        when (it.numberFormat) {
            "none" -> null
            "quote_decimal" -> it.copy(numberFormat = "language")
            else -> it
        }
    }

    /** The card's `numeric_precision`, a blank one included, else the entity's own. */
    private fun precision(s: EntityState, cfg: JSONObject): Int? =
        if (!cfg.has("numeric_precision")) HaDisplay.displayPrecision(s.entityId)
        else HaFormat.jsNumber(jsString(cfg.opt("numeric_precision")))?.takeIf { cfg.opt("numeric_precision") != JSONObject.NULL && it.isFinite() }?.toInt()?.coerceIn(0, 20)

    /** `formatNumber` with `getNumberFormatOptions`: text that isn't a number stays as it is. */
    private fun number(s: EntityState, cfg: JSONObject): String =
        numbers()?.let { HaFormat.formatNumber(s.state, it, options(s, cfg)) } ?: s.state

    /** `getNumberFormatOptions`. */
    private fun options(s: EntityState, cfg: JSONObject): HaFormat.NumberOptions? {
        val step = (s.attributes["step"] as? Number)?.toDouble()
        val value = HaFormat.jsNumber(s.state)
        val digits = precision(s, cfg)
        return when {
            digits != null -> HaFormat.NumberOptions(digits, digits)
            step == null -> null
            whole(step) && value != null && whole(value) -> HaFormat.NumberOptions(maximumFractionDigits = 0)
            step > 0 -> HaFormat.NumberOptions(maximumFractionDigits = ceil(log10(1 / step)).toInt().coerceIn(0, 20))
            else -> null
        }
    }

    private fun whole(d: Double) = d.isFinite() && d == floor(d)

    /** button-card's own list, with Czech as `cz`: Home Assistant says `cs`, so it gets none. A plain space. */
    private fun blankBeforePercent(): String = if (HaLocale.current.language in setOf("de", "fi", "fr", "sk", "sv")) " " else ""

    /** `millisecondsToDuration`: `1:05:00`, `5:00`, `42`, `1.250`; nothing, a negative and no number are `0`. */
    internal fun duration(ms: Double): String {
        if (!ms.isFinite() || ms < 0) return "0"
        val h = floor(ms / 1000 / 3600).toLong()
        val m = floor(ms / 1000 % 3600 / 60).toInt()
        val sec = floor(ms / 1000 % 3600 % 60).toInt()
        val milli = floor(ms % 1000).toInt()
        fun pad(n: Int, to: Int = 2) = n.toString().padStart(to, '0')
        return when {
            h > 0 -> "$h:${pad(m)}:${pad(sec)}"
            m > 0 -> "$m:${pad(sec)}"
            sec > 0 || milli > 0 -> "$sec${if (milli > 0) ".${pad(milli, 3)}" else ""}"
            else -> "0"
        }
    }

    private fun parseFloat(s: String): Double = AutoEntitiesFilter.jsParseFloat(s)

    private fun update(s: EntityState): String? {
        val latest = s.attributes["latest_version"]?.toString()
        val progress = s.attributes["in_progress"]
        if (s.state == "on") {
            if (progress is Number && (((s.attributes["supported_features"] as? Number)?.toInt() ?: 0) and UPDATE_PROGRESS) != 0) {
                return HaText.ui("ui.card.update.installing_with_progress", "progress" to jsString(progress))
            }
            return if (truthy(progress)) HaText.ui("ui.card.update.installing") else latest
        }
        return if (s.attributes["skipped_version"]?.toString() == latest) latest ?: HaText.ui("state.default.unavailable")
        else HaText.ui("ui.card.update.up_to_date")
    }

    private val DATES = setOf("datetime", "date", "input_datetime", "time", "button", "event", "input_button", "scene", "stt", "tts")
    private val NUMBERS = setOf("counter", "number", "input_number")
    /** `UNIT_TO_MILLISECOND_CONVERT`. */
    private val MS_PER = mapOf("ms" to 1.0, "s" to 1000.0, "min" to 60_000.0, "h" to 3_600_000.0, "d" to 86_400_000.0)
    /** `UPDATE_SUPPORT_PROGRESS`. */
    private const val UPDATE_PROGRESS = 4
}
