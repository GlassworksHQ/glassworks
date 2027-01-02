/* SPDX-License-Identifier: MIT
 *
 * Ported from button-card: custom-cards/button-card, tag v7.1.1. Copyright (c) 2018, Alexandre Garcia.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin; only which option a render uses and what it makes of a script's value, never the script itself. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONArray
import org.json.JSONObject

/** What a script gave, as `button-card.js` says it: [text] null for `undefined` and `null`. [falsy]: JavaScript takes it for nothing. */
internal data class ScriptValue(val text: String?, val falsy: Boolean, val undefined: Boolean)

/**
 * The options of a button-card whose JavaScript Vitro runs ([ButtonCardScripts]): its texts (`name`, `label`, `state_display`, a text in
 * `custom_fields`), its `icon`, and the colors in its `styles`. Any other `[[[ ]]]` still makes it a web card. That includes one under
 * `state:`, and `color:`, which button-card writes into the card as it stands.
 */
internal class ButtonCardPlaces private constructor(private val raw: JSONObject, val all: List<Place>) {
    enum class Kind { NAME, LABEL, STATE, ICON, FIELD, COLOR }

    /** One script. [at]: the way to it in the config. [part], [field] and [property]: a color's style list, custom field and key. */
    class Place(val kind: Kind, val at: List<Any>, val source: String, val part: String? = null, val field: String? = null, val property: String = "")

    /**
     * The card while its scripts haven't answered yet: an icon of its entity's and its name, its state and colors as without a script. A text only the
     * script knows is an empty line, so the others keep their places.
     */
    val meanwhile: JSONObject by lazy {
        withoutScripts(raw).also { o ->
            for (p in all) when (p.kind) {
                Kind.LABEL -> o.put("label", LINE)
                Kind.NAME -> if (!truthy(raw.opt("entity"))) o.put("name", LINE)
                Kind.FIELD -> o.optJSONObject("custom_fields")?.put(p.at[1] as String, LINE)
                else -> {}
            }
        }
    }

    /**
     * The scripts a render runs while [state] is the matching entry of `state:`. button-card works an option out when it uses it, so
     * an error in one it doesn't use never shows.
     */
    fun used(state: JSONObject?): List<Place> = all.filter { p ->
        when (p.kind) {
            Kind.NAME -> raw.opt("show_name") != false && !truthy(state?.opt("name"))
            Kind.LABEL -> ButtonCardText.shows(raw, "show_label", false) && !truthy(state?.opt("label"))
            Kind.STATE -> ButtonCardText.shows(raw, "show_state", false) && !truthy(state?.opt("state_display"))
            Kind.ICON -> ButtonCardText.shows(raw, "show_icon", true) && !truthy(state?.opt("icon"))
            // `_buildCustomFields` works the card's own out first, then the state's over them.
            Kind.FIELD -> true
            // So do the custom fields' styles. The other lists are merged first: only what's left of a key is worked out.
            Kind.COLOR -> p.field != null || p === last(p) && !holds(state?.optJSONObject("styles")?.optJSONArray(p.part!!), p.property)
        }
    }

    private fun last(p: Place) = all.last { it.kind == Kind.COLOR && it.field == null && it.part == p.part && it.property == p.property }
        .takeUnless { holds(raw.optJSONObject("styles")?.optJSONArray(p.part!!), p.property, after = it.at[2] as Int) }

    private fun holds(list: JSONArray?, property: String, after: Int = -1): Boolean =
        list != null && (after + 1 until list.length()).any { list.optJSONObject(it)?.has(property) == true }

    /** The card as [values] make it. A script without a value has none: its option is as if it weren't there. */
    fun with(values: Map<Place, ScriptValue>): JSONObject {
        val out = Copy(raw)
        for (p in all) {
            val v = values[p]
            // A style of `null` takes what an earlier line says with it, and button-card's own ([ButtonCardCss.drops]), as Lit's `styleMap` does.
            val text: Any? = v?.text?.takeUnless { v.falsy && p.kind != Kind.FIELD && p.kind != Kind.COLOR }
            out.set(p.at, text ?: if (p.kind == Kind.COLOR) JSONObject.NULL else null)
            if (v == null || !v.falsy) continue
            // Nothing for a name is no name, where a card without one shows its entity's. The same for the state.
            if (p.kind == Kind.NAME) out.set(listOf("show_name"), false)
            if (p.kind == Kind.STATE && !v.undefined) out.set(listOf("show_state"), false)
        }
        return out.top
    }

