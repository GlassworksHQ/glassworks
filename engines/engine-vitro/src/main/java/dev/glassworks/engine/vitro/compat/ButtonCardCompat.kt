/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.cards.ButtonCardCss
import dev.glassworks.engine.vitro.cards.ButtonCardJs
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.cards.ButtonCardTemplates
import dev.glassworks.engine.vitro.cards.CssGridSpec
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.i18n.Catalog
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val T = Catalog("vitro")

/**
 * Which `custom:button-card` configs Vitro draws natively. Its JavaScript templates (`[[[ … ]]]`) go to an island on
 * purpose, as do cards inside `custom_fields`, HTML in its texts and anything in [VitroSupport]'s button-card lists it
 * doesn't draw. The config reaching here has its `button_card_templates` merged already
 * ([ButtonCardTemplates.expandDashboard]): a `template:` left in it is one the dashboard doesn't define.
 */
internal object ButtonCardCompat {
    fun check(raw: JSONObject, reasons: MutableSet<String>, notes: MutableSet<String>, hasTemplateUrls: Boolean = false) {
        raw.opt("template")?.takeIf { it != JSONObject.NULL && it != "" && it != false }?.let {
            reasons += if (hasTemplateUrls) {
                T("vitro.fallback.buttonCardTemplatesUrl")
            } else {
                "button-card `template:` names a template that isn't in the dashboard's `button_card_templates`"
            }
        }
        val js = ButtonCardJs.forBrowser(raw)
        if (js.isNotEmpty()) {
            // Only the top-level option holding each one, and only a name button-card reads: never a value or a key
            // the dashboard made up.
            val options = js.map { optionName(it) }.distinct()
            reasons += "button-card JavaScript templates (`[[[ ]]]`) in " + options.take(3).joinToString(", ") { "`$it`" } +
                (if (options.size > 3) " and ${options.size - 3} more" else "")
        }
        ButtonCardJs.forcedVariables(raw).takeIf { it.isNotEmpty() }?.let { v ->
            reasons += "button-card `variables` with `force_eval` (${v.size})"
        }
        for ((key, what) in VitroSupport.BUTTON_CARD_UNSUPPORTED_OPTIONS) {
            if (!raw.has(key)) continue
            val v = raw.opt(key)
            val on = when {
                key.endsWith("_action") -> actionDoesSomething(v)
                else -> truthy(v)
            }
            if (on) reasons += "button-card `$key:` ($what) isn't drawn natively"
        }
        for ((key, why) in VitroSupport.BUTTON_CARD_IGNORED_OPTIONS) {
            if (key == "tooltip" && truthy(raw.opt(key))) notes += "button-card `tooltip:` is ignored: $why"
        }
        checkTimer(raw, reasons)
        checkLayout(raw, reasons)
        checkTexts(raw, null, reasons)
        checkActions(raw, reasons)
        checkLock(raw, reasons)
        checkCustomFields(raw, "custom_fields", reasons)
        checkWrappedTexts(raw, reasons)
        checkRotatingRoundedCell(raw, reasons)
        val states = raw.opt("state")
        val cardStyles = withStates(raw)
        val fields = cardStyles.mapNotNull { it.optJSONObject("custom_fields") }
        checkStyles(raw.opt("styles"), "styles", fields, reasons, notes)
        if (placesGradient(raw)) {
            reasons += sets("styles.card", ButtonCardCss.notDrawn("background-size"))
        }
        if (states != null && states != JSONObject.NULL) {
            if (states !is JSONArray) {
                reasons += "button-card `state:` isn't a list"
            } else {
                for (i in 0 until states.length()) {
                    val s = states.optJSONObject(i) ?: continue
                    val op = (s.opt("operator") as? String).orEmpty()
                    if (truthy(s.opt("tooltip"))) {
                        notes += "button-card `state[$i].tooltip` is ignored: ${VitroSupport.BUTTON_CARD_IGNORED_OPTIONS["tooltip"]}"
                    }
                    // `_getSpinner` reads the state's own before the card's. JavaScript is reported above.
                    if (truthy(s.opt("spinner")) && (s.opt("spinner") as? String)?.let(ButtonCardJs::isJs) != true) {
                        reasons += "button-card `state[$i].spinner` (the spinner overlay) isn't drawn natively"
                    }
                    if (op == "template") {
                        // JavaScript is reported above. Any other text matches every state in button-card.
                        if (truthy(s.opt("value")) && (s.opt("value") as? String)?.let(ButtonCardJs::isJs) != true) {
                            reasons += "button-card `state[$i].operator: template` without JavaScript isn't run natively"
                        }
                        continue
                    }
                    if (op.isNotEmpty() && op !in STATE_OPERATORS) reasons += "button-card `state[$i].operator` isn't one it knows"
                    checkTexts(s, "state[$i].", reasons)
                    checkCustomFields(s, "state[$i].custom_fields", reasons)
                    checkStyles(s.opt("styles"), "state[$i].styles", fields, reasons, notes)
                    if (s.has("entity_picture")) checkPicture(s.opt("entity_picture"), "state[$i].entity_picture", reasons)
                }
            }
        }
    }