    /** [from] with other values, sharing all that stays: a dashboard's config is never changed. */
    private class Copy(from: JSONObject) {
        val top = shallow(from) as JSONObject
        private val own = HashMap<List<Any>, Any>()

        fun set(at: List<Any>, value: Any?) {
            var o: Any = top
            for (i in 1 until at.size) {
                val holder = o
                o = own.getOrPut(at.subList(0, i)) { shallow(get(holder, at[i - 1])).also { put(holder, at[i - 1], it) } }
            }
            put(o, at.last(), value)
        }

        private fun get(o: Any, key: Any): Any = if (o is JSONArray) o.get(key as Int) else (o as JSONObject).get(key as String)
        private fun put(o: Any, key: Any, value: Any?) { if (o is JSONArray) o.put(key as Int, value) else (o as JSONObject).put(key as String, value) }

        private fun shallow(o: Any): Any =
            if (o is JSONArray) JSONArray().also { a -> for (i in 0 until o.length()) a.put(o.opt(i)) }
            else JSONObject().also { j -> (o as JSONObject).keys().forEach { k -> j.put(k, o.opt(k)) } }
    }

    companion object {
        private fun truthy(v: Any?) = ButtonCardText.truthy(v)

        /** The style lists Vitro draws, whose colors may be scripts. */
        private val PARTS = setOf("card", "grid", "name", "state", "label", "icon", "entity_picture", "img_cell")
        private val COLORS = setOf("color", "background-color", "background", "border-color")
        private val TEXTS = mapOf("name" to Kind.NAME, "label" to Kind.LABEL, "state_display" to Kind.STATE, "icon" to Kind.ICON)

        /** [raw]'s scripts Vitro runs, or null when one of them it doesn't, or the card has none. */
        fun of(raw: JSONObject): ButtonCardPlaces? {
            val all = find(raw)
            return if (all.isEmpty() || all.size != ButtonCardJs.paths(raw).size) null else ButtonCardPlaces(raw, all)
        }

        /** A line with nothing on it. */
        private const val LINE = "\u00A0"

        /** What of a card is only drawn. */
        private val DRAWN = setOf("name", "label", "state_display", "icon", "entity_picture", "units", "custom_fields", "styles")

        /** And what else can't change what a tap does, or whether it does anything. */
        private val HARMLESS = DRAWN - "styles" + setOf("color", "size", "aspect_ratio", "layout", "rotate", "tooltip",
            "numeric_precision", "card_size", "color_type", "show_name", "show_state", "show_icon", "show_label", "show_units", "show_entity_picture",
            "show_last_changed", "show_live_stream", "show_ripple", "update_timer", "group_expand")

        /**
         * [raw] as it's drawn when nothing runs its scripts: a part that's only drawn is as if it weren't there, for what a script says is
         * never shown. All else stays, a lock and a question before an action above all.
         */
        fun withoutScripts(raw: JSONObject): JSONObject {
            if (ButtonCardJs.paths(raw).isEmpty()) return raw
            val out = JSONObject()
            for (k in raw.keys()) {
                val v = raw.opt(k)
                val kept = if (k in DRAWN) strip(v) else if (k == "state" && v is JSONArray) JSONArray().also { a -> for (i in 0 until v.length()) a.put(entry(v.opt(i))) } else v
                kept?.let { out.put(k, it) }
            }
            return out
        }

        /** An entry of `state:`, without what it draws from a script. */
        private fun entry(v: Any?): Any? = if (v !is JSONObject) v else JSONObject().also { o ->
            for (k in v.keys()) (if (k in DRAWN) strip(v.opt(k)) else v.opt(k))?.let { o.put(k, it) }
        }

        /**
         * Whether a script nobody runs here decides what a tap on the card does, or whether it does anything: its lock, `hidden`, an action
         * or its `confirmation`, the spinner over it, a look that lets no touch through, and any option not known to be harmless. Then nothing
         * may run.
         */
        fun decidesActions(raw: JSONObject): Boolean = raw.keys().asSequence().any { k ->
            val v = raw.opt(k)
            when (k) {
                "styles" -> blocks(v)
                // Which entry counts may be a script's word too, and with it that entry's look.
                "state" -> v !is JSONArray && scripted(k, v) || v is JSONArray && (0 until v.length()).any { i ->
                    (v.opt(i) as? JSONObject)?.let { e -> e.keys().asSequence().any { key -> if (key == "styles") blocks(e.opt(key)) else key !in IN_A_STATE && scripted("state", e.opt(key)) } } ?: scripted(k, v.opt(i))
                }
                else -> k !in HARMLESS && scripted(k, v)
            }
        }

        private fun scripted(key: String, v: Any?) = ButtonCardJs.paths(JSONObject().put(key, v)).isNotEmpty()

        /** What of an entry of `state:` only draws. */
        private val IN_A_STATE = DRAWN - "styles" + setOf("color", "rotate", "tooltip")

        /** The parts that lie over the card or are it: a style of theirs may take its touch away or its room. */
        private val SOLID = setOf("card", "lock", "spinner")

        /** What a style of those changes and no more than that. */
        private val LOOKS = Regex("color|background(-.*)?|border(-.*)?|box-shadow|opacity|font(-.*)?|text-.*|letter-spacing|line-height|white-space")

        private fun blocks(styles: Any?): Boolean {
            if (styles !is JSONObject) return scripted("styles", styles)
            return SOLID.any { part ->
                val list = styles.opt(part)
                if (list !is JSONArray) scripted("styles", list) else (0 until list.length()).any { i ->
                    val line = list.opt(i)
                    if (line !is JSONObject) scripted("styles", line) else line.keys().asSequence().any { !LOOKS.matches(it) && scripted("styles", line.opt(it)) }
                }
            }
        }

        private fun strip(v: Any?): Any? = when (v) {
            is String -> v.takeUnless(ButtonCardJs::isJs)
            is JSONObject -> JSONObject().also { o -> v.keys().forEach { k -> strip(v.opt(k))?.let { o.put(k, it) } } }
            is JSONArray -> JSONArray().also { a -> for (i in 0 until v.length()) strip(v.opt(i))?.let(a::put) }
            else -> v
        }

        private fun find(raw: JSONObject): List<Place> {
            // These decide when the card runs its scripts again, which Vitro doesn't follow yet: a timer's card does each second.
            if (truthy(raw.opt("update_timer")) || truthy(raw.opt("group_expand")) || ((raw.opt("entity") as? String)?.let(ButtonCardJs::literal)?.startsWith("timer.") == true)) return emptyList()
            val out = ArrayList<Place>()
            fun add(kind: Kind, at: List<Any>, v: Any?, part: String? = null, field: String? = null) {
                if (v is String && ButtonCardJs.isJs(v)) out += Place(kind, at, ButtonCardJs.source(v), part, field, at.last() as? String ?: "")
            }
            for ((key, kind) in TEXTS) add(kind, listOf(key), raw.opt(key))
            raw.optJSONObject("custom_fields")?.let { f -> for (k in f.keys()) add(Kind.FIELD, listOf("custom_fields", k), f.opt(k)) }
            val styles = raw.optJSONObject("styles") ?: return out
            fun colors(list: Any?, at: List<Any>, part: String, field: String? = null) {
                if (list !is JSONArray) return
                for (i in 0 until list.length()) list.optJSONObject(i)?.let { line -> for (k in line.keys()) if (k in COLORS) add(Kind.COLOR, at + i + k, line.opt(k), part, field) }
            }
            for (part in PARTS) colors(styles.opt(part), listOf("styles", part), part)
            styles.optJSONObject("custom_fields")?.let { f -> for (k in f.keys()) colors(f.opt(k), listOf("styles", "custom_fields", k), "custom_field", k) }
            return out
        }
    }
}