    private fun withStates(raw: JSONObject) = listOf(raw) + raw.optJSONArray("state")?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty()

    /** Whether the card's background is a gradient its styles also size or place ([ButtonCardCss.placesGradient]). */
    fun placesGradient(raw: JSONObject): Boolean =
        ButtonCardCss.placesGradient(withStates(raw).flatMap { ButtonCardCss.declarations(it.optJSONObject("styles")?.opt("card")).orEmpty() })

    /**
     * The button-card option a JavaScript path starts with (`styles.card[0].color` is `styles`), or "an option" for a
     * key button-card doesn't read: diagnostics name options, never the dashboard's own keys or values.
     */
    private fun optionName(path: String): String {
        val top = path.substringBefore('.').substringBefore('[')
        return if (top in KNOWN_OPTIONS) top else "an option"
    }

    private val KNOWN_OPTIONS = setOf(
        "entity", "name", "icon", "color", "color_type", "size", "aspect_ratio", "layout", "label", "state_display",
        "entity_picture", "units", "numeric_precision", "styles", "state", "custom_fields", "tap_action", "hold_action",
        "double_tap_action", "press_action", "release_action", "icon_tap_action", "icon_hold_action",
        "icon_double_tap_action", "icon_press_action", "icon_release_action", "lock", "hidden", "rotate", "spinner",
        "tooltip", "confirmation", "protect", "update_timer", "extra_styles", "show_name", "show_state", "show_icon",
        "show_label", "show_units", "show_entity_picture", "show_last_changed", "show_live_stream", "show_ripple",
        "card_size", "section_mode", "group_expand", "triggers_update", "variables", "template",
    )

    private val STATE_OPERATORS = setOf("==", "<=", "<", ">=", ">", "!=", "regex", "template", "default")

    /**
     * A timer's state: button-card counts it down every second (`_buildStateString`: `secondsToDuration` of the time
     * remaining, with "(Paused)" after it while paused), which the native card doesn't draw. Only when the card shows
     * its state and no `state_display` of its own replaces it.
     */
    private fun checkTimer(raw: JSONObject, reasons: MutableSet<String>) {
        val entity = raw.opt("entity") as? String ?: return
        if (entity.substringBefore('.') != "timer" || !truthy(raw.opt("show_state"))) return
        if ((raw.opt("state_display") as? String)?.isNotEmpty() == true) return
        reasons += "button-card `show_state:` on a timer (its countdown) isn't drawn natively"
    }

    private fun checkLayout(raw: JSONObject, reasons: MutableSet<String>) {
        raw.opt("layout")?.takeIf { it != JSONObject.NULL }?.let { l ->
            if (l !is String || l !in VitroSupport.BUTTON_CARD_LAYOUTS) reasons += "button-card `layout:` isn't one Vitro draws natively"
        }
        raw.opt("aspect_ratio")?.takeIf { it != JSONObject.NULL && it != "" }?.let { a ->
            if (aspectRatio(a) == null) reasons += "button-card `aspect_ratio:` isn't one Vitro reads"
        }
        raw.opt("size")?.takeIf { it != JSONObject.NULL }?.let { s ->
            if (s !is String || ButtonCardCss.length(s, auto = true) == null) reasons += "button-card `size:` isn't a length Vitro reads"
        }
        if (raw.has("entity_picture")) checkPicture(raw.opt("entity_picture"), "entity_picture", reasons)
    }

    /** `aspect_ratio`, as `calc(100% / (<it>))` reads it: a number, or `a/b`. */
    fun aspectRatio(v: Any?): Float? {
        if (v is Number) return v.toFloat().takeIf { it > 0f }
        val s = (v as? String)?.trim() ?: return null
        s.toFloatOrNull()?.let { return it.takeIf { r -> r > 0f } }
        val parts = s.split('/')
        if (parts.size != 2) return null
        val a = parts[0].trim().toFloatOrNull() ?: return null
        val b = parts[1].trim().toFloatOrNull() ?: return null
        return (a / b).takeIf { b > 0f && it > 0f && it.isFinite() }
    }

    private fun checkPicture(v: Any?, where: String, reasons: MutableSet<String>) {
        val s = v as? String ?: return
        if (s.startsWith("media-source://")) reasons += "button-card `$where` from the media browser isn't drawn natively"
    }

    /** Names, labels and states show as HTML in button-card (`unsafeHTML`): text only is drawn natively. */
    private fun checkTexts(o: JSONObject, prefix: String?, reasons: MutableSet<String>) {
        for (k in listOf("name", "label", "state_display")) {
            // The name picker's `text` parts, one or a list, go into the same HTML.
            val parts = o.opt(k).let { v -> if (v is JSONArray && k == "name") List(v.length()) { v.opt(it) } else listOf(v) }
            val texts = parts.map { if (it is JSONObject && k == "name") it.opt("text") else it }.filterIsInstance<String>()
            if (texts.any { !ButtonCardJs.isJs(it) && isHtml(it) }) reasons += "button-card `${prefix.orEmpty()}$k` holds HTML"
        }
    }

    private val TAG = Regex("""<[a-zA-Z/!]""")
    private val ENTITY_REF = Regex("""&(#[0-9]+|#[xX][0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp|deg);""")

    /**
     * A character reference a browser reads and Vitro doesn't ([decodeEntity]): another name, or one without its semicolon,
     * which HTML allows for numbers and the 106 oldest names. `bubbleName` in native-options.json and the site's checker
     * (vitroButtonCard.ts) have the same.
     */
    private val UNREAD_REF = Regex(
        "&(?!(?:amp|lt|gt|quot|apos|nbsp|deg|#[0-9]+|#[xX][0-9a-fA-F]+);)(?:[a-zA-Z][a-zA-Z0-9]*;|#[0-9]|#[xX][0-9a-fA-F]|" +
            "[AEIOUYaeiouy]acute|[AEIOUaeiou](?:circ|grave)|[AEIOUaeiouy]uml|[ANOano]tilde|[Aa]ring|[Cc]cedil|[Oo]slash|AElig|aelig|ETH|eth|THORN|thorn|szlig|" +
            "AMP|COPY|GT|LT|QUOT|REG|acute|amp|brvbar|cedil|cent|copy|curren|deg|divide|frac(?:12|14|34)|gt|iexcl|iquest|" +
            "laquo|lt|macr|micro|middot|nbsp|not|ord[fm]|para|plusmn|pound|quot|raquo|reg|sect|shy|sup[123]|times|uml|yen)",
    )

    /** HTML the browser would parse: a tag, or a character reference Vitro doesn't decode. */
    fun isHtml(s: String): Boolean = TAG.containsMatchIn(s) || UNREAD_REF.containsMatchIn(s) ||
        ENTITY_REF.findAll(s).any { decodeEntity(it.value) == null }

    /** `&amp;`, `&lt;`, `&gt;`, `&quot;`, `&#39;`, `&nbsp;` and numeric references, as the browser decodes them; null for any other. */
    fun decodeEntity(ref: String): String? {
        val body = ref.removePrefix("&").removeSuffix(";")
        return when {
            body.startsWith("#x", ignoreCase = true) -> character(body.substring(2).toIntOrNull(16))
            body.startsWith("#") -> character(body.substring(1).toIntOrNull())
            else -> mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "deg" to "°")[body]
        }
    }

    /** The character a browser shows for the number [code], Windows' own for 128 to 159; null for 0, half a surrogate pair, one past U+10FFFF or too long to read. */
    private fun character(code: Int?): String? = when (code) {
        in 0x80..0x9F -> String(byteArrayOf(code!!.toByte()), charset("windows-1252")).takeIf { it != REPLACEMENT } ?: code.toChar().toString()
        in 1..0xD7FF, in 0xE000..Character.MAX_CODE_POINT -> String(Character.toChars(code!!))
        else -> null
    }

    /** What a browser shows for a number no character has. */
    private const val REPLACEMENT = "\uFFFD"

    /** A reference to no character stays as it's written. */
    fun decodeText(s: String): String = ENTITY_REF.replace(s) { m -> decodeEntity(m.value) ?: m.value }

    /** A Bubble card's own name, where one shows as a browser shows it. */
    fun decodeName(s: String): String = ENTITY_REF.replace(s) { m -> decodeEntity(m.value) ?: REPLACEMENT }

    private fun checkCustomFields(o: JSONObject, where: String, reasons: MutableSet<String>) {
        val fields = o.optJSONObject("custom_fields") ?: return
        for (k in fields.keys()) {
            when (val v = fields.opt(k)) {
                is JSONObject -> if (v.has("card")) reasons += "button-card `$where` holds a card" else reasons += "button-card `$where` holds something other than text"
                is String -> if (!ButtonCardJs.isJs(v) && isHtml(v)) reasons += "button-card `$where` holds HTML"
                is JSONArray -> reasons += "button-card `$where` holds something other than text"
            }
            if (!CssGridSpec.IDENT.matches(k)) reasons += "button-card `$where` has a field name that isn't a grid area name"
        }
    }

    private fun checkActions(raw: JSONObject, reasons: MutableSet<String>) {
        for (key in listOf("tap_action", "hold_action", "double_tap_action")) {
            val a = raw.opt(key) as? JSONObject ?: continue
            val type = a.text("action").orEmpty()
            if (type.isEmpty() || type == "none") continue
            if (type !in VitroSupport.BUTTON_CARD_ACTIONS) reasons += "button-card `$key` has an action type Vitro doesn't run natively"
            for ((f, what) in VitroSupport.BUTTON_CARD_UNSUPPORTED_ACTION_FIELDS) {
                if (a.has(f) && truthy(a.opt(f))) reasons += "button-card `$key.$f` ($what) isn't run natively"
            }
            if ((a.opt("confirmation") as? JSONObject)?.has("exemptions") == true) {
                reasons += "button-card `$key.confirmation.exemptions` isn't run natively"
            }
        }
        if ((raw.opt("confirmation") as? JSONObject)?.has("exemptions") == true) {
            reasons += "button-card `confirmation.exemptions` isn't run natively"
        }
    }

    private fun checkLock(raw: JSONObject, reasons: MutableSet<String>) {
        val lock = raw.optJSONObject("lock") ?: return
        val unlock = lock.optString("unlock", "tap")
        if (unlock !in setOf("tap", "hold", "double_tap")) reasons += "button-card `lock.unlock` isn't a gesture Vitro runs natively"
    }

    /** Every style part and declaration: one Vitro doesn't draw is a reason, with where it is. */
    private fun checkStyles(styles: Any?, where: String, rendered: List<JSONObject>, reasons: MutableSet<String>, notes: MutableSet<String>) {
        // A list or string has no named parts. Only a displayed field's own style list is spread.
        if (styles !is JSONObject) return
        for (part in styles.keys()) {
            if (part !in VitroSupport.BUTTON_CARD_STYLE_PARTS) continue // button-card never reads it
            if (part == "tooltip" || part == "spinner") {
                // _cardHtml always spreads both even without tooltip:/spinner:, throwing on a non-list value.
                checkList(styles.opt(part), part, "$where.$part", reasons, notes, checkDecls = false)
                continue
            }
            if (part == "custom_fields") {
                val fields = styles.optJSONObject(part) ?: continue
                // A field's name is the dashboard's own text: never in a reason.
                for (f in fields.keys()) if (rendered.any { !it.isNull(f) }) {
                    checkList(fields.opt(f), "custom_field", "$where.custom_fields", reasons, notes)
                }
                continue
            }
            checkList(styles.opt(part), part, "$where.$part", reasons, notes)
        }
    }

    /**
     * A text over several lines that `text-align: justify` stretches, or in a `display: flex` box, which sits at the
     * start while it fits on one line: Vitro draws neither. Each look is checked as a render merges it, the card's own and each state's.
     */
    private fun checkWrappedTexts(raw: JSONObject, reasons: MutableSet<String>) {
        val states = (raw.opt("state") as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty()
        for (state in listOf(null) + states) {
            fun Map<String, ButtonCardCss.Decl>.word(name: String) = get(name)?.value?.trim()?.lowercase(Locale.ROOT)
            fun Map<String, ButtonCardCss.Decl>.align() = word("text-align")?.takeIf { it !in setOf("inherit", "unset", "revert") }
            val grid = ButtonCardCss.part(raw, state, "grid").align()
            val fields = listOf(raw, state).flatMap { it?.optJSONObject("styles")?.optJSONObject("custom_fields")?.keys()?.asSequence()?.toList().orEmpty() }.distinct()
            val texts = listOf("name", "state", "label").map { it to ButtonCardCss.part(raw, state, it) } +
                fields.map { "custom_fields" to ButtonCardCss.part(raw, state, "custom_fields", it) }
            for ((part, decls) in texts) {
                if ((decls.word("white-space") ?: "nowrap") in setOf("nowrap", "pre")) continue
                if ((decls.align() ?: grid) == "justify") reasons += "button-card `styles.$part` justifies a text that wraps, which Vitro doesn't draw natively"
                if (decls.word("display") in setOf("flex", "inline-flex")) reasons += "button-card `styles.$part` wraps a text in a flex box, which Vitro doesn't draw natively"
            }
        }
    }

    /**
     * A rotating icon or picture inside an `#img-cell` with non-uniform rounded corners: the clip must stay with the
     * cell rather than turning with the child, which Android outlines only do for a uniform radius.
     */
    private fun checkRotatingRoundedCell(raw: JSONObject, reasons: MutableSet<String>) {
        val states = (raw.opt("state") as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty()
        fun rotates(anim: String?, fallback: Boolean): Boolean =
            if (anim != null) CssVarCalls.contains(anim) || ButtonCardCss.animation(anim)?.name == "rotating" else fallback
        for (state in listOf(null) + states) {
            val iconAnim = ButtonCardCss.part(raw, state, "icon")["animation"]?.value?.trim()?.lowercase(Locale.ROOT)
            val picAnim = ButtonCardCss.part(raw, state, "entity_picture")["animation"]?.value?.trim()?.lowercase(Locale.ROOT) ?: iconAnim
            val rotate = truthy(ButtonCardJs.value(if (state?.has("rotate") == true) state.opt("rotate") else raw.opt("rotate")))
            if (!rotates(iconAnim, rotate) && !rotates(picAnim, rotate)) continue
            val cell = ButtonCardCss.part(raw, state, "img_cell")
            val br = cell["border-radius"]?.value?.trim() ?: continue
            val overflow = cell["overflow"]?.value?.trim()?.lowercase(Locale.ROOT)
            if (overflow in CELL_SPILLS) continue
            if (!uniformCellRadius(br, cell)) {
                reasons += sets("styles.img_cell", ButtonCardCss.notDrawn("border-radius"))
                return
            }
        }
    }

    private fun uniformCellRadius(br: String, cell: Map<String, ButtonCardCss.Decl>): Boolean {
        if (CssVarCalls.contains(br) || '/' in br) return false
        val tokens = br.trim().lowercase(Locale.ROOT).split(CELL_SPACES).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        if (tokens.all { ButtonCardCss.length(it)?.value == 0f }) return true
        if (tokens.all { it == tokens[0] && !it.endsWith("%") }) return true
        if (tokens.size == 1 && tokens[0].endsWith("%")) {
            val w = cell["width"]?.value?.trim()?.lowercase(Locale.ROOT) ?: return false
            val h = cell["height"]?.value?.trim()?.lowercase(Locale.ROOT) ?: return false
            val fixed = ButtonCardCss.length(w)?.takeIf { it.unit != "%" && it.value > 0f } != null
            if (fixed && w == h && CELL_BOX_KEYS.none { it in cell }) return true
        }
        return false
    }

    private val CELL_SPACES = Regex("""\s+""")
    private val CELL_SPILLS = setOf("visible", "initial", "unset", "inherit", "revert")
    private val CELL_BOX_KEYS = setOf("padding", "padding-top", "padding-right", "padding-bottom", "padding-left", "max-width", "max-height")

    private fun checkList(list: Any?, part: String, where: String, reasons: MutableSet<String>, notes: MutableSet<String>, checkDecls: Boolean = true) {
        // _buildStyleGeneric spreads a string into character indices, none of which is a CSS property.
        if (!truthy(list) || list is String) return
        val decls = ButtonCardCss.declarations(list)
        if (decls == null) {
            reasons += "`$where` isn't a list of styles. button-card itself shows an error for this"
            return
        }
        if (!checkDecls) return
        if (ButtonCardCss.spills(list)) reasons += "button-card `$where` has a value that sets more after its `;`"
        for (d in decls) {
            if (ButtonCardJs.isJs(d.value)) continue
            val problem = ButtonCardCss.problem(part, d) ?: run {
                if (d.name.startsWith("--") && part != "card") notes += "button-card `$where` sets a custom property: known gap, " +
                    (VitroSupport.KNOWN_GAP_PROPERTIES["card variable"] ?: "")
                null
            } ?: continue
            reasons += sets(where, problem)
        }
    }

    private fun sets(where: String, problem: String) = "button-card `$where` sets $problem"

    private fun actionDoesSomething(v: Any?): Boolean {
        val a = v as? JSONObject ?: return v is String && v.isNotEmpty()
        val t = a.opt("action")
        return t != null && t != JSONObject.NULL && t != "none" && t != ""
    }

    private fun truthy(v: Any?): Boolean = when (v) {
        null, JSONObject.NULL -> false
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty()
        else -> true
    }
}
